#!/usr/bin/env bash
# deploy/prod 의 서버 스크립트(write-env.sh, backup.sh, install.sh)를 가짜 aws·docker 로 검사한다.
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
cat >"$work/bin/docker" <<'FAKE'
#!/usr/bin/env bash
printf '%s\n' "$*" >>"$FAKE/docker-args"
case "$*" in
  *pg_dump*) cat "$FAKE/dump" ;;
  *pg_isready*) true ;;
  *pg_restore*) cat >/dev/null; [[ ! -f $FAKE/restore-fail ]] ;;
  *) echo "fake docker: 모르는 명령 $*" >&2; exit 1 ;;
esac
FAKE
chmod +x "$work/bin/aws" "$work/bin/docker"

export FAKE="$work"
run() { # 스크립트 이름, 나머지 인자. 출력은 $work/out, 종료 코드는 $status
  local script=$1; shift
  rm -f "$work/aws-args" "$work/docker-args" "$work/uploaded"
  set +e
  PATH="$work/bin:$PATH" CHECKOUT_DIR="$work/srv" "$here/$script" "$@" >"$work/out" 2>&1
  status=$?
  set -e
}

file_mode() { stat -c '%a' "$1" 2>/dev/null || stat -f '%Lp' "$1"; }

### write-env.sh
mkdir -p "$work/srv"
tab=$'\t'
required="SPRING_PROFILES_ACTIVE SITE_ADDRESS DB_NAME DB_USERNAME DB_PASSWORD JWT_SECRET SQS_REGION SQS_QUEUE_URL AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY"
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
contains "$env" "APP_IMAGE_TAG='main'" "write-env: .env 가 없으면 APP_IMAGE_TAG 는 main"
[[ $(file_mode "$env") == 600 ]] || fail "write-env: .env 권한은 600"
lacks "$work/out" "value-of-" "write-env: 값을 화면에 출력하지 않음"
contains "$work/out" "KAKAO_CLIENT_ID" "write-env: 없는 선택 값은 이름을 알림"
contains "$work/out" "앱이 뜨지 않음" "write-env: 기동에 필요한 값이 없으면 앱이 뜨지 않는다고 알림"
grep "앱이 뜨지 않음" "$work/out" | grep -qF "KAKAO_ALLOWED_REDIRECT_URIS" || fail "write-env: 카카오 앱 정보가 없으면 기동을 막는 값으로 알림"
grep "앱이 뜨지 않음" "$work/out" | grep -qF "KAKAO_ADMIN_KEY" && fail "write-env: 어드민 키는 기동을 막지 않음"
contains "$work/aws-args" "--with-decryption" "write-env: SecureString 을 복호화해 받음"
[[ -z $(find "$work/srv" -name '.env*.*') ]] || fail "write-env: 임시 파일을 남기지 않음"

# 기동에 필요한 값이 모두 있으면 경고하지 않는다.
cp "$work/params" "$work/params-base"
for name in KAKAO_CLIENT_ID KAKAO_CLIENT_SECRET KAKAO_ALLOWED_REDIRECT_URIS GEMINI_API_KEY; do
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
[[ $(grep -c '^APP_IMAGE_TAG=' "$env") -eq 1 ]] || fail "write-env: APP_IMAGE_TAG 는 한 줄"

# 필수 값이 빠지면 실패하고 기존 .env 를 바꾸지 않는다.
cp "$env" "$work/env-before"
grep -v "/JWT_SECRET$tab" "$work/params" >"$work/tmp" && cp "$work/params" "$work/params-full" && mv "$work/tmp" "$work/params"
run write-env.sh
[[ $status -ne 0 ]] || fail "write-env: 필수 값이 없으면 실패"
contains "$work/out" "JWT_SECRET" "write-env: 없는 필수 값의 이름을 알림"
cmp -s "$env" "$work/env-before" || fail "write-env: 실패하면 기존 .env 를 그대로 둠"
mv "$work/params-full" "$work/params"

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

head -c 100 /dev/zero >"$work/dump"
run backup.sh
[[ $status -ne 0 ]] || fail "backup: 하한보다 작은 덤프는 실패"
[[ ! -f $work/aws-args ]] || ! grep -q put-object "$work/aws-args" || fail "backup: 작은 덤프는 올리지 않음"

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

### install.sh
repo_root="$(cd "$here/../.." && pwd)"
mkdir -p "$work/tar/checkout-server-x/deploy"
cp -R "$repo_root/deploy/prod" "$work/tar/checkout-server-x/deploy/"
tar -czf "$work/src.tar.gz" -C "$work/tar" checkout-server-x
rm -rf "$work/srv" && mkdir -p "$work/srv" "$work/units"
echo "keep" >"$work/srv/.env"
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
run_install "$ref"
[[ $status -eq 0 ]] || fail "install: 성공 ($(cat "$work/out"))"
for f in compose.yaml Caddyfile write-env.sh backup.sh; do
  [[ -f $work/srv/$f ]] || fail "install: $f 를 둠"
done
[[ $(file_mode "$work/srv/backup.sh") == 700 ]] || fail "install: 스크립트는 700"
[[ -f $work/units/checkout-backup.timer ]] || fail "install: 백업 타이머를 둠"
[[ ! -e $work/srv/test-scripts.sh ]] || fail "install: 테스트 스크립트는 두지 않음"
[[ $(cat "$work/srv/.env") == keep ]] || fail "install: .env 를 건드리지 않음"
[[ $(cat "$work/srv/DEPLOYED_REF") == "$ref" ]] || fail "install: 올린 커밋을 남김"

if ((failures > 0)); then
  echo "$failures 개 실패" >&2
  exit 1
fi
echo "모두 통과"
