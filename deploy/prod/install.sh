#!/usr/bin/env bash
# 레포의 deploy/prod/ 파일을 커밋 하나에서 받아 운영 서버에 둔다. root 로 실행한다(SSM Run Command 는 root 로 실행된다).
#   sudo bash install.sh <커밋 SHA 40자>
# 받는 곳은 공개 레포의 GitHub 압축 파일이다. 브랜치 이름 대신 커밋을 받아, 무엇을 올렸는지 남게 한다.
# 두는 것: /srv/checkout 의 compose.yaml, Caddyfile, 스크립트, observability/ / /etc/systemd/system 의 백업·로그 보관 유닛.
# .env, postgres-data/, metrics/, 로그 보관 커서는 건드리지 않는다. 컨테이너는 다시 띄우지 않는다(docs/deployment.md 7절 "운영 서버").
set -euo pipefail
umask 022

repo=${CHECKOUT_REPO:-depromeet/checkout-server}
dir=${CHECKOUT_DIR:-/srv/checkout}
unit_dir=${CHECKOUT_UNIT_DIR:-/etc/systemd/system}
ref=${1:-}

if [[ ! $ref =~ ^[0-9a-f]{40}$ ]]; then
  echo "사용: $0 <커밋 SHA 40자>" >&2
  exit 2
fi
if [[ $EUID -ne 0 && -z ${CHECKOUT_ALLOW_NONROOT:-} ]]; then
  echo "root 로 실행하세요" >&2
  exit 1
fi

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

if [[ -n ${CHECKOUT_TARBALL:-} ]]; then
  cp "$CHECKOUT_TARBALL" "$work/src.tar.gz"
else
  curl -fsSL "https://codeload.github.com/$repo/tar.gz/$ref" -o "$work/src.tar.gz"
fi
mkdir "$work/src"
tar -xzf "$work/src.tar.gz" -C "$work/src" --strip-components=1
src="$work/src/deploy/prod"
[[ -f $src/compose.yaml ]] || { echo "압축 파일에 deploy/prod/compose.yaml 이 없음" >&2; exit 1; }

# 새 compose.yaml 이 필수로 읽는 값(${이름:?})이 지금 .env 에 없으면 아무것도 바꾸지 않고 멈춘다.
# 그대로 올리면 백업을 포함한 모든 docker compose 명령이 실패한다. 순서: Terraform apply → write-env.sh → install.sh.
# .env 가 아직 없는 새 서버는 검사하지 않는다(install.sh 다음에 write-env.sh 를 처음 실행한다).
if [[ -f $dir/.env ]]; then
  missing=()
  while IFS= read -r name; do
    grep -q "^$name=" "$dir/.env" || missing+=("$name")
  done < <(grep -oE '\$\{[A-Z_][A-Z0-9_]*:\?' "$src/compose.yaml" | sed -E 's/^\$\{//; s/:\?$//' | sort -u)
  if ((${#missing[@]} > 0)); then
    echo "새 compose.yaml 에 필요한 값이 .env 에 없어 멈춤: ${missing[*]}" >&2
    echo "SSM 에 값을 넣고(Terraform apply 또는 put-param.sh) write-env.sh 를 먼저 실행하세요" >&2
    exit 1
  fi
fi

mkdir -p "$dir"
install -m 644 "$src/compose.yaml" "$src/Caddyfile" "$dir/"
install -m 700 "$src/write-env.sh" "$src/backup.sh" "$src/log-archive.sh" "$src/deploy.sh" "$dir/"
# 관측 설정 파일(설정·경보 규칙·대시보드)을 그 자리에서 덮어쓴다. 쌓인 로그·지표는 Docker 볼륨에 있어 건드리지 않는다.
# 폴더를 지우고 새로 만들면 떠 있는 컨테이너가 지워진 빈 폴더를 계속 보므로(Grafana 는 대시보드가 사라진다) 폴더는 그대로 둔다.
# 레포에서 지운 파일만 서버에서도 지운다.
obs="$dir/observability"
mkdir -p "$obs"
while IFS= read -r -d '' f; do
  [[ -e $src/observability/$f ]] || rm -f "$obs/$f"
done < <(cd "$obs" && find . -type f -print0)
cp -R "$src/observability/." "$obs/"
chmod -R u=rwX,go=rX "$obs"
install -d -m 755 "$dir/metrics"
install -m 644 "$src"/systemd/checkout-*.service "$src"/systemd/checkout-*.timer "$unit_dir/"
echo "$ref" >"$dir/DEPLOYED_REF"

if [[ -z ${CHECKOUT_SKIP_SYSTEMCTL:-} ]]; then
  systemctl daemon-reload
  systemctl enable --now checkout-backup.timer checkout-log-archive.timer
fi
echo "deploy/prod 를 $ref 로 맞춤: $dir"
