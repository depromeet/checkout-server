#!/usr/bin/env bash
# deploy/prod 의 서버 스크립트(write-env.sh, backup.sh, log-archive.sh, deploy.sh, install.sh)를 가짜 aws·docker·journalctl 로 검사한다.
# compose.yaml·Caddyfile 의 Grafana 로그인 경로(누구의 헤더를 믿는지)와 개발 Caddyfile 의 Loki 경로, 로그 대시보드의 도메인 규칙,
# 트레이스 경로(앱 → Alloy → Tempo), 앱 지표를 바깥에 열지 않는지, 운영 Caddy 가 /api/v1/* 와 상태 확인만 앱으로 넘기는지도 본다.
# 실행: deploy/prod/test-scripts.sh
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
failures=0

fail() { echo "FAIL: $1" >&2; failures=$((failures + 1)); }
contains() { grep -qF -- "$2" "$1" || fail "$3"; }
lacks() { ! grep -qF -- "$2" "$1" || fail "$3"; }

mkdir -p "$work/bin"
export CHECKOUT_ALLOW_NONROOT=1

# 가짜 aws. 인자를 기록한다.
#   ssm get-parameters-by-path: $FAKE/params 를 그대로 출력(이름<TAB>값)
#   sts get-caller-identity: 계정 번호
#   s3api put-object: --body 파일을 $FAKE/uploaded 로 복사. $FAKE/put-fail 이 있으면 실패
cat >"$work/bin/aws" <<'FAKE'
#!/usr/bin/env bash
printf '%s\n' "$@" >>"$FAKE/aws-args"
# 서버의 snap AWS CLI 처럼, 표준 출력이 리다이렉트된 일반 파일이면 아무것도 쓰지 않고 성공한다.
[[ -f /dev/stdout ]] && exit 0
case "$1 $2" in
  "ssm get-parameters-by-path") cat "$FAKE/params" ;;
  "sts get-caller-identity") echo 123456789012 ;;
  "s3api put-object")
    [[ -f $FAKE/put-fail ]] && { echo "PreconditionFailed" >&2; exit 254; }
    prev=""
    for arg in "$@"; do
      [[ $prev == --body ]] && cp "$arg" "$FAKE/uploaded"
      prev=$arg
    done ;;
  *) echo "fake aws: 모르는 명령 $*" >&2; exit 1 ;;
esac
FAKE

# 가짜 docker. compose exec 로 오는 pg_dump 는 $FAKE/dump 를 출력, pg_restore 는 $FAKE/restore-fail 이 있으면 실패.
#   compose pull app: 받은 태그(셸의 APP_IMAGE_TAG)를 $FAKE/pulled-tag 에 남김. $FAKE/pull-fail 이 있으면 실패
#   compose up: 그때 .env 의 APP_IMAGE_TAG 줄을 $FAKE/up-env 에 남김
#   caddy 안의 wget(app · worker 상태 확인): $FAKE/health-down 이 있으면 둘 다, $FAKE/worker-down 이 있으면 worker 만 DOWN,
#     $FAKE/worker-flap 이 있으면 app 은 첫 확인만 DOWN, worker 는 첫 확인만 UP
#   postgres 안의 psql(스키마 확인, SQL 은 표준 입력): $FAKE/db-empty 면 t, $FAKE/db-check-fail 이면 실패, 아니면 f
cat >"$work/bin/docker" <<'FAKE'
#!/usr/bin/env bash
printf '%s\n' "$*" >>"$FAKE/docker-args"
case "$*" in
  *pg_dump*) cat "$FAKE/dump" ;;
  *pg_isready*) true ;;
  *"exec -T postgres sh -c psql"*)
    cat >"$FAKE/psql-stdin"
    [[ -f $FAKE/db-check-fail ]] && { echo "psql: 접속 실패" >&2; exit 2; }
    if [[ -f $FAKE/db-empty ]]; then echo t; else echo f; fi ;;
  *pg_restore*) cat >/dev/null; [[ ! -f $FAKE/restore-fail ]] ;;
  "compose pull app") [[ ! -f $FAKE/pull-fail ]] && echo "$APP_IMAGE_TAG" >"$FAKE/pulled-tag" ;;
  "compose up -d --no-deps app worker") grep '^APP_IMAGE_TAG=' .env >"$FAKE/up-env" ;;
  *"exec -T caddy wget"*)
    svc=app; [[ $* == *worker:8080* ]] && svc=worker
    seen=0; [[ -f $FAKE/seen-$svc ]] && seen=1; touch "$FAKE/seen-$svc"
    down=0
    [[ -f $FAKE/health-down || ( -f $FAKE/worker-down && $svc == worker ) ]] && down=1
    [[ -f $FAKE/worker-flap && ( ( $svc == app && $seen == 0 ) || ( $svc == worker && $seen == 1 ) ) ]] && down=1
    if ((down)); then echo '{"status":"DOWN"}'; else echo '{"status":"UP"}'; fi ;;
  *) echo "fake docker: 모르는 명령 $*" >&2; exit 1 ;;
esac
FAKE

# 가짜 journalctl. --cursor-file 의 커서 다음부터 $FAKE/journal 을 출력하고, 읽은 게 있으면 커서 파일에 마지막 커서를 쓴다.
#   $FAKE/journal 의 줄은 "커서 내용" 형식이다. 커서는 숫자이고, 커서 파일의 숫자보다 큰 줄만 낸다.
cat >"$work/bin/journalctl" <<'FAKE'
#!/usr/bin/env bash
printf '%s\n' "$@" >>"$FAKE/journalctl-args"
file=""
for arg in "$@"; do
  [[ $arg == --cursor-file=* ]] && file=${arg#--cursor-file=}
done
after=0
[[ -n $file && -f $file ]] && after=$(cat "$file")
last=""
while read -r c msg; do
  ((c > after)) || continue
  printf '{"__CURSOR":"%s","MESSAGE":"%s"}\n' "$c" "$msg"
  last=$c
done <"$FAKE/journal"
[[ -n $last && -n $file ]] && echo "$last" >"$file"
true
FAKE
# 가짜 flock. deploy.sh 의 배포 잠금. $FAKE/lock-busy 가 있으면 다른 배포가 잠금을 쥔 것으로 보고 실패한다.
cat >"$work/bin/flock" <<'FAKE'
#!/usr/bin/env bash
printf '%s\n' "$*" >>"$FAKE/flock-args"
[[ ! -f $FAKE/lock-busy ]]
FAKE
chmod +x "$work/bin/aws" "$work/bin/docker" "$work/bin/journalctl" "$work/bin/flock"

export FAKE="$work"
run() { # 스크립트 이름, 나머지 인자. 출력은 $work/out, 종료 코드는 $status
  local script=$1; shift
  rm -f "$work/aws-args" "$work/docker-args" "$work/journalctl-args" "$work/uploaded" "$work/pulled-tag" "$work/up-env"
  set +e
  PATH="$work/bin:$PATH" CHECKOUT_DIR="$work/srv" "$here/$script" "$@" >"$work/out" 2>&1
  status=$?
  set -e
}

file_mode() { stat -c '%a' "$1" 2>/dev/null || stat -f '%Lp' "$1"; }

### write-env.sh
mkdir -p "$work/srv"
tab=$'\t'
required="SPRING_PROFILES_ACTIVE SITE_ADDRESS DB_NAME DB_USERNAME DB_PASSWORD JWT_SECRET SQS_REGION SQS_QUEUE_URL S3_REGION S3_IMAGE_BUCKET AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY GRAFANA_ADMIN_PASSWORD DISCORD_WEBHOOK_URL GRAFANA_SITE_ADDRESS COGNITO_DOMAIN OAUTH2_PROXY_OIDC_ISSUER_URL OAUTH2_PROXY_CLIENT_ID OAUTH2_PROXY_CLIENT_SECRET OAUTH2_PROXY_COOKIE_SECRET"
: >"$work/params"
for name in $required; do
  echo "/checkout/prod/env/$name${tab}value-of-$name" >>"$work/params"
done
echo "/checkout/prod/env/DB_PASSWORD${tab}pa\$\$word" >"$work/tmp" && grep -v "/DB_PASSWORD$tab" "$work/params" >>"$work/tmp" && mv "$work/tmp" "$work/params"

run write-env.sh
[[ $status -eq 0 ]] || fail "write-env: 필수 값이 모두 있으면 성공해야 함 ($(cat "$work/out"))"
env="$work/srv/.env"
contains "$env" "JWT_SECRET='value-of-JWT_SECRET'" "write-env: 값을 작은따옴표로 감싸 씀"
contains "$env" "DB_PASSWORD='pa\$\$word'" "write-env: \$ 가 든 값을 그대로 씀"
contains "$env" "APP_IMAGE_TAG='production'" "write-env: .env 가 없으면 APP_IMAGE_TAG 는 production"
[[ $(file_mode "$env") == 600 ]] || fail "write-env: .env 권한은 600"
lacks "$work/out" "value-of-" "write-env: 값을 화면에 출력하지 않음"
contains "$work/out" "KAKAO_CLIENT_ID" "write-env: 없는 선택 값은 이름을 알림"
contains "$work/out" "앱이 뜨지 않음" "write-env: 기동에 필요한 값이 없으면 앱이 뜨지 않는다고 알림"
grep "앱이 뜨지 않음" "$work/out" | grep -qF "KAKAO_ALLOWED_REDIRECT_URIS" || fail "write-env: 카카오 앱 정보가 없으면 기동을 막는 값으로 알림"
grep "앱이 뜨지 않음" "$work/out" | grep -qF "KAKAO_ADMIN_KEY" && fail "write-env: 어드민 키는 기동을 막지 않음"
for name in APPLE_TEAM_ID APPLE_KEY_ID APPLE_PRIVATE_KEY APPLE_WEB_CLIENT_ID APPLE_APP_ID APPLE_ALLOWED_REDIRECT_URIS CREDENTIAL_ENCRYPTION_KEY; do
  grep "아직 SSM 에 없는 값" "$work/out" | grep -qF "$name" || fail "write-env: 없는 애플 값($name)의 이름을 알림"
  grep "앱이 뜨지 않음" "$work/out" | grep -qF "$name" || fail "write-env: 애플 값($name)이 없으면 기동을 막는 값으로 알림"
done
contains "$work/aws-args" "--with-decryption" "write-env: SecureString 을 복호화해 받음"
[[ -z $(find "$work/srv" -name '.env*.*') ]] || fail "write-env: 임시 파일을 남기지 않음"

# 기동에 필요한 값이 모두 있으면 경고하지 않는다.
cp "$work/params" "$work/params-base"
for name in KAKAO_CLIENT_ID KAKAO_CLIENT_SECRET KAKAO_ALLOWED_REDIRECT_URIS APPLE_TEAM_ID APPLE_KEY_ID APPLE_PRIVATE_KEY APPLE_WEB_CLIENT_ID APPLE_APP_ID APPLE_ALLOWED_REDIRECT_URIS CREDENTIAL_ENCRYPTION_KEY GEMINI_API_KEY; do
  echo "/checkout/prod/env/$name${tab}value-of-$name" >>"$work/params"
done
run write-env.sh
lacks "$work/out" "앱이 뜨지 않음" "write-env: 기동에 필요한 값이 모두 있으면 경고하지 않음"
mv "$work/params-base" "$work/params"

# 되돌리기로 바꾼 이미지 태그는 유지한다.
sed -i.bak "s/^APP_IMAGE_TAG=.*/APP_IMAGE_TAG='main-20261208T0000Z-abc1234'/" "$env" && rm -f "$env.bak"
run write-env.sh
contains "$env" "APP_IMAGE_TAG='main-20261208T0000Z-abc1234'" "write-env: 이전 .env 의 APP_IMAGE_TAG 를 유지"
sed -i.bak 's/^APP_IMAGE_TAG=.*/APP_IMAGE_TAG="main-rollback"/' "$env" && rm -f "$env.bak"
run write-env.sh
contains "$env" "APP_IMAGE_TAG='main-rollback'" "write-env: 큰따옴표로 고친 APP_IMAGE_TAG 도 유지"
# deploy.sh 가 넣는 이력 태그@digest 도 유지한다(배포 뒤에 SSM 값을 바꿔 다시 실행할 때).
deployed="production-20261212-010203-abc1234@sha256:$(printf 'd%.0s' {1..64})"
sed -i.bak "s/^APP_IMAGE_TAG=.*/APP_IMAGE_TAG='$deployed'/" "$env" && rm -f "$env.bak"
run write-env.sh
[[ $status -eq 0 ]] || fail "write-env: 이력 태그@digest 인 .env 도 다시 만듦 ($(cat "$work/out"))"
contains "$env" "APP_IMAGE_TAG='$deployed'" "write-env: 이력 태그@digest 를 유지"
[[ $(grep -c '^APP_IMAGE_TAG=' "$env") -eq 1 ]] || fail "write-env: APP_IMAGE_TAG 는 한 줄"

# 배포가 잠금을 쥐고 있으면 .env 를 읽거나 바꾸지 않고 바로 실패한다(배포한 값을 옛 값으로 덮지 않게).
cp "$env" "$work/env-before"
touch "$work/lock-busy"
run write-env.sh
[[ $status -ne 0 ]] || fail "write-env: 배포가 진행 중이면 실패"
[[ ! -f $work/aws-args ]] || fail "write-env: 배포가 진행 중이면 SSM 을 읽지 않음"
cmp -s "$env" "$work/env-before" || fail "write-env: 배포가 진행 중이면 .env 를 그대로 둠"
contains "$work/out" "배포가 진행 중" "write-env: 배포가 진행 중임을 알림"
rm -f "$work/lock-busy"

# 필수 값이 빠지면 실패하고 기존 .env 를 바꾸지 않는다.
cp "$env" "$work/env-before"
grep -v "/JWT_SECRET$tab" "$work/params" >"$work/tmp" && cp "$work/params" "$work/params-full" && mv "$work/tmp" "$work/params"
run write-env.sh
[[ $status -ne 0 ]] || fail "write-env: 필수 값이 없으면 실패"
contains "$work/out" "JWT_SECRET" "write-env: 없는 필수 값의 이름을 알림"
cmp -s "$env" "$work/env-before" || fail "write-env: 실패하면 기존 .env 를 그대로 둠"
mv "$work/params-full" "$work/params"

# compose 가 ${이름:?} 로 필수로 읽는 값은 모두 write-env.sh 의 필수 목록에 있어야 한다(APP_IMAGE_TAG 는 write-env.sh 가 직접 쓴다).
# 하나라도 빠지면 write-env.sh 가 성공한 뒤에도 배포의 docker compose pull·up 이 보간 오류로 멈춘다.
we_required=" $(sed -nE 's/^required=\((.*)\)$/\1/p' "$here/write-env.sh") APP_IMAGE_TAG "
while read -r name; do
  [[ $we_required == *" $name "* ]] || fail "write-env: compose 필수 값 $name 이 write-env.sh 필수 목록에 없음"
done < <(grep -oE '\$\{[A-Z_][A-Z0-9_]*:\?' "$here/compose.yaml" | sed -E 's/^\$\{//; s/:\?$//' | sort -u)

# compose 가 ${이름:-} 로 없어도 되게 읽는 값은 write-env.sh 의 선택 목록(startup·optional)에 있어야 한다.
# 빠지면 SSM 에 넣지 않은 채로 지나가도 write-env.sh 가 이름을 알리지 않아, 그 값을 쓰는 기능만 조용히 동작하지 않는다.
we_optional=" $(sed -nE 's/^(startup|optional)=\((.*)\)$/\2/p' "$here/write-env.sh" | tr '\n' ' ') "
while read -r name; do
  [[ $we_optional == *" $name "* ]] || fail "write-env: compose 선택 값 $name 이 write-env.sh 선택 목록에 없음"
done < <(grep -oE '\$\{[A-Z_][A-Z0-9_]*:-' "$here/compose.yaml" | sed -E 's/^\$\{//; s/:-$//' | sort -u)

# 작은따옴표가 든 값은 받지 않는다.
echo "/checkout/prod/env/GEMINI_API_KEY${tab}it's" >>"$work/params"
run write-env.sh
[[ $status -ne 0 ]] || fail "write-env: 작은따옴표가 든 값은 실패"
lacks "$work/out" "it's" "write-env: 거부한 값도 출력하지 않음"
grep -v "/GEMINI_API_KEY$tab" "$work/params" >"$work/tmp" && mv "$work/tmp" "$work/params"

### backup.sh
head -c 20000 /dev/zero | tr '\0' 'x' >"$work/dump"
run backup.sh
[[ $status -eq 0 ]] || fail "backup: 정상 덤프는 성공 ($(cat "$work/out"))"
cmp -s "$work/dump" "$work/uploaded" || fail "backup: 덤프를 그대로 올림"
contains "$work/aws-args" "--if-none-match" "backup: 없는 이름으로만 올림"
contains "$work/aws-args" "checkout-prod-backup-123456789012" "backup: 계정 번호로 버킷 이름을 만듦"
grep -qE '^postgres/[0-9]{8}T[0-9]{6}Z\.dump$' "$work/aws-args" || fail "backup: 키는 postgres/<UTC 시각>.dump"
lacks "$work/docker-args" "PGPASSWORD" "backup: 비밀번호를 명령 인자에 넣지 않음"
contains "$work/srv/metrics/backup.prom" "checkout_backup_last_success_timestamp_seconds " "backup: 성공 시각을 지표 파일에 남김"
contains "$work/srv/metrics/backup.prom" "checkout_backup_last_size_bytes 20000" "backup: 덤프 크기를 지표 파일에 남김"
[[ $(file_mode "$work/srv/metrics/backup.prom") == 644 ]] || fail "backup: 지표 파일은 Alloy 가 읽게 644"

cp "$work/srv/metrics/backup.prom" "$work/metric-before"
head -c 100 /dev/zero >"$work/dump"
run backup.sh
[[ $status -ne 0 ]] || fail "backup: 하한보다 작은 덤프는 실패"
[[ ! -f $work/aws-args ]] || ! grep -q put-object "$work/aws-args" || fail "backup: 작은 덤프는 올리지 않음"
cmp -s "$work/srv/metrics/backup.prom" "$work/metric-before" || fail "backup: 실패하면 성공 시각을 바꾸지 않음"

head -c 20000 /dev/zero >"$work/dump"
touch "$work/restore-fail"
run backup.sh
[[ $status -ne 0 ]] || fail "backup: pg_restore 가 못 읽으면 실패"
[[ ! -f $work/aws-args ]] || ! grep -q put-object "$work/aws-args" || fail "backup: 못 읽는 덤프는 올리지 않음"
rm -f "$work/restore-fail"
grep -q "pg_restore -f /dev/null" "$work/docker-args" || fail "backup: 덤프를 끝까지 읽어 검사(--list 아님)"
[[ -z $(find "$work/srv" -maxdepth 1 -name '.backup.*') ]] || fail "backup: 작업 폴더를 남기지 않음"
# 다른 실행이 쓰는 중인(최근) 작업 폴더는 지우지 않는다.
mkdir "$work/srv/.backup.running"
head -c 20000 /dev/zero >"$work/dump"
run backup.sh
[[ -d $work/srv/.backup.running ]] || fail "backup: 최근 작업 폴더는 지우지 않음"
rmdir "$work/srv/.backup.running"

touch "$work/put-fail"
run backup.sh
[[ $status -ne 0 ]] || fail "backup: 올리기가 실패하면 실패"
rm -f "$work/put-fail"

### log-archive.sh
rm -rf "$work/srv" && mkdir -p "$work/srv"
printf '1 first\n2 second\n' >"$work/journal"
run log-archive.sh
[[ $status -eq 0 ]] || fail "log-archive: 성공 ($(cat "$work/out"))"
grep -qE '^logs/[0-9]{4}/[0-9]{2}/[0-9]{2}/[0-9]{8}T[0-9]{6}Z\.jsonl\.gz$' "$work/aws-args" || fail "log-archive: 키는 logs/<UTC 날짜>/<UTC 시각>.jsonl.gz"
contains "$work/aws-args" "--if-none-match" "log-archive: 없는 이름으로만 올림"
[[ $(gzip -dc "$work/uploaded" | wc -l | tr -d ' ') -eq 2 ]] || fail "log-archive: 읽은 로그를 모두 압축해 올림"
gzip -dc "$work/uploaded" | grep -q '"MESSAGE":"second"' || fail "log-archive: 로그 내용을 그대로 올림"
contains "$work/journalctl-args" "--output-fields=" "log-archive: 필요한 필드만 남김"
[[ $(cat "$work/srv/log-archive.cursor") == 2 ]] || fail "log-archive: 올린 뒤 커서를 마지막 로그로 옮김"
contains "$work/srv/metrics/log_archive.prom" "checkout_log_archive_last_lines 2" "log-archive: 올린 줄 수를 지표 파일에 남김"
[[ -z $(find "$work/srv" -maxdepth 1 -name '.log-archive.*') ]] || fail "log-archive: 작업 폴더를 남기지 않음"

# 다음 실행은 새 로그만 올린다.
printf '1 first\n2 second\n3 third\n' >"$work/journal"
run log-archive.sh
[[ $(gzip -dc "$work/uploaded" | wc -l | tr -d ' ') -eq 1 ]] || fail "log-archive: 지난번 커서 다음부터 올림"

# 새 로그가 없으면 올리지 않고 성공 시각만 남긴다.
rm -f "$work/srv/metrics/log_archive.prom"
run log-archive.sh
[[ $status -eq 0 ]] || fail "log-archive: 새 로그가 없어도 성공"
[[ ! -f $work/aws-args ]] || ! grep -q put-object "$work/aws-args" || fail "log-archive: 새 로그가 없으면 올리지 않음"
[[ -f $work/srv/metrics/log_archive.prom ]] || fail "log-archive: 새 로그가 없어도 성공 시각을 남김"

# 올리기가 실패하면 커서와 성공 시각을 그대로 둬, 다음 실행이 같은 구간을 다시 올린다.
printf '1 first\n2 second\n3 third\n4 fourth\n' >"$work/journal"
cp "$work/srv/metrics/log_archive.prom" "$work/metric-before"
touch "$work/put-fail"
run log-archive.sh
[[ $status -ne 0 ]] || fail "log-archive: 올리기가 실패하면 실패"
[[ $(cat "$work/srv/log-archive.cursor") == 3 ]] || fail "log-archive: 실패하면 커서를 옮기지 않음"
cmp -s "$work/srv/metrics/log_archive.prom" "$work/metric-before" || fail "log-archive: 실패하면 성공 시각을 바꾸지 않음"
rm -f "$work/put-fail"
run log-archive.sh
gzip -dc "$work/uploaded" | grep -q '"MESSAGE":"fourth"' || fail "log-archive: 실패한 구간을 다음 실행에서 올림"

### deploy.sh
rm -rf "$work/srv" && mkdir -p "$work/srv"
# 배포 직전 덤프는 서버의 backup.sh 를 부른다. 가짜는 불렸음과 그때의 HOME 을 남기고, $FAKE/backup-fail 이 있으면 실패한다.
cat >"$work/srv/backup.sh" <<'FAKE'
#!/usr/bin/env bash
[[ -f $FAKE/backup-fail ]] && { echo "백업 실패: 가짜" >&2; exit 1; }
echo "${HOME-}" >"$FAKE/backup-home"
touch "$FAKE/backup-called"
FAKE
chmod +x "$work/srv/backup.sh"
# 배포 값은 이력 태그@digest 다. 서버는 digest 로 받으므로 배포 뒤에 태그가 다른 이미지로 바뀌어도 영향이 없다.
digest_a="sha256:$(printf 'a%.0s' {1..64})"
digest_b="sha256:$(printf 'b%.0s' {1..64})"
digest_c="sha256:$(printf 'c%.0s' {1..64})"
old_ref="production-20261210-000000-aaaaaaa@$digest_a"
new_ref="production-20261212-010203-abc1234@$digest_b"
printf "DB_NAME='checkout'\nAPP_IMAGE_TAG='%s'\nJWT_SECRET='s'\n" "$old_ref" >"$work/srv/.env"
chmod 600 "$work/srv/.env"
cp "$work/srv/.env" "$work/env-deploy-before"
export CHECKOUT_HEALTH_TIMEOUT=0

# production 이력 태그@digest 만 받는다. 다른 값이면 아무것도 하지 않는다.
for bad in "" main production "production-20261212-010203-abc1234" "production@$digest_b" \
  "production-20261212-010203-abc1234@sha256:abc" "production-20261212-010203-abc1234@sha256:$(printf 'B%.0s' {1..64})" \
  "$new_ref;id" "main-20261212-010203-abc1234@$digest_b" "production-20261212-010203-ABC1234@$digest_b"; do
  rm -f "$work/backup-called"
  run deploy.sh "$bad"
  [[ $status -ne 0 ]] || fail "deploy: '$bad' 는 받지 않음"
  [[ ! -f $work/backup-called && ! -f $work/docker-args ]] || fail "deploy: 잘못된 값이면 덤프·docker 를 부르지 않음 ('$bad')"
done

# 덤프가 실패하면 이미지도 .env 도 바꾸지 않는다. (덤프 전 스키마 확인으로 docker 는 불리므로, 받기·띄우기가 없는지 본다)
touch "$work/backup-fail"
run deploy.sh "$new_ref"
[[ $status -ne 0 ]] || fail "deploy: 덤프가 실패하면 실패"
lacks "$work/docker-args" "compose pull" "deploy: 덤프가 실패하면 이미지를 받지 않음"
lacks "$work/docker-args" "compose up" "deploy: 덤프가 실패하면 앱을 다시 띄우지 않음"
cmp -s "$work/srv/.env" "$work/env-deploy-before" || fail "deploy: 덤프가 실패하면 .env 를 그대로 둠"
rm -f "$work/backup-fail"

# 이미지를 받지 못하면 .env 를 바꾸지 않고 앱을 다시 띄우지 않는다.
touch "$work/pull-fail"
run deploy.sh "$new_ref"
[[ $status -ne 0 ]] || fail "deploy: 이미지를 받지 못하면 실패"
cmp -s "$work/srv/.env" "$work/env-deploy-before" || fail "deploy: 이미지를 받지 못하면 .env 를 그대로 둠"
lacks "$work/docker-args" "compose up" "deploy: 이미지를 받지 못하면 앱을 다시 띄우지 않음"
rm -f "$work/pull-fail"

# 성공: 덤프 → 새 값으로 받기 → .env 의 APP_IMAGE_TAG 만 바꿈 → app · worker 만 다시 띄움 → 둘 다 상태 확인.
rm -f "$work/backup-called"
run deploy.sh "$new_ref"
[[ $status -eq 0 ]] || fail "deploy: 성공 ($(cat "$work/out"))"
[[ -f $work/backup-called ]] || fail "deploy: 배포 직전에 덤프함"
[[ $(cat "$work/pulled-tag" 2>/dev/null) == "$new_ref" ]] || fail "deploy: 새 태그@digest 로 이미지를 받음"
[[ $(cat "$work/up-env" 2>/dev/null) == "APP_IMAGE_TAG='$new_ref'" ]] || fail "deploy: .env 를 바꾼 뒤 앱을 다시 띄움"
contains "$work/srv/.env" "APP_IMAGE_TAG='$new_ref'" "deploy: .env 의 APP_IMAGE_TAG 를 새 값으로"
[[ $(grep -c '^APP_IMAGE_TAG=' "$work/srv/.env") -eq 1 ]] || fail "deploy: APP_IMAGE_TAG 는 한 줄"
[[ $(grep -v '^APP_IMAGE_TAG=' "$work/srv/.env") == "$(grep -v '^APP_IMAGE_TAG=' "$work/env-deploy-before")" ]] || fail "deploy: 다른 값은 그대로 둠"
[[ $(file_mode "$work/srv/.env") == 600 ]] || fail "deploy: .env 권한은 600"
contains "$work/docker-args" "compose up -d --no-deps app worker" "deploy: app · worker 를 같은 이미지로 함께 다시 띄움(DB·Caddy 는 그대로)"
contains "$work/docker-args" "http://app:8080/actuator/health" "deploy: 서버 안에서 app 상태를 봄"
contains "$work/docker-args" "http://worker:8080/actuator/health" "deploy: 서버 안에서 worker 상태를 봄"
contains "$work/out" "deploy.sh $old_ref" "deploy: 되돌릴 때 쓸 이전 값을 알림"
lacks "$work/out" "JWT_SECRET" "deploy: .env 내용을 출력하지 않음"
[[ -z $(find "$work/srv" -maxdepth 1 -name '.env.*') ]] || fail "deploy: 임시 파일을 남기지 않음"

contains "$work/psql-stdin" "flyway_schema_history" "deploy: 덤프 전에 Flyway 이력 표로 스키마를 확인함"

# 스키마가 없는 새 DB 는 덤프를 건너뛰고 배포한다(빈 DB 덤프는 backup.sh 의 크기 하한에 걸린다).
touch "$work/db-empty"
rm -f "$work/backup-called"
cp "$work/env-deploy-before" "$work/srv/.env"
run deploy.sh "$new_ref"
[[ $status -eq 0 ]] || fail "deploy: 빈 DB 에서도 배포 ($(cat "$work/out"))"
[[ ! -f $work/backup-called ]] || fail "deploy: 빈 DB 는 덤프하지 않음"
contains "$work/out" "덤프 건너뜀" "deploy: 덤프를 건너뛴 것을 알림"
contains "$work/srv/.env" "APP_IMAGE_TAG='$new_ref'" "deploy: 빈 DB 에서도 .env 를 새 값으로"
rm -f "$work/db-empty"

# 스키마 확인이 실패하면 덤프를 건너뛰지 않고 아무것도 바꾸지 않은 채 멈춘다.
touch "$work/db-check-fail"
rm -f "$work/backup-called"
cp "$work/env-deploy-before" "$work/srv/.env"
run deploy.sh "$new_ref"
[[ $status -ne 0 ]] || fail "deploy: 스키마 확인이 실패하면 실패"
[[ ! -f $work/backup-called ]] || fail "deploy: 스키마 확인이 실패하면 덤프도 하지 않음"
lacks "$work/docker-args" "compose pull" "deploy: 스키마 확인이 실패하면 이미지를 받지 않음"
cmp -s "$work/srv/.env" "$work/env-deploy-before" || fail "deploy: 스키마 확인이 실패하면 .env 를 그대로 둠"
rm -f "$work/db-check-fail"
cp "$work/env-deploy-before" "$work/srv/.env"
run deploy.sh "$new_ref"

# 상태 확인이 UP 이 아니면 실패한다. 자동으로 되돌리지 않는다.
touch "$work/health-down"
run deploy.sh "production-20261213-000000-bbbbbbb@$digest_c"
[[ $status -ne 0 ]] || fail "deploy: 상태가 UP 이 아니면 실패"
contains "$work/srv/.env" "APP_IMAGE_TAG='production-20261213-000000-bbbbbbb@$digest_c'" "deploy: 상태 확인이 실패해도 자동으로 되돌리지 않음"
contains "$work/out" "deploy.sh $new_ref" "deploy: 실패하면 되돌릴 값을 알림"
rm -f "$work/health-down"

# app 만 UP 이고 worker 가 UP 이 아니어도 실패한다. 어느 쪽이 안 떴는지 알린다.
cp "$work/env-deploy-before" "$work/srv/.env"
touch "$work/worker-down"
run deploy.sh "$new_ref"
[[ $status -ne 0 ]] || fail "deploy: worker 상태가 UP 이 아니면 실패"
contains "$work/out" "UP 이 되지 않음 (worker," "deploy: UP 이 되지 않은 쪽(worker)을 알림"
rm -f "$work/worker-down"

# 먼저 UP 이던 worker 가 다음 확인에서 DOWN 이면, 뒤늦게 app 이 UP 이 돼도 성공으로 치지 않는다.
cp "$work/env-deploy-before" "$work/srv/.env"
rm -f "$work"/seen-app "$work"/seen-worker
touch "$work/worker-flap"
# deploy.sh 는 시간을 초 단위로 센다. 1초면 첫 확인 중에 초가 넘어가 두 번째 확인 없이 끝날 수 있다. 확인 간격(5초)보다는 짧아 두 번만 확인한다.
CHECKOUT_HEALTH_TIMEOUT=3 run deploy.sh "$new_ref"
[[ $status -ne 0 ]] || fail "deploy: 먼저 UP 이던 worker 가 다시 DOWN 이면 실패"
contains "$work/out" "UP 이 되지 않음 (worker," "deploy: 다시 DOWN 이 된 쪽(worker)을 알림"
rm -f "$work/worker-flap" "$work"/seen-app "$work"/seen-worker

# 이전 값이 배포 형식이 아니면(자동 배포 전 형식인 main·production) 되돌리기 명령을 알리지 않는다. deploy.sh 가 받지 않는 값이다.
printf "DB_NAME='checkout'\nAPP_IMAGE_TAG='main'\n" >"$work/srv/.env"
run deploy.sh "$new_ref"
[[ $status -eq 0 ]] || fail "deploy: 이전 값이 main 이어도 배포 ($(cat "$work/out"))"
lacks "$work/out" "deploy.sh main" "deploy: 받지 않는 이전 값으로 되돌리기를 알리지 않음"
contains "$work/out" "되돌릴 이전 배포가 없다" "deploy: 이전 배포가 없음을 알림"
touch "$work/health-down"
printf "DB_NAME='checkout'\nAPP_IMAGE_TAG='main'\n" >"$work/srv/.env"
run deploy.sh "$new_ref"
lacks "$work/out" "deploy.sh main" "deploy: 실패해도 받지 않는 이전 값으로 되돌리기를 알리지 않음"
rm -f "$work/health-down"

# 다른 배포(CI 배포와 손으로 보낸 되돌리기 등)가 잠금을 쥐고 있으면 덤프도 docker 도 부르지 않고 바로 실패한다.
printf "DB_NAME='checkout'\nAPP_IMAGE_TAG='%s'\n" "$old_ref" >"$work/srv/.env"
cp "$work/srv/.env" "$work/env-lock-before"
touch "$work/lock-busy"
rm -f "$work/backup-called" "$work/flock-args"
run deploy.sh "$new_ref"
[[ $status -ne 0 ]] || fail "deploy: 다른 배포가 진행 중이면 실패"
[[ ! -f $work/backup-called && ! -f $work/docker-args ]] || fail "deploy: 다른 배포가 진행 중이면 덤프·docker 를 부르지 않음"
cmp -s "$work/srv/.env" "$work/env-lock-before" || fail "deploy: 다른 배포가 진행 중이면 .env 를 그대로 둠"
contains "$work/out" "다른 배포가 진행 중" "deploy: 다른 배포가 진행 중임을 알림"
rm -f "$work/lock-busy"
run deploy.sh "$new_ref"
[[ $status -eq 0 ]] || fail "deploy: 잠금이 비면 배포 ($(cat "$work/out"))"
contains "$work/flock-args" "-n 9" "deploy: 기다리지 않고 잠금을 시도함"

# SSM Run Command 로 실행하면 HOME 이 없다. 서버 AWS CLI(snap)가 설정 폴더를 찾도록 덤프 전에 /root 로 둔다.
rm -f "$work/docker-args" "$work/backup-home"
set +e
env -u HOME PATH="$work/bin:$PATH" CHECKOUT_DIR="$work/srv" "$here/deploy.sh" "$new_ref" >"$work/out" 2>&1
status=$?
set -e
[[ $status -eq 0 ]] || fail "deploy: HOME 이 없어도 배포 ($(cat "$work/out"))"
[[ $(cat "$work/backup-home" 2>/dev/null) == /root ]] || fail "deploy: HOME 이 없으면 /root 로 덤프"
unset CHECKOUT_HEALTH_TIMEOUT

### compose.yaml·Caddyfile: Grafana 로그인 경로(Caddy → oauth2-proxy → Grafana)
# compose.yaml 에서 서비스 하나의 블록을 꺼낸다(다음 서비스나 최상위 키 앞까지).
# 두 번째 인자로 다른 compose 파일(개발)을 줄 수 있다. 없으면 운영 compose.
service_block() {
  awk -v s="  $1:" '$0 == s {f = 1; print; next} f && (/^  [a-z0-9-]+:$/ || /^[^ #]/) {f = 0} f' "${2:-$here/compose.yaml}"
}
# 앞 공백을 뗀 줄 하나가 그대로 있는지 본다.
has_line() { sed -E 's/^[[:space:]]+//' "$1" | grep -qxF -- "$2" || fail "$3"; }
service_block caddy >"$work/svc-caddy"
service_block oauth2-proxy >"$work/svc-proxy"
service_block grafana >"$work/svc-grafana"
grep -qE '^    image: quay\.io/oauth2-proxy/oauth2-proxy:v[0-9]+\.[0-9]+\.[0-9]+$' "$work/svc-proxy" || fail "compose: oauth2-proxy 이미지는 버전을 고정"
lacks "$work/svc-proxy" "ports:" "compose: oauth2-proxy 는 서버 포트를 열지 않음(Caddy 를 거쳐서만 들어옴)"
proxy_mem=$(sed -nE 's/^    mem_limit: ([0-9]+m)$/\1/p' "$work/svc-proxy")
[[ -n $proxy_mem ]] || fail "compose: oauth2-proxy 메모리 상한을 둠"
has_line "$work/svc-proxy" "memswap_limit: ${proxy_mem:-없음}" "compose: oauth2-proxy 는 swap 을 쓰지 않음(memswap_limit = mem_limit)"
# 사용자 헤더를 믿는 출발 주소를 하나로 고정한다. Grafana 는 oauth2-proxy 에서 온 헤더만, oauth2-proxy 는 Caddy 에서 온 X-Forwarded-* 만 믿는다.
proxy_ip=$(sed -nE 's/^ +ipv4_address: ([0-9.]+)$/\1/p' "$work/svc-proxy")
caddy_ip=$(sed -nE 's/^ +ipv4_address: ([0-9.]+)$/\1/p' "$work/svc-caddy")
[[ -n $proxy_ip && -n $caddy_ip ]] || fail "compose: Caddy·oauth2-proxy 의 Grafana 로그인 망 주소를 고정"
lacks "$work/svc-proxy" "default" "compose: oauth2-proxy 는 Grafana 로그인 망에만 둠(Grafana 로 가는 출발 주소가 하나)"
has_line "$work/svc-proxy" "- --upstream=http://grafana:3000" "compose: oauth2-proxy 는 로그인한 요청만 Grafana 로 넘김"
has_line "$work/svc-proxy" "- --reverse-proxy=true" "compose: oauth2-proxy 는 Caddy 뒤에서 X-Forwarded-* 를 읽음"
has_line "$work/svc-proxy" "- --trusted-proxy-ip=${caddy_ip:-없음}" "compose: oauth2-proxy 는 Caddy 에서 온 X-Forwarded-* 만 믿음"
[[ $(grep -c -- '--trusted-proxy-ip=' "$work/svc-proxy") -eq 1 ]] || fail "compose: oauth2-proxy 가 믿는 주소는 Caddy 하나"
has_line "$work/svc-proxy" "- --request-logging=false" "compose: oauth2-proxy 요청 로그(쿼리 문자열이 남음)는 끔. 접속 로그는 Caddy 가 남김"
has_line "$work/svc-grafana" 'GF_AUTH_PROXY_ENABLED: "true"' "compose: Grafana 는 프록시 로그인을 켬"
has_line "$work/svc-grafana" "GF_AUTH_PROXY_WHITELIST: ${proxy_ip:-없음}" "compose: Grafana 는 oauth2-proxy 에서 온 사용자 헤더만 믿음"
grep -qF 'GF_SERVER_ROOT_URL: https://${GRAFANA_SITE_ADDRESS:?' "$work/svc-grafana" || fail "compose: Grafana 링크(경보 메시지)는 공개 주소"
grep -qF 'GF_AUTH_SIGNOUT_REDIRECT_URL: https://${COGNITO_DOMAIN:?' "$work/svc-grafana" || fail "compose: Grafana 로그아웃은 Cognito 로그인도 끊음"
contains "$work/svc-grafana" "%2Foauth2%2Fsign_out" "compose: Cognito 로그아웃 뒤 oauth2-proxy 로그인도 끊음"
has_line "$work/svc-grafana" '- "127.0.0.1:3000:3000"' "compose: 비상 접속(포트 포워딩) 길은 서버 안에서만 열림"
service_block postgres >"$work/svc-postgres"
has_line "$work/svc-postgres" '- "127.0.0.1:5432:5432"' "compose: DB 조회(포트 포워딩) 길은 서버 안에서만 열림"
[[ $(grep -c '^      - "' "$work/svc-postgres") -eq 1 ]] || fail "compose: postgres 가 여는 포트는 서버 안 5432 하나"
grep -qF 'GRAFANA_SITE_ADDRESS: ${GRAFANA_SITE_ADDRESS:?' "$work/svc-caddy" || fail "compose: Caddy 가 Grafana 주소를 받음"
# Caddy 는 Grafana 주소를 oauth2-proxy 로만 넘기고, Grafana 로 바로 넘기는 곳은 없다.
awk '$0 == "{$GRAFANA_SITE_ADDRESS} {" {f = 1} f {print} f && $0 == "}" {exit}' "$here/Caddyfile" >"$work/caddy-grafana"
[[ -s $work/caddy-grafana ]] || fail "Caddyfile: Grafana 주소(GRAFANA_SITE_ADDRESS) 사이트가 있음"
[[ $(grep -c 'reverse_proxy' "$work/caddy-grafana") -eq 1 ]] || fail "Caddyfile: Grafana 사이트는 한 곳으로만 넘김"
has_line "$work/caddy-grafana" "reverse_proxy oauth2-proxy:4180" "Caddyfile: Grafana 사이트는 oauth2-proxy 로 넘김"
lacks "$here/Caddyfile" "grafana:3000" "Caddyfile: Grafana 로 바로 넘기지 않음"
contains "$work/caddy-grafana" "request>headers delete" "Caddyfile: Grafana 사이트 접속 로그에서도 요청 헤더(로그인 쿠키)를 지움"
contains "$work/caddy-grafana" 'request>uri regexp \?.*$ ""' "Caddyfile: Grafana 사이트 접속 로그에서도 쿼리 문자열(로그인 코드)을 지움"

### Grafana 대시보드: 폴더(운영·개발)마다 붙인 경로와 가리키는 데이터 소스
# provisioning 의 대시보드 경로는 compose.yaml 에서 grafana 에 붙어 있어야 한다. 빠지면 그 폴더가 오류 없이 빈 채로 뜬다.
while read -r path; do
  src=$(sed -nE "s#^ +- (\./[^:]+):${path}:ro\$#\1#p" "$work/svc-grafana")
  [[ -n $src ]] || fail "compose: Grafana 대시보드 경로 $path 를 grafana 에 붙임"
  [[ -z $src || -d $here/${src#./} ]] || fail "compose: $path 에 붙이는 $src 폴더가 레포에 있음"
done < <(sed -nE 's/^ +path: (.+)$/\1/p' "$here/observability/grafana/provisioning/dashboards/dashboards.yaml")
# 대시보드가 가리키는 데이터 소스는 datasources.yaml 에 있어야 한다. 틀리면 그 패널만 오류 없이 빈다.
ds_uids=" $(sed -nE 's/^ +uid: (.+)$/\1/p' "$here/observability/grafana/provisioning/datasources/datasources.yaml" | tr '\n' ' ') "
while read -r uid; do
  [[ $ds_uids == *" $uid "* ]] || fail "grafana: 대시보드가 가리키는 데이터 소스 $uid 는 datasources.yaml 에 있음"
done < <(grep -h -A2 '"datasource": {' "$here"/observability/grafana/dashboards*/*.json | sed -nE 's/^ +"uid": "([^"]+)",?$/\1/p' | sort -u)
# 도메인 규칙은 로그 대시보드 질의 네 곳(운영·개발 × 건수 그래프·로그 목록)에 복사돼 있다. 한 곳만 고치면 건수와 목록이 오류 없이 다르게 나뉜다.
logs_dash=("$here/observability/grafana/dashboards/prod-logs.json" "$here/observability/grafana/dashboards-dev/dev-logs.json")
[[ $(grep -ohE 'label_format domain=`[^`]+`' "${logs_dash[@]}" | wc -l) -eq 4 ]] || fail "grafana: 로그 대시보드 질의 네 곳에 도메인 규칙이 있음"
[[ $(grep -ohE 'label_format domain=`[^`]+`' "${logs_dash[@]}" | sort -u | wc -l) -eq 1 ]] || fail "grafana: 도메인 규칙 네 곳이 모두 같음"
# 로그인 연동(카카오·애플)의 로그는 member 로 묶는다. 빠지면 common 으로 가서 member 를 골라도 안 보인다.
[[ $(grep -ohF 'external[.](kakao|apple)|security)[.]' "${logs_dash[@]}" | wc -l) -eq 4 ]] || fail "grafana: 도메인 규칙이 카카오·애플 연동 로그를 member 로 묶음"
# 애플 연결 끊기가 실패해도 탈퇴는 성공이라 API 실패 로그가 없다. 앱이 따로 남기는 문구를 외부 API 실패 대시보드 두 개의 질의 여섯 곳이 찾는다.
apple_unlink_log='애플 연결을 끊지 못했지만 탈퇴는 계속한다: '
[[ $(grep -ohF '(API 요청이 실패했다|애플 연결을 끊지 못했지만 탈퇴는 계속한다): .*detail=' "$here"/observability/grafana/dashboards*/*-external-retry.json | wc -l) -eq 6 ]] || fail "grafana: 외부 API 실패 대시보드가 애플 연결 끊기 실패 로그를 셈"
grep -qF "$apple_unlink_log" "$here/../../core/src/main/kotlin/com/depromeet/checkout/core/auth/AuthService.kt" || fail "grafana: 대시보드가 찾는 애플 연결 끊기 실패 문구가 앱에 있음"
# 도메인 칸 목록(common·기타 뺀 값)과 규칙 안 기능 목록이 같아야 한다. 칸에만 있으면 골라도 비고, 규칙에만 있으면 그 줄이 common 으로 간다.
rule_features=$(grep -ohE 'printf \\" %s \\" \$c\) \\"[a-z ]+\\"' "${logs_dash[0]}" | head -1 | sed -E 's/.*\$c\) \\"(.*)\\"$/\1/' | xargs || true)
for f in "${logs_dash[@]}"; do
  var_features=$(sed -nE 's/^ +"query": "(.+ : .+)",?$/\1/p' "$f" | tr ',' '\n' | sed -E 's/.* : //' | grep -vxE 'common|기타' | xargs || true)
  [[ -n $var_features && $var_features == "$rule_features" ]] || fail "grafana: $(basename "$f") 도메인 칸 목록($var_features)과 규칙 안 기능 목록($rule_features)이 같음"
done
# 예외 종류 칸: 앱은 스택을 메시지를 뺀 사본(MessageRemovedException)으로 남기고 원래 클래스 이름을 메시지에 둔다.
# 클래스 이름이 바뀌면 칸이 오류 없이 사본 이름만 보이므로, 두 대시보드의 조건과 앱의 클래스 이름이 같은지 본다.
[[ $(grep -ohF 'hasSuffix \".MessageRemovedException\" $t }}{{ $t = .error_message }}' "${logs_dash[@]}" | wc -l) -eq 2 ]] || fail "grafana: 로그 대시보드 두 곳의 예외 종류 칸이 MessageRemovedException 이면 메시지를 보임"
grep -q '^class MessageRemovedException ' "$here/../../core/src/main/kotlin/com/depromeet/checkout/core/common/error/ExceptionLogs.kt" || fail "grafana: 대시보드가 찾는 MessageRemovedException 이 앱에 있음"

### 트레이스: 앱 → Alloy(OTLP) → Tempo, 보관은 로그와 같게
service_block tempo >"$work/svc-tempo"
# 상한 없이 두거나 memswap_limit 이 다르면, 넘칠 때 Tempo 만 죽지 않고 서버 전체가 swap 으로 느려진다.
has_line "$work/svc-tempo" "mem_limit: 192m" "compose: Tempo 메모리 상한"
has_line "$work/svc-tempo" "memswap_limit: 192m" "compose: Tempo 는 swap 을 쓰지 않음(memswap_limit = mem_limit)"
lacks "$work/svc-tempo" "ports:" "compose: Tempo 는 서버 포트를 열지 않음"
grep -qE '^    image: grafana/tempo:[0-9]+\.[0-9]+\.[0-9]+$' "$work/svc-tempo" || fail "compose: Tempo 이미지는 버전을 고정"
contains "$here/../../api/src/main/resources/application-prod.yml" "endpoint: http://alloy:4318/v1/traces" "app: 운영 앱은 트레이스를 Alloy 로 보냄"
contains "$here/observability/alloy/config.alloy" 'endpoint = "0.0.0.0:4318"' "alloy: 앱이 보낸 트레이스(OTLP http)를 받음"
contains "$here/observability/alloy/config.alloy" 'endpoint = "tempo:4317"' "alloy: 트레이스를 Tempo 로 넘김"
contains "$here/observability/tempo/config.yaml" "endpoint: 0.0.0.0:4317" "tempo: Alloy 가 넘긴 트레이스(OTLP gRPC)를 받음"
contains "$here/observability/tempo/config.yaml" "processors: [local-blocks]" "tempo: Drilldown 의 API별 그래프를 위해 최근 구간을 모음"
lacks "$here/observability/tempo/config.yaml" "remote_write" "tempo: 트레이스에서 만든 지표를 Prometheus 로 보내지 않음"
contains "$here/observability/tempo/config.yaml" "flush_to_storage: false" "tempo: Drilldown 용으로 모은 구간을 저장소에 한 번 더 쓰지 않음"
# 로그 → 트레이스 링크는 로그가 남은 동안 열려야 한다. 트레이스 보관이 짧으면 오래된 로그의 링크가 빈 화면이 된다.
tempo_retention=$(sed -nE 's/^ +block_retention: (.+)$/\1/p' "$here/observability/tempo/config.yaml")
loki_retention=$(sed -nE 's/^ +retention_period: (.+)$/\1/p' "$here/observability/loki/config.yaml")
[[ -n $tempo_retention && $tempo_retention == "$loki_retention" ]] || fail "tempo: 보관 기간($tempo_retention)은 Loki($loki_retention)와 같음"
contains "$here/observability/grafana/provisioning/datasources/datasources.yaml" "datasourceUid: tempo" "grafana: 로그의 traceId 를 Tempo 트레이스로 잇는 링크"
contains "$here/observability/grafana/provisioning/datasources/datasources.yaml" "datasourceUid: loki" "grafana: 트레이스에서 같은 trace ID 의 로그로 넘어감"

### 앱 지표: 운영 앱은 application-prod.yml 로 /actuator/prometheus 를 열고, 서버 안 Alloy 만 읽는다(개발 서버는 Compose 환경변수로 연다)
contains "$here/../../api/src/main/resources/application-prod.yml" "include: health, prometheus" "app: 운영 앱은 앱 지표를 엶"
grep -qE '^ +include: health$' "$here/../../api/src/main/resources/application.yml" || fail "app: 기본 설정(로컬)은 상태 확인만 엶(개발 서버는 Compose 환경변수로 엶)"
awk '$0 == "{$SITE_ADDRESS} {" {f = 1} f {print} f && $0 == "}" {exit}' "$here/Caddyfile" >"$work/caddy-api"

### Caddyfile: API 사이트는 /api/v1/* 와 상태 확인만 앱으로 넘긴다(허용 목록)
has_line "$work/caddy-api" "@notApi not path /api/v1/* /actuator/health" "Caddyfile: API 사이트는 /api/v1/* 와 /actuator/health 만 허용"
has_line "$work/caddy-api" "respond @notApi 404" "Caddyfile: 허용 목록 밖 경로는 404"
has_line "$work/caddy-api" "log_append @notApi blocked true" "Caddyfile: 막은 요청은 접속 로그에 blocked 를 붙임"
dash="$here/observability/grafana/dashboards/overview.json"
n_caddy=$({ grep -oF 'handled request' "$dash" || true; } | wc -l | tr -d ' ')
n_unblocked=$({ grep -oF '| blocked != \"true\"' "$dash" || true; } | wc -l | tr -d ' ')
n_extract=$({ grep -oF 'blocked=\"blocked\"' "$dash" || true; } | wc -l | tr -d ' ')
[[ $n_caddy -gt 0 && $n_caddy -eq $n_unblocked && $n_caddy -eq $n_extract ]] || fail "대시보드: Caddy 접속 로그를 세는 질의($n_caddy)는 모두 blocked 를 꺼내($n_extract) 막은 요청을 뺌($n_unblocked)"
[[ $(grep -c 'reverse_proxy' "$work/caddy-api") -eq 1 ]] || fail "Caddyfile: API 사이트는 한 곳으로만 넘김"
[[ $(grep -c 'log_skip' "$work/caddy-api") -eq 1 ]] || fail "Caddyfile: 접속 로그에서 빼는 건 한 가지뿐(막은 요청은 남김)"
has_line "$work/caddy-api" "log_skip @health" "Caddyfile: 접속 로그에서 빼는 건 상태 확인"
has_line "$work/caddy-api" "@health path /actuator/health" "Caddyfile: 상태 확인은 /actuator/health 하나"

contains "$here/observability/alloy/config.alloy" '{"__address__" = "app:8080", "job" = "app"},' "alloy: app 지표는 서버 안 app:8080 에서 읽음"
contains "$here/observability/alloy/config.alloy" '{"__address__" = "worker:8080", "job" = "worker"},' "alloy: worker 지표는 서버 안 worker:8080 에서 job=worker 로 읽음"

### app · worker: 같은 이미지를 역할 플래그로 나눠 띄운다
# app 에서 받기 루프 · 예약 작업이 돌면 예약 작업이 두 곳에서 겹쳐 돈다. worker 에서 꺼지면 작업이 처리되지 않는다.
# 플래그 기본값이 켜짐이라 빠뜨려도 오류 없이 뜬다. 운영 · 개발 compose 를 함께 본다.
for env in prod dev; do
  if [[ $env == prod ]]; then file="$here/compose.yaml"; else file="$here/../compose.yaml"; fi
  service_block app "$file" >"$work/svc-$env-app"
  service_block worker "$file" >"$work/svc-$env-worker"
  [[ -s $work/svc-$env-worker ]] || fail "compose($env): worker 서비스가 있음"
  has_line "$work/svc-$env-app" 'WORKER_ENABLED: "false"' "compose($env): app 에서는 작업 큐 받기를 끔"
  has_line "$work/svc-$env-app" 'SCHEDULER_ENABLED: "false"' "compose($env): app 에서는 예약 작업을 끔"
  has_line "$work/svc-$env-worker" 'WORKER_ENABLED: "true"' "compose($env): worker 에서 작업 큐 받기를 켬"
  has_line "$work/svc-$env-worker" 'SCHEDULER_ENABLED: "true"' "compose($env): worker 에서 예약 작업을 켬"
  has_line "$work/svc-$env-worker" "SPRING_APPLICATION_NAME: checkout-worker" "compose($env): worker 트레이스 이름은 checkout-worker"
  [[ $(grep '^    image:' "$work/svc-$env-app") == "$(grep '^    image:' "$work/svc-$env-worker")" ]] || fail "compose($env): app 과 worker 는 같은 이미지·태그"
  lacks "$work/svc-$env-worker" "ports:" "compose($env): worker 는 서버 포트를 열지 않음"
done
cp "$work/svc-prod-app" "$work/svc-app"
cp "$work/svc-prod-worker" "$work/svc-worker"
lacks "$here/Caddyfile" "worker:" "Caddyfile: worker 로는 넘기지 않음"
mem=$(sed -nE 's/^    mem_limit: ([0-9]+m)$/\1/p' "$work/svc-app")
[[ -n $mem ]] || fail "compose: app 메모리 상한을 둠"
has_line "$work/svc-app" "memswap_limit: ${mem:-없음}" "compose: app 은 swap 을 쓰지 않음(memswap_limit = mem_limit)"
# worker 만 swap 256 을 허용한다. 뒤에서 도는 작업이라 느려지는 편이 OOM 으로 작업이 끊기는 것보다 낫고, 쓰기 시작하면 경보가 울린다.
worker_mem=$(sed -nE 's/^    mem_limit: ([0-9]+)m$/\1/p' "$work/svc-worker")
[[ -n $worker_mem ]] || fail "compose: worker 메모리 상한을 둠"
has_line "$work/svc-worker" "memswap_limit: $(( ${worker_mem:-0} + 256 ))m" "compose: worker 는 swap 256 까지만 씀(memswap_limit = mem_limit + 256)"
contains "$here/observability/grafana/provisioning/alerting/rules.yaml" "uid: worker-swap-used" "grafana: worker 가 swap 을 쓰면 경보"
# 작업 실패 · 예약 작업 로그는 worker 에서, 발행 · API 로그는 app 에서 나온다. app 만 보는 질의가 남으면 경보가 오류 없이 조용해진다.
contains "$here/observability/alloy/config.alloy" 'selector = "{container=~\"checkout-(app|worker)-1\"}"' "alloy: worker 로그도 수준(level) 라벨을 꺼냄"
contains "$here/observability/alloy/config.alloy" 'address = "http://worker:8080/actuator/health"' "alloy: worker 상태를 서버 안에서 봄"
contains "$here/observability/grafana/provisioning/alerting/rules.yaml" "uid: worker-health" "grafana: worker 상태 검사가 실패하면 경보"
for f in "$here"/observability/grafana/provisioning/alerting/*.yaml "$here"/observability/grafana/provisioning/datasources/datasources.yaml \
  "$here"/observability/grafana/dashboards/*.json "$here"/observability/grafana/dashboards-dev/*.json "$here"/observability/alloy/config.alloy \
  "$here"/../observability/alloy/config.alloy; do
  ! grep -qE 'container=\\?"checkout-app-1\\?"|name=\\?"checkout-app-1\\?"' "$f" || fail "관측: $(basename "$f") 에 app 컨테이너만 보는 질의가 없음(worker 도 봄)"
done

### 컨테이너 지표: cAdvisor 가 containerd 가 다시 시작한 뒤에도 새 컨테이너를 잡는다
# containerd 는 다시 시작할 때 소켓 파일을 새로 만든다. 소켓 파일 하나를 연결하면 Alloy 는 지워진 옛 소켓을 계속 봐서
# 그 뒤에 뜬 컨테이너를 등록하지 못한다(#251). 폴더를 연결해야 새 소켓이 보인다.
service_block alloy >"$work/svc-alloy"
has_line "$work/svc-alloy" "- /run/containerd:/run/containerd:ro" "compose: alloy 는 containerd 소켓 폴더를 연결함"
lacks "$work/svc-alloy" "/run/containerd/containerd.sock:" "compose: alloy 는 containerd 소켓 파일 하나를 연결하지 않음"
contains "$here/observability/grafana/provisioning/alerting/rules.yaml" "uid: app-container-metrics-missing" "grafana: app · worker 컨테이너 지표가 없으면 경보"

### 개발 Caddyfile: 운영 Grafana 가 개발 Loki 를 읽는 길
# 개발 Loki 를 바깥에서 지키는 유일한 관문이다. 운영 서버 IP → GET 만 → Basic 인증 → Loki 순서여야 한다.
# 운영 서버의 링크 수집기도 같은 IP 에서 나가므로 IP 검사만으로는 막지 못한다.
dev_caddy="$here/../Caddyfile"
sed -E 's/^[[:space:]]+//' "$dev_caddy" | awk '$0 == "handle /loki/api/v1/* {" {f = 1} f {print} f && $0 == "handle {" {exit}' >"$work/caddy-dev-loki"
[[ -s $work/caddy-dev-loki ]] || fail "dev Caddyfile: /loki/api/v1/* 경로가 있음"
prev=0
for want in 'route {' '@outside not remote_ip {$LOKI_READER_IP}' 'respond @outside 403' '@notRead not method GET' 'respond @notRead 405' 'basic_auth {' 'grafana {$LOKI_READER_PASSWORD_HASH}' 'reverse_proxy loki:3100'; do
  n=$(grep -nxF -- "$want" "$work/caddy-dev-loki" | head -1 | cut -d: -f1 || true)
  [[ -n $n && $n -gt $prev ]] || fail "dev Caddyfile: Loki 경로에 '$want' 가 앞 검사 뒤에 있음"
  prev=${n:-$prev}
done
[[ $(grep -c 'loki:3100' "$dev_caddy" || true) -eq 1 ]] || fail "dev Caddyfile: Loki 로 넘기는 곳은 /loki/api/v1/* 한 곳뿐"

### 개발 Caddyfile: 운영 Grafana 가 개발 Prometheus 를 읽는 길, 앱 지표는 바깥으로 넘기지 않음
# Loki 경로와 같은 관문이다. 운영 서버 IP → GET 만 → Basic 인증 → Prometheus 순서여야 하고, 읽기 API(/api/v1/*)만 넘긴다.
sed -E 's/^[[:space:]]+//' "$dev_caddy" | awk '$0 == "handle /prometheus/api/v1/* {" {f = 1} f {print} f && $0 == "handle {" {exit}' >"$work/caddy-dev-prom"
[[ -s $work/caddy-dev-prom ]] || fail "dev Caddyfile: /prometheus/api/v1/* 경로가 있음"
prev=0
for want in 'route {' '@outside not remote_ip {$LOKI_READER_IP}' 'respond @outside 403' '@notRead not method GET' 'respond @notRead 405' 'basic_auth {' 'grafana {$LOKI_READER_PASSWORD_HASH}' 'uri strip_prefix /prometheus' 'reverse_proxy prometheus:9090'; do
  n=$(grep -nxF -- "$want" "$work/caddy-dev-prom" | head -1 | cut -d: -f1 || true)
  [[ -n $n && $n -gt $prev ]] || fail "dev Caddyfile: Prometheus 경로에 '$want' 가 앞 검사 뒤에 있음"
  prev=${n:-$prev}
done
[[ $(grep -c 'prometheus:9090' "$dev_caddy" || true) -eq 1 ]] || fail "dev Caddyfile: Prometheus 로 넘기는 곳은 /prometheus/api/v1/* 한 곳뿐"
sed -E 's/^[[:space:]]+//' "$dev_caddy" | awk '$0 == "@actuator {" {f = 1} f {print} f && $0 == "reverse_proxy app:8080" {exit}' >"$work/caddy-dev-actuator"
for want in 'path /actuator /actuator/*' 'not path /actuator/health' 'respond @actuator 404' 'reverse_proxy app:8080'; do
  grep -qxF -- "$want" "$work/caddy-dev-actuator" || fail "dev Caddyfile: /actuator 는 health 만 앱으로 넘김('$want')"
done
awk '/name: Prometheus \(개발\)/{f = 1} f {print} f && /httpMethod:/ {exit}' "$here/observability/grafana/provisioning/datasources/datasources.yaml" >"$work/ds-prom-dev"
contains "$work/ds-prom-dev" "url: https://dev-api.check-out.dev/prometheus" "grafana: Prometheus (개발)은 개발 Caddy 의 /prometheus 로 읽음"
contains "$work/ds-prom-dev" "httpMethod: GET" "grafana: Prometheus (개발)은 GET 으로 질의함(개발 Caddy 가 GET 만 넘김)"
contains "$work/ds-prom-dev" 'basicAuthPassword: $DEV_LOKI_PASSWORD' "grafana: Prometheus (개발)은 Loki (개발)과 같은 비밀번호를 씀"

### install.sh
repo_root="$(cd "$here/../.." && pwd)"
mkdir -p "$work/tar/checkout-server-x/deploy"
cp -R "$repo_root/deploy/prod" "$work/tar/checkout-server-x/deploy/"
tar -czf "$work/src.tar.gz" -C "$work/tar" checkout-server-x
rm -rf "$work/srv" && mkdir -p "$work/srv/observability/grafana" "$work/units"
# 새 compose.yaml 이 필수로 읽는 값이 모두 있는 .env
grep -oE '\$\{[A-Z_][A-Z0-9_]*:\?' "$here/compose.yaml" | sed -E 's/^\$\{//; s/:\?$//' | sort -u | sed 's/$/=x/' >"$work/srv/.env"
cp "$work/srv/.env" "$work/env-keep"
echo "old" >"$work/srv/observability/grafana/removed-rule.yaml"
inode() { stat -c '%i' "$1" 2>/dev/null || stat -f '%i' "$1"; }
mkdir -p "$work/srv/observability/grafana/dashboards"
obs_inode=$(inode "$work/srv/observability/grafana/dashboards")
ref=0123456789abcdef0123456789abcdef01234567
run_install() {
  set +e
  CHECKOUT_DIR="$work/srv" CHECKOUT_UNIT_DIR="$work/units" CHECKOUT_TARBALL="$work/src.tar.gz" CHECKOUT_SKIP_SYSTEMCTL=1 \
    "$here/install.sh" "$@" >"$work/out" 2>&1
  status=$?
  set -e
}
run_install main
[[ $status -ne 0 ]] || fail "install: 커밋 SHA 가 아니면 실패"
# 새 compose.yaml 이 필수로 읽는 값이 .env 에 없으면 아무것도 바꾸지 않고 멈춘다(그대로 두면 백업까지 멈춤).
grep -v '^GRAFANA_ADMIN_PASSWORD=' "$work/env-keep" >"$work/srv/.env"
run_install "$ref"
[[ $status -ne 0 ]] || fail "install: compose 가 필수로 읽는 값이 .env 에 없으면 실패"
contains "$work/out" "GRAFANA_ADMIN_PASSWORD" "install: 없는 값의 이름을 알림"
[[ ! -e $work/srv/compose.yaml ]] || fail "install: 멈출 때는 파일을 바꾸지 않음"
cp "$work/env-keep" "$work/srv/.env"
run_install "$ref"
[[ $status -eq 0 ]] || fail "install: 성공 ($(cat "$work/out"))"
for f in compose.yaml Caddyfile write-env.sh backup.sh log-archive.sh deploy.sh observability/alloy/config.alloy observability/grafana/provisioning/alerting/rules.yaml observability/grafana/provisioning/alerting/user-features.yaml observability/grafana/provisioning/alerting/contact-points.yaml; do
  [[ -f $work/srv/$f ]] || fail "install: $f 를 둠"
done
[[ $(file_mode "$work/srv/backup.sh") == 700 ]] || fail "install: 스크립트는 700"
[[ $(file_mode "$work/srv/deploy.sh") == 700 ]] || fail "install: 배포 스크립트는 700"
[[ -f $work/units/checkout-backup.timer ]] || fail "install: 백업 타이머를 둠"
[[ -f $work/units/checkout-log-archive.timer ]] || fail "install: 로그 보관 타이머를 둠"
[[ ! -e $work/srv/observability/grafana/removed-rule.yaml ]] || fail "install: 레포에서 지운 관측 설정은 서버에서도 지움"
[[ $(inode "$work/srv/observability/grafana/dashboards") == "$obs_inode" ]] || fail "install: 관측 설정 폴더를 지우지 않고 그 자리에서 덮어씀(떠 있는 컨테이너가 계속 봄)"
[[ -f $work/srv/observability/grafana/dashboards/overview.json ]] || fail "install: 대시보드를 둠"
[[ -f $work/srv/observability/grafana/dashboards-dev/dev-logs.json ]] || fail "install: 개발 폴더 대시보드를 둠"
[[ $(file_mode "$work/srv/observability/grafana/provisioning/alerting/rules.yaml") == 644 ]] || fail "install: 관측 설정은 컨테이너가 읽게 644"
[[ -d $work/srv/metrics ]] || fail "install: 지표 폴더를 만듦"
[[ ! -e $work/srv/test-scripts.sh ]] || fail "install: 테스트 스크립트는 두지 않음"
cmp -s "$work/srv/.env" "$work/env-keep" || fail "install: .env 를 건드리지 않음"
[[ $(cat "$work/srv/DEPLOYED_REF") == "$ref" ]] || fail "install: 올린 커밋을 남김"

if ((failures > 0)); then
  echo "$failures 개 실패" >&2
  exit 1
fi
echo "모두 통과"
