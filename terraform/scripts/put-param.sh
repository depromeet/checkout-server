#!/usr/bin/env bash
# 사람이 정하는 운영 앱 환경변수를 SSM Parameter Store 에 넣는다. 서버는 배포 때 이 값으로 .env 를 만든다.
#
#   terraform/scripts/put-param.sh <이름>      # 값은 화면에 보이지 않게 입력한다
#   pbpaste | terraform/scripts/put-param.sh <이름>   # 클립보드에서 넣을 때
#
# - 값은 명령 인자로 넘기지 않는다(ps·셸 기록에 남는다). AWS CLI 는 파이프로 JSON 을 읽지 못해서,
#   본인만 읽을 수 있는 임시 파일(600)에 잠깐 쓰고 끝나면(실패·중단 포함) 지운다.
# - 화면에는 이름과 버전만 출력한다.
# - Terraform 이 만드는 이름(JWT_SECRET, DB_PASSWORD, SQS_QUEUE_URL 등)은 받지 않는다. 덮어쓰면 Terraform 과 어긋난다.
# - AWS_PROFILE(기본 checkout-prod), AWS_REGION(기본 ap-northeast-2)을 쓴다.
set -euo pipefail

env_path="/checkout/prod/env"

# 이름 → 종류. 비밀이 아닌 설정만 String 이다.
type_of() {
  case "$1" in
    KAKAO_CLIENT_ID | KAKAO_CLIENT_SECRET | KAKAO_ADMIN_KEY) echo SecureString ;;
    # 애플 .p8 키(base64 한 줄)와 DB 에 둔 애플 토큰을 암호화하는 키.
    APPLE_PRIVATE_KEY | CREDENTIAL_ENCRYPTION_KEY) echo SecureString ;;
    ANTHROPIC_API_KEY | GEMINI_API_KEY) echo SecureString ;;
    AWS_ACCESS_KEY_ID | AWS_SECRET_ACCESS_KEY) echo SecureString ;;
    DISCORD_WEBHOOK_URL) echo SecureString ;;
    OAUTH2_PROXY_CLIENT_SECRET | OAUTH2_PROXY_COOKIE_SECRET) echo SecureString ;;
    DEV_LOKI_PASSWORD) echo SecureString ;;
    KAKAO_ALLOWED_REDIRECT_URIS) echo String ;;
    APPLE_TEAM_ID | APPLE_KEY_ID | APPLE_WEB_CLIENT_ID | APPLE_APP_ID | APPLE_ALLOWED_REDIRECT_URIS) echo String ;;
    GRAFANA_SITE_ADDRESS | COGNITO_DOMAIN | OAUTH2_PROXY_OIDC_ISSUER_URL | OAUTH2_PROXY_CLIENT_ID) echo String ;;
    # 운영 트레이싱을 끄는 스위치(true/false). 넣지 않으면 켜진 채다(docs/deployment.md 7절 "트레이스").
    TRACING_ENABLED | TRACING_DB_ENABLED) echo String ;;
    *) return 1 ;;
  esac
}

usage() {
  echo "사용: $0 <이름>" >&2
  echo "이름: KAKAO_CLIENT_ID KAKAO_CLIENT_SECRET KAKAO_ADMIN_KEY KAKAO_ALLOWED_REDIRECT_URIS" >&2
  echo "      APPLE_TEAM_ID APPLE_KEY_ID APPLE_PRIVATE_KEY APPLE_WEB_CLIENT_ID APPLE_APP_ID APPLE_ALLOWED_REDIRECT_URIS CREDENTIAL_ENCRYPTION_KEY" >&2
  echo "      ANTHROPIC_API_KEY GEMINI_API_KEY AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY" >&2
  echo "      DISCORD_WEBHOOK_URL" >&2
  echo "      GRAFANA_SITE_ADDRESS COGNITO_DOMAIN OAUTH2_PROXY_OIDC_ISSUER_URL OAUTH2_PROXY_CLIENT_ID" >&2
  echo "      OAUTH2_PROXY_CLIENT_SECRET OAUTH2_PROXY_COOKIE_SECRET" >&2
  echo "      DEV_LOKI_PASSWORD" >&2
  echo "      TRACING_ENABLED TRACING_DB_ENABLED" >&2
  exit 2
}

[[ $# -eq 1 ]] || usage
name=$1
type=$(type_of "$name") || { echo "받지 않는 이름: $name" >&2; usage; }

if [[ -t 0 ]]; then
  printf '%s 값 (입력은 보이지 않음): ' "$name" >&2
  IFS= read -rs value
  printf '\n' >&2
else
  IFS= read -r value || true
fi
[[ -n "$value" ]] || { echo "값이 비어 있다" >&2; exit 1; }
# .p8 파일을 그대로 붙여 넣으면 첫 줄만 읽혀 키가 잘린다. base64 한 줄로 바꾼 값만 받는다.
if [[ $name == APPLE_PRIVATE_KEY && $value == -----* ]]; then
  echo "$name 은 .p8 파일을 base64 한 줄로 바꿔 넣는다: base64 < 키.p8 | tr -d '\n'" >&2
  exit 1
fi
# 트레이싱 스위치는 true/false 만 받는다. 다른 값이면 운영 앱이 설정을 읽지 못해 뜨지 않는다.
case "$name" in
  TRACING_ENABLED | TRACING_DB_ENABLED)
    [[ $value == true || $value == false ]] || { echo "$name 은 true 또는 false 만 받는다" >&2; exit 1; } ;;
esac

# 값은 printf(셸 내장, 프로세스 인자에 안 남음) → python(JSON 만들기) → 임시 파일 → aws 로만 흐른다.
umask 077
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT INT TERM
printf '%s' "$value" |
  python3 -I -c '
import json, sys
name, type_ = sys.argv[1], sys.argv[2]
print(json.dumps({"Name": name, "Type": type_, "Value": sys.stdin.read(), "Overwrite": True}))
' "$env_path/$name" "$type" >"$tmp/input.json"

version=$(
  aws ssm put-parameter \
    --profile "${AWS_PROFILE:-checkout-prod}" \
    --region "${AWS_REGION:-ap-northeast-2}" \
    --cli-input-json "file://$tmp/input.json" \
    --query Version --output text
)
rm -rf "$tmp"
unset value

echo "$env_path/$name ($type) 버전 $version 저장"
