#!/usr/bin/env bash
# 서버의 journald 로그(컨테이너·서버 서비스)를 백업 버킷 logs/<UTC 날짜>/<UTC 시각>.jsonl.gz 로 올린다.
# systemd 타이머(checkout-log-archive.timer)가 30분마다 실행한다. 버킷은 logs/ 를 90일 보관한다(PRD COMMON-07 이용 기록 90일).
# root 로 실행한다. 서버의 AWS 자격 증명(SSM 노드 역할)은 root 에만 있다.
#   sudo /srv/checkout/log-archive.sh
# 지난번에 올린 곳 다음부터 읽는다(journald 커서). 올리기가 성공한 뒤에만 커서를 옮겨, 실패하면 다음 실행이 같은 구간부터 다시 올린다.
# 성공하면 metrics/log_archive.prom 에 시각을 남기고, Grafana 가 1시간 넘게 성공이 없으면 경보한다.
set -euo pipefail
umask 077

dir=${CHECKOUT_DIR:-/srv/checkout}
region=ap-northeast-2
cursor="$dir/log-archive.cursor"
# Loki·Grafana 에서 쓰는 필드만 남긴다. 시각(__REALTIME_TIMESTAMP)과 커서(__CURSOR)는 항상 들어간다.
fields=MESSAGE,PRIORITY,CONTAINER_NAME,CONTAINER_ID,CONTAINER_PARTIAL_MESSAGE,SYSLOG_IDENTIFIER,_SYSTEMD_UNIT

if [[ $EUID -ne 0 && -z ${CHECKOUT_ALLOW_NONROOT:-} ]]; then
  echo "root 로 실행하세요: sudo $0" >&2
  exit 1
fi

cd "$dir"
find "$dir" -maxdepth 1 -name '.log-archive.*' -mmin +120 -exec rm -rf {} +
work=$(mktemp -d "$dir/.log-archive.XXXXXX")
trap 'rm -rf "$work"' EXIT

# 커서 파일이 없으면(처음 실행) 서버에 남은 로그 처음부터 읽는다.
[[ -f $cursor ]] && cp "$cursor" "$work/cursor"

stamp=$(date -u +%Y%m%dT%H%M%SZ)
day=$(date -u +%Y/%m/%d)
key="logs/$day/$stamp.jsonl.gz"

journalctl --cursor-file="$work/cursor" --output=json --output-fields="$fields" --no-pager >"$work/logs.jsonl"
lines=$(wc -l <"$work/logs.jsonl" | tr -d ' ')

write_metric() {
  mkdir -p "$dir/metrics"
  chmod 755 "$dir/metrics"
  local tmp
  tmp=$(mktemp "$dir/metrics/.log_archive.XXXXXX")
  {
    echo "# HELP checkout_log_archive_last_success_timestamp_seconds 로그 S3 보관이 마지막으로 성공한 시각"
    echo "# TYPE checkout_log_archive_last_success_timestamp_seconds gauge"
    echo "checkout_log_archive_last_success_timestamp_seconds $(date +%s)"
    echo "# HELP checkout_log_archive_last_lines 마지막으로 올린 로그 줄 수"
    echo "# TYPE checkout_log_archive_last_lines gauge"
    echo "checkout_log_archive_last_lines $lines"
  } >"$tmp"
  chmod 644 "$tmp"
  mv -f "$tmp" "$dir/metrics/log_archive.prom"
}

if ((lines == 0)); then
  write_metric
  echo "새 로그 없음"
  exit 0
fi

gzip -c "$work/logs.jsonl" >"$work/logs.jsonl.gz"

account=$(aws sts get-caller-identity --query Account --output text)
bucket="checkout-prod-backup-$account"

# 서버의 AWS CLI 는 snap 이라 출력을 파일로 리다이렉트하면 AppArmor 가 막는다(write-env.sh). 결과는 버린다.
aws s3api put-object --region "$region" --bucket "$bucket" --key "$key" \
  --body "$work/logs.jsonl.gz" --if-none-match '*' >/dev/null

mv -f "$work/cursor" "$cursor"
write_metric
echo "로그 보관 완료: $key (${lines}줄)"
