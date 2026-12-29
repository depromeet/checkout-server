#!/usr/bin/env bash
# 운영 서버의 앱(app · worker 컨테이너)을 이미지 하나로 바꾼다. 배포와 되돌리기가 같은 명령이다. root 로 실행한다.
#   sudo /srv/checkout/deploy.sh <production 이력 태그>@<digest>
#   예: production-20261212-010203-abc1234@sha256:<64자리>
# 이미지는 digest 로 받는다. 태그는 어느 브랜치의 워크플로든 다시 붙일 수 있어서, 배포를 정한 뒤 태그가 다른 이미지로 바뀌어도
# 서버가 그 이미지를 받지 않게 한다. 태그는 사람이 읽고 이력을 찾는 데만 쓴다.
# CI 의 deploy-prod 잡이 SSM 명령 문서 checkout-prod-deploy 로 실행한다. 되돌릴 때도 같은 문서에 옛 값을 넣는다
# (docs/deployment.md 7절 "운영 배포").
# 순서: 배포 직전 DB 덤프(backup.sh) → 그 이미지 받기 → .env 의 APP_IMAGE_TAG 를 그 값으로 → app · worker 만 다시 띄우기 → 서버 안 상태 확인(둘 다).
# app 과 worker 는 같은 이미지라 늘 함께 바꾼다. 둘이 다른 버전으로 돌면 한쪽이 모르는 작업·스키마를 만날 수 있다.
# 스키마가 없는 새 DB 는 덤프하지 않는다. 덤프나 이미지 받기가 실패하면 .env 와 컨테이너를 바꾸지 않고 멈춘다. 상태 확인이 실패해도 자동으로 되돌리지 않는다.
# .env 를 바꾼 뒤 앱 띄우기가 실패하면 .env 만, 앱을 바꾼 뒤 상태 확인 중에 실패하거나 SSM 실행 제한(10분)에 걸리면
# .env 와 앱이 모두 확인되지 않은 새 값으로 남는다. 그때는 되돌리기 명령을 실행한다.
# .env 내용은 출력하지 않는다.
set -euo pipefail
umask 077
# SSM Run Command 로 실행하면 HOME 이 없다. backup.sh 의 AWS CLI(snap)가 설정 폴더를 찾게 둔다(systemd 서비스와 같은 이유).
export HOME=${HOME:-/root}

dir=${CHECKOUT_DIR:-/srv/checkout}
tag=${1:-}
# 새 컨테이너가 뜨고 UP 이 될 때까지 기다리는 시간(초). 테스트에서만 바꾼다.
health_timeout=${CHECKOUT_HEALTH_TIMEOUT:-180}

# 형식이 다른 값은 받지 않는다. SSM 명령 문서의 allowedPattern 과 같다(terraform/prod/server/ssm.tf).
pattern='^production-[0-9]{8}-[0-9]{6}-[0-9a-f]{7}@sha256:[0-9a-f]{64}$'
if [[ ! $tag =~ $pattern ]]; then
  echo "사용: $0 <production 이력 태그>@<digest> (production-<UTC yyyymmdd-HHMMSS>-<커밋 7자리>@sha256:<64자리>)" >&2
  exit 2
fi
if [[ $EUID -ne 0 && -z ${CHECKOUT_ALLOW_NONROOT:-} ]]; then
  echo "root 로 실행하세요: sudo $0 $tag" >&2
  exit 1
fi

cd "$dir"
# 배포는 한 번에 하나만. CI 배포가 서버에서 도는 중에 손으로 되돌리기를 보내면 두 실행이 .env 교체와 앱 띄우기를 섞어
# .env 와 떠 있는 앱이 달라진다. 기다리지 않고 바로 실패해, 앞 배포가 끝난 뒤 다시 보내게 한다. 잠금은 프로세스가 끝나면 풀린다.
exec 9>"$dir/.deploy.lock"
if ! flock -n 9; then
  echo "다른 배포가 진행 중이다. 끝난 뒤 다시 실행한다(SSM 명령 결과로 확인)" >&2
  exit 1
fi
env_file="$dir/.env"
[[ -f $env_file ]] || { echo ".env 가 없습니다. write-env.sh 를 먼저 실행하세요" >&2; exit 1; }
previous=$(sed -n "s/^APP_IMAGE_TAG=//p" "$env_file" | tail -1 | tr -d "'\"")
# 되돌리기는 이전 값이 이 스크립트가 받는 형식일 때만 알린다. 자동 배포 전 형식(main·production)은 받지 않는다.
if [[ $previous =~ $pattern ]]; then
  rollback="되돌리기: deploy.sh $previous"
else
  rollback="되돌릴 이전 배포가 없다(이전 값이 배포 형식이 아님: 새 서버이거나 자동 배포 전). docs/deployment.md 7절 \"운영 배포\"의 되돌리기를 본다"
fi
echo "배포 시작: $previous → $tag"

# 앱을 바꾸기 전에 덤프해 S3 에 올린다. DB 가 깨졌을 때 복구용이다. 되돌리기는 DB 를 복원하지 않는다(docs/deployment.md 7절 "운영 배포").
# 새 서버는 앱이 한 번도 뜨지 않아 스키마가 없다. 덤프할 것이 없고 backup.sh 의 크기 하한에 걸리므로, 그때만 건너뛴다.
# 스키마가 있는지는 Flyway 이력 표로 본다. 확인이 실패하면(postgres 가 안 뜸 등) 멈춘다.
for _ in $(seq 1 60); do
  docker compose exec -T postgres pg_isready -q </dev/null && break
  sleep 5
done
schema_missing=$(docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -tA -v ON_ERROR_STOP=1' \
  <<<"select to_regclass('public.flyway_schema_history') is null;")
case $schema_missing in
  t) echo "덤프 건너뜀: 스키마가 없는 새 DB(Flyway 이력 표 없음)" ;;
  f) "$dir/backup.sh" ;;
  *) echo "배포 중단: DB 스키마 확인 결과를 알 수 없음 ($schema_missing)" >&2; exit 1 ;;
esac

# 셸의 APP_IMAGE_TAG 가 .env 보다 먼저 쓰인다. .env 를 바꾸기 전에 받아 두어, 받지 못하면 아무것도 바뀌지 않는다.
# worker 는 app 과 같은 이미지라 한 번만 받는다.
APP_IMAGE_TAG="$tag" docker compose pull app </dev/null

# APP_IMAGE_TAG 줄만 바꾸고 다른 값은 그대로 둔다. 다 쓴 뒤 한 번에 바꿔 넣는다(root 600).
tmp=$(mktemp "$dir/.env.XXXXXX")
trap 'rm -f "$tmp"' EXIT
grep -v '^APP_IMAGE_TAG=' "$env_file" >"$tmp" || true
printf "APP_IMAGE_TAG='%s'\n" "$tag" >>"$tmp"
chmod 600 "$tmp"
[[ $EUID -eq 0 ]] && chown root:root "$tmp"
mv -f "$tmp" "$env_file"

docker compose up -d --no-deps app worker </dev/null

# app · worker 는 바깥 포트가 없어 같은 네트워크의 caddy 컨테이너(busybox wget)에서 app:8080, worker:8080 을 본다.
# 요청이 오래 걸려도 정한 시간이 지나면 멈추도록 횟수가 아니라 경과 시간으로 끝낸다. 먼저 UP 이 된 쪽이 다시 죽는 경우를 놓치지 않게
# 매번 둘 다 보고, 한 번에 둘 다 UP 일 때만 성공이다.
up() { docker compose exec -T caddy wget -qO- -T 5 "http://$1:8080/actuator/health" </dev/null 2>/dev/null | grep -q '"status":"UP"'; }
deadline=$((SECONDS + health_timeout))
while true; do
  left=""
  for service in app worker; do
    up "$service" || left="$left $service"
  done
  pending=${left# }
  if [[ -z $pending ]]; then
    echo "배포 완료: $tag (app · worker 상태 UP). $rollback"
    exit 0
  fi
  ((SECONDS < deadline)) || break
  sleep 5
done
echo "배포 실패: ${health_timeout}초 안에 상태가 UP 이 되지 않음 ($pending, $tag). 자동으로 되돌리지 않는다" >&2
echo "$rollback (DB 는 복원하지 않는다)" >&2
exit 1
