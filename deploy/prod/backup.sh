#!/usr/bin/env bash
# 운영 DB 를 덤프해 백업 버킷 postgres/<UTC 시각>.dump 로 올린다. systemd 타이머(checkout-backup.timer)가 매일 실행한다.
# root 로 실행한다. 서버의 AWS 자격 증명(SSM 노드 역할)은 root 에만 있다.
#   sudo /srv/checkout/backup.sh
# 올리기 전에 덤프를 검사한다: 크기가 하한보다 작거나 pg_restore 가 끝까지 읽지 못하면 올리지 않고 실패한다.
# 노드 역할은 없는 이름으로만 올릴 수 있다(--if-none-match '*'). 이미 올린 덤프는 서버에서 덮어쓰거나 지울 수 없다.
# 실패하면 0 이 아닌 값으로 끝나고, systemd 유닛이 failed 가 된다.
# 성공하면 metrics/backup.prom 에 시각을 남기고, Grafana 가 26시간 넘게 성공이 없으면 경보한다.
set -euo pipefail
umask 077

dir=${CHECKOUT_DIR:-/srv/checkout}
region=ap-northeast-2
# 스키마만 있는 빈 DB 덤프(약 29KB)보다 작으면 덤프가 잘못된 것으로 본다.
min_bytes=10240

if [[ $EUID -ne 0 && -z ${CHECKOUT_ALLOW_NONROOT:-} ]]; then
  echo "root 로 실행하세요: sudo $0" >&2
  exit 1
fi

cd "$dir"
# 덤프(사용자 데이터)는 root 만 읽는 서버 폴더에 잠깐 둔다. 강제로 죽어 남은 이전 작업 폴더는 지운다.
# 같은 때 도는 다른 실행(타이머와 손 실행)의 폴더는 지우지 않게, 2시간 넘은 것만 지운다.
find "$dir" -maxdepth 1 -name '.backup.*' -mmin +120 -exec rm -rf {} +
work=$(mktemp -d "$dir/.backup.XXXXXX")
trap 'rm -rf "$work"' EXIT

# 부팅 직후(놓친 실행을 켜진 뒤 실행할 때)에는 postgres 가 아직 준비 전일 수 있어 5분까지 기다린다.
for _ in $(seq 1 60); do
  docker compose exec -T postgres pg_isready -q && break
  sleep 5
done

stamp=$(date -u +%Y%m%dT%H%M%SZ)
dump="$work/$stamp.dump"
key="postgres/$stamp.dump"

# 컨테이너 안의 환경변수로 접속한다. 비밀번호는 명령 인자에 남지 않는다.
docker compose exec -T postgres sh -c 'pg_dump -Fc -U "$POSTGRES_USER" -d "$POSTGRES_DB"' >"$dump"

size=$(wc -c <"$dump" | tr -d ' ')
if ((size < min_bytes)); then
  echo "백업 실패: 덤프가 너무 작음 (${size}바이트 < ${min_bytes}바이트)" >&2
  exit 1
fi

# --list 는 앞부분 목록만 읽어 뒤가 잘린 덤프를 놓친다. 복원하듯 끝까지 읽고 결과는 버린다.
if ! docker compose exec -T postgres pg_restore -f /dev/null <"$dump"; then
  echo "백업 실패: pg_restore 가 덤프를 끝까지 읽지 못함" >&2
  exit 1
fi

account=$(aws sts get-caller-identity --query Account --output text)
bucket="checkout-prod-backup-$account"

# 서버의 AWS CLI 는 snap 이라 출력을 파일로 리다이렉트하면 AppArmor 가 막는다(write-env.sh). 결과는 버린다.
aws s3api put-object --region "$region" --bucket "$bucket" --key "$key" \
  --body "$dump" --if-none-match '*' >/dev/null

mkdir -p "$dir/metrics"
chmod 755 "$dir/metrics"
metric=$(mktemp "$dir/metrics/.backup.XXXXXX")
{
  echo "# HELP checkout_backup_last_success_timestamp_seconds DB 백업이 마지막으로 성공한 시각"
  echo "# TYPE checkout_backup_last_success_timestamp_seconds gauge"
  echo "checkout_backup_last_success_timestamp_seconds $(date +%s)"
  echo "# HELP checkout_backup_last_size_bytes 마지막으로 올린 DB 덤프 크기"
  echo "# TYPE checkout_backup_last_size_bytes gauge"
  echo "checkout_backup_last_size_bytes $size"
} >"$metric"
chmod 644 "$metric"
mv -f "$metric" "$dir/metrics/backup.prom"

echo "백업 완료: $key (${size}바이트)"
