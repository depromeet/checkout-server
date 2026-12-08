#!/usr/bin/env bash
# 레포의 deploy/prod/ 파일을 커밋 하나에서 받아 운영 서버에 둔다. root 로 실행한다(SSM Run Command 는 root 로 실행된다).
#   sudo bash install.sh <커밋 SHA 40자>
# 받는 곳은 공개 레포의 GitHub 압축 파일이다. 브랜치 이름 대신 커밋을 받아, 무엇을 올렸는지 남게 한다.
# 두는 것: /srv/checkout 의 compose.yaml, Caddyfile, write-env.sh, backup.sh / /etc/systemd/system 의 백업 유닛.
# .env, postgres-data/ 는 건드리지 않는다. 컨테이너는 다시 띄우지 않는다(docs/deployment.md 7절 "운영 서버").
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

mkdir -p "$dir"
install -m 644 "$src/compose.yaml" "$src/Caddyfile" "$dir/"
install -m 700 "$src/write-env.sh" "$src/backup.sh" "$dir/"
install -m 644 "$src/systemd/checkout-backup.service" "$src/systemd/checkout-backup.timer" "$unit_dir/"
echo "$ref" >"$dir/DEPLOYED_REF"

if [[ -z ${CHECKOUT_SKIP_SYSTEMCTL:-} ]]; then
  systemctl daemon-reload
  systemctl enable --now checkout-backup.timer
fi
echo "deploy/prod 를 $ref 로 맞춤: $dir"
