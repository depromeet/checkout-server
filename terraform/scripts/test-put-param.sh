#!/usr/bin/env bash
# put-param.sh 를 가짜 aws 로 검사한다. 값이 명령 인자·화면에 나오지 않는지, 임시 파일을 남기지 않는지, 허용한 이름만 받는지 본다.
# 실행: terraform/scripts/test-put-param.sh
set -euo pipefail

script="$(cd "$(dirname "$0")" && pwd)/put-param.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
failures=0

fail() { echo "FAIL: $1" >&2; failures=$((failures + 1)); }

# 가짜 aws: 인자를 기록하고, --cli-input-json 으로 받은 파일의 내용·권한·경로를 남긴 뒤 버전을 출력한다.
mkdir -p "$work/bin"
cat >"$work/bin/aws" <<'FAKE'
#!/usr/bin/env bash
printf '%s\n' "$@" >"$FAKE_AWS_DIR/args"
prev=""
for arg in "$@"; do
  if [[ "$prev" == "--cli-input-json" ]]; then
    file=${arg#file://}
    cp "$file" "$FAKE_AWS_DIR/stdin"
    echo "$file" >"$FAKE_AWS_DIR/input-path"
    stat -c '%a' "$file" >"$FAKE_AWS_DIR/input-mode" 2>/dev/null || stat -f '%Lp' "$file" >"$FAKE_AWS_DIR/input-mode"
  fi
  prev=$arg
done
echo 3
FAKE
chmod +x "$work/bin/aws"

# put-param.sh 를 실행한다. 인자: 이름, 값. 출력(표준 출력+오류)은 $work/out, 종료 코드는 $status.
run() {
  rm -f "$work/args" "$work/stdin" "$work/input-path" "$work/input-mode"
  set +e
  printf '%s\n' "$2" | PATH="$work/bin:$PATH" FAKE_AWS_DIR="$work" "$script" "$1" >"$work/out" 2>&1
  status=$?
  set -e
}

json_field() { python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))[sys.argv[2]])' "$work/stdin" "$1"; }

# 1. 비밀값: SecureString 으로, 값은 표준 입력(JSON)으로만 넘기고 인자·화면에는 없다.
secret='sk-ant-test-Value"with\quote'
run ANTHROPIC_API_KEY "$secret"
[[ $status -eq 0 ]] || fail "비밀값 저장이 성공해야 하는데 종료 코드 $status: $(cat "$work/out")"
[[ "$(json_field Name)" == "/checkout/prod/env/ANTHROPIC_API_KEY" ]] || fail "이름이 /checkout/prod/env/ANTHROPIC_API_KEY 여야 함"
[[ "$(json_field Type)" == "SecureString" ]] || fail "비밀값은 SecureString 이어야 함"
[[ "$(json_field Value)" == "$secret" ]] || fail "따옴표·역슬래시가 든 값도 그대로 저장돼야 함"
[[ "$(json_field Overwrite)" == "True" ]] || fail "이미 있는 값을 덮어써야 함"
grep -qF -- "$secret" "$work/args" && fail "값이 aws 명령 인자에 있으면 안 됨"
grep -qF -- "sk-ant" "$work/out" && fail "값이 화면에 나오면 안 됨"
grep -qx -- "--cli-input-json" "$work/args" || fail "aws 에 --cli-input-json 으로 넘겨야 함"
[[ "$(cat "$work/input-mode")" == "600" ]] || fail "값을 담은 임시 파일은 본인만 읽을 수 있어야 함(600)"
[[ -e "$(cat "$work/input-path")" ]] && fail "값을 담은 임시 파일은 끝나면 지워야 함"

# Grafana 경보를 보낼 디스코드 웹훅도 비밀값이다(URL 을 가진 사람은 그 채널에 글을 올릴 수 있다).
run DISCORD_WEBHOOK_URL "https://discord.com/api/webhooks/1/test-token"
[[ $status -eq 0 ]] || fail "디스코드 웹훅 저장이 성공해야 함"
[[ "$(json_field Type)" == "SecureString" ]] || fail "DISCORD_WEBHOOK_URL 은 SecureString 이어야 함"

# Grafana 로그인(oauth2-proxy)의 클라이언트 비밀값과 쿠키 서명 키도 비밀값이다(쿠키 서명 키가 있으면 로그인 쿠키를 만들 수 있다).
for name in OAUTH2_PROXY_CLIENT_SECRET OAUTH2_PROXY_COOKIE_SECRET; do
  run "$name" "test-value"
  [[ $status -eq 0 ]] || fail "$name 저장이 성공해야 함"
  [[ "$(json_field Type)" == "SecureString" ]] || fail "$name 은 SecureString 이어야 함"
done

# 운영 Grafana 가 개발 서버 Loki 를 읽는 Basic 인증 비밀번호도 비밀값이다(있으면 개발 로그를 읽을 수 있다).
run DEV_LOKI_PASSWORD "test-value"
[[ $status -eq 0 ]] || fail "DEV_LOKI_PASSWORD 저장이 성공해야 함"
[[ "$(json_field Type)" == "SecureString" ]] || fail "DEV_LOKI_PASSWORD 는 SecureString 이어야 함"

# 애플 .p8 키와 애플 토큰 암호화 키도 비밀값이다.
for name in APPLE_PRIVATE_KEY CREDENTIAL_ENCRYPTION_KEY; do
  run "$name" "test-value"
  [[ $status -eq 0 ]] || fail "$name 저장이 성공해야 함"
  [[ "$(json_field Type)" == "SecureString" ]] || fail "$name 은 SecureString 이어야 함"
done
# .p8 파일을 그대로 넣으면 첫 줄만 읽힌다. SSM 에 넣기 전에 막는다.
run APPLE_PRIVATE_KEY "-----BEGIN"
[[ $status -ne 0 ]] || fail "APPLE_PRIVATE_KEY 에 .p8 원본은 거절해야 함"
[[ -e "$work/args" ]] && fail "APPLE_PRIVATE_KEY 에 .p8 원본일 때 aws 를 부르면 안 됨"

# 2. 비밀이 아닌 설정은 String.
for name in APPLE_TEAM_ID APPLE_KEY_ID APPLE_WEB_CLIENT_ID APPLE_APP_ID APPLE_ALLOWED_REDIRECT_URIS; do
  run "$name" "test-value"
  [[ $status -eq 0 ]] || fail "$name 저장이 성공해야 함"
  [[ "$(json_field Type)" == "String" ]] || fail "$name 은 String 이어야 함"
done
run KAKAO_ALLOWED_REDIRECT_URIS "https://example.com/callback"
[[ $status -eq 0 ]] || fail "설정 저장이 성공해야 함"
[[ "$(json_field Type)" == "String" ]] || fail "KAKAO_ALLOWED_REDIRECT_URIS 는 String 이어야 함"

# Grafana 주소와 Cognito 설정(로그인 도메인, 발급자 주소, 클라이언트 ID)은 로그인할 때 브라우저 주소에 드러나는 값이다.
for name in GRAFANA_SITE_ADDRESS COGNITO_DOMAIN OAUTH2_PROXY_OIDC_ISSUER_URL OAUTH2_PROXY_CLIENT_ID; do
  run "$name" "test-value"
  [[ $status -eq 0 ]] || fail "$name 저장이 성공해야 함"
  [[ "$(json_field Type)" == "String" ]] || fail "$name 은 String 이어야 함"
done

# 운영 트레이싱을 끄는 스위치(true/false)는 비밀이 아니다.
for name in TRACING_ENABLED TRACING_DB_ENABLED; do
  run "$name" "false"
  [[ $status -eq 0 ]] || fail "$name 저장이 성공해야 함"
  [[ "$(json_field Type)" == "String" ]] || fail "$name 은 String 이어야 함"
  run "$name" "true"
  [[ $status -eq 0 ]] || fail "$name 에 true 저장이 성공해야 함"
  # true/false 가 아니면 앱이 설정을 읽지 못해 뜨지 않는다. 오타는 SSM 에 넣기 전에 막는다.
  for bad in flase False 0 "false "; do
    run "$name" "$bad"
    [[ $status -ne 0 ]] || fail "$name 에 '$bad' 는 거절해야 함"
    [[ -e "$work/args" ]] && fail "$name 에 '$bad' 일 때 aws 를 부르면 안 됨"
  done
done

# 3. Terraform 이 관리하는 이름이나 모르는 이름은 받지 않고 aws 를 부르지 않는다.
for name in JWT_SECRET DB_PASSWORD SQS_QUEUE_URL NOT_A_PARAM "../ANTHROPIC_API_KEY"; do
  run "$name" "anything"
  [[ $status -ne 0 ]] || fail "$name 은 거절해야 함"
  [[ -e "$work/args" ]] && fail "$name 일 때 aws 를 부르면 안 됨"
done

# 4. 빈 값은 받지 않는다.
run GEMINI_API_KEY ""
[[ $status -ne 0 ]] || fail "빈 값은 거절해야 함"
[[ -e "$work/args" ]] && fail "빈 값일 때 aws 를 부르면 안 됨"

# 5. 인자가 없으면 사용법을 보이고 실패한다.
set +e
PATH="$work/bin:$PATH" FAKE_AWS_DIR="$work" "$script" </dev/null >"$work/out" 2>&1
status=$?
set -e
[[ $status -ne 0 ]] || fail "인자가 없으면 실패해야 함"

if ((failures > 0)); then
  echo "$failures 개 실패" >&2
  exit 1
fi
echo "put-param.sh 테스트 통과"
