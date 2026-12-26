#!/usr/bin/env bash
# SSM Parameter Store(/checkout/prod/env/<이름>)의 값으로 운영 서버의 /srv/checkout/.env 를 만든다.
# root 로 실행한다. 서버의 AWS 자격 증명(SSM 노드 역할)은 root 에만 있다.
#   sudo /srv/checkout/write-env.sh
# 값은 화면·로그에 남기지 않고 이름만 출력한다. .env 는 root 600 이고, 다 쓴 뒤 한 번에 바꿔 넣는다.
# APP_IMAGE_TAG 는 SSM 에 없고 배포(deploy.sh)가 정한다(이력 태그@digest). 이전 .env 의 값을 그대로 두고, 없으면 production 이다.
# 바뀐 값은 그 값을 쓰는 컨테이너를 다시 만들어야 반영된다(앱 값은 docker compose up -d --force-recreate --no-deps app worker,
# DISCORD_WEBHOOK_URL 은 grafana, Grafana 로그인 값은 caddy·oauth2-proxy·grafana).
set -euo pipefail
umask 077

dir=${CHECKOUT_DIR:-/srv/checkout}
param_path=/checkout/prod/env
region=ap-northeast-2
env_file="$dir/.env"

# Terraform 이 만드는 값, SQS 키, Grafana 경보를 보낼 디스코드 웹훅, Grafana 로그인(Cognito·oauth2-proxy) 값.
# 하나라도 없으면 .env 를 만들지 않는다.
# compose.yaml 이 ${이름:?} 로 필수로 읽는 값은 모두 여기 둔다. 없는 채로 .env 를 만들면 배포의 docker compose pull·up 이 멈춘다.
required=(SPRING_PROFILES_ACTIVE SITE_ADDRESS DB_NAME DB_USERNAME DB_PASSWORD JWT_SECRET SQS_REGION SQS_QUEUE_URL S3_REGION S3_IMAGE_BUCKET AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY GRAFANA_ADMIN_PASSWORD DISCORD_WEBHOOK_URL GRAFANA_SITE_ADDRESS COGNITO_DOMAIN OAUTH2_PROXY_OIDC_ISSUER_URL OAUTH2_PROXY_CLIENT_ID OAUTH2_PROXY_CLIENT_SECRET OAUTH2_PROXY_COOKIE_SECRET)
# 사람이 put-param.sh 로 넣는 값. 없어도 .env 는 만들고 이름만 알린다.
# 이 중 카카오 앱 정보 셋이나 애플 값(APPLE_* · CREDENTIAL_ENCRYPTION_KEY)이 없거나 LLM 키가 하나도 없으면 운영 프로필 앱은 뜨지 않는다
# (KakaoConfiguration, AppleConfiguration, LlmClientConfiguration).
# compose.yaml 이 ${이름:-} 로 없어도 되게 읽는 값(DEV_LOKI_PASSWORD: 개발 로그를 읽는 비밀번호)도 여기 둔다.
# TRACING_ENABLED · TRACING_DB_ENABLED 는 운영 트레이싱을 끄는 스위치다. 없으면 켜진 채다(application-prod.yml).
startup=(KAKAO_CLIENT_ID KAKAO_CLIENT_SECRET KAKAO_ALLOWED_REDIRECT_URIS APPLE_TEAM_ID APPLE_KEY_ID APPLE_PRIVATE_KEY APPLE_WEB_CLIENT_ID APPLE_APP_ID APPLE_ALLOWED_REDIRECT_URIS CREDENTIAL_ENCRYPTION_KEY)
optional=(KAKAO_ADMIN_KEY ANTHROPIC_API_KEY GEMINI_API_KEY DEV_LOKI_PASSWORD TRACING_ENABLED TRACING_DB_ENABLED)

if [[ $EUID -ne 0 && -z ${CHECKOUT_ALLOW_NONROOT:-} ]]; then
  echo "root 로 실행하세요: sudo $0" >&2
  exit 1
fi

# deploy.sh 와 같은 잠금을 잡는다. 배포가 .env 의 APP_IMAGE_TAG 를 바꾸는 사이에 이 스크립트가 옛 값을 읽어 다시 쓰면
# 배포한 값이 옛 값으로 덮인다. 기다리지 않고 바로 실패해, 배포가 끝난 뒤 다시 실행하게 한다.
exec 9>"$dir/.deploy.lock"
if ! flock -n 9; then
  echo "배포가 진행 중이다. 끝난 뒤 다시 실행한다" >&2
  exit 1
fi

tmp=$(mktemp "$dir/.env.XXXXXX")
raw=$(mktemp "$dir/.env-raw.XXXXXX")
trap 'rm -f "$tmp" "$raw"' EXIT

# 이름<TAB>값 한 줄씩. CLI 가 페이지를 넘겨 모두 받는다.
# 서버의 AWS CLI 는 snap 이라, AppArmor 가 셸 리다이렉트(> 파일)로 넘긴 파일에 쓰는 것을 막는다(출력이 비고 종료 코드는 0).
# 그래서 파이프로 받아 cat 이 파일에 쓴다.
aws ssm get-parameters-by-path --region "$region" --path "$param_path/" --with-decryption \
  --query 'Parameters[].[Name,Value]' --output text | cat >"$raw"

seen=" "
count=0
while IFS=$'\t' read -r full value; do
  [[ -n $full ]] || continue
  name=${full##*/}
  if [[ ! $name =~ ^[A-Z][A-Z0-9_]*$ ]]; then
    echo "환경변수 이름이 아닌 파라미터를 건너뜀: $name" >&2
    continue
  fi
  # 작은따옴표로 감싸 Compose 가 값 안의 $ 를 바꾸지 않게 한다. 감쌀 수 없는 값은 받지 않는다.
  if [[ $value == *"'"* ]]; then
    echo "값에 작은따옴표가 있어 쓸 수 없음: $name" >&2
    exit 1
  fi
  printf "%s='%s'\n" "$name" "$value" >>"$tmp"
  seen+="$name "
  count=$((count + 1))
done <"$raw"

missing=()
for name in "${required[@]}"; do
  [[ $seen == *" $name "* ]] || missing+=("$name")
done
if ((${#missing[@]} > 0)); then
  echo "SSM 에 없는 필수 값: ${missing[*]}" >&2
  exit 1
fi

# .env 가 없는 새 서버의 자리 값이다. 이 값(옮길 수 있는 태그)으로 앱을 띄우지 않고 deploy.sh 로 digest 를 넣는다(docs/deployment.md 7절 "처음 띄우기").
tag=production
if [[ -f $env_file ]]; then
  # 손으로 고친 값도 받는다: 따옴표 없음, 작은따옴표, 큰따옴표.
  previous=$(sed -n "s/^APP_IMAGE_TAG=//p" "$env_file" | tail -1 | tr -d "'\"")
  [[ -n $previous ]] && tag=$previous
fi
if [[ ! $tag =~ ^[A-Za-z0-9][A-Za-z0-9._-]*(@sha256:[0-9a-f]{64})?$ ]]; then
  echo "APP_IMAGE_TAG 형식이 아님: $tag" >&2
  exit 1
fi
printf "APP_IMAGE_TAG='%s'\n" "$tag" >>"$tmp"

chmod 600 "$tmp"
[[ $EUID -eq 0 ]] && chown root:root "$tmp"
mv -f "$tmp" "$env_file"

absent=()
for name in "${startup[@]}" "${optional[@]}"; do
  [[ $seen == *" $name "* ]] || absent+=("$name")
done
echo "$env_file 를 만듦: 값 ${count}개 + APP_IMAGE_TAG=$tag"
((${#absent[@]} > 0)) && echo "아직 SSM 에 없는 값: ${absent[*]}"
blocking=()
for name in "${startup[@]}"; do
  [[ $seen == *" $name "* ]] || blocking+=("$name")
done
if [[ $seen != *" ANTHROPIC_API_KEY "* && $seen != *" GEMINI_API_KEY "* ]]; then
  blocking+=("ANTHROPIC_API_KEY 또는 GEMINI_API_KEY")
fi
if ((${#blocking[@]} > 0)); then
  echo "앱이 뜨지 않음. put-param.sh 로 넣을 값: ${blocking[*]}"
fi
exit 0
