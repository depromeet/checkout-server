#!/usr/bin/env bash
# check-convention.sh 의 release-head 검사(main → production 릴리스 PR)와 bot-author 검사(Dependabot PR 예외)를 확인한다.
# 실행: scripts/test-check-convention.sh
set -euo pipefail

script="$(cd "$(dirname "$0")" && pwd)/check-convention.sh"
failures=0

fail() { echo "FAIL: $1" >&2; failures=$((failures + 1)); }
pass() { "$script" "$@" >/dev/null 2>&1 || fail "통과해야 함: $*"; }
reject() { ! "$script" "$@" >/dev/null 2>&1 || fail "실패해야 함: $*"; }

# 릴리스 PR 은 이 레포의 main 에서만 연다.
pass release-head depromeet/checkout-server main
reject release-head depromeet/checkout-server feat/12-item-save
reject release-head depromeet/checkout-server develop
# 포크의 main 은 이름이 같아도 받지 않는다.
reject release-head someone/checkout-server main
# 대소문자가 다른 레포 이름은 GitHub 에서 같은 레포다.
pass release-head Depromeet/Checkout-Server main
reject release-head depromeet/checkout-server
reject release-head depromeet/checkout-server main extra

# Dependabot 이 연 PR · 만든 커밋만 규칙 검사에서 뺀다. 다른 봇과 사람은 빼지 않는다.
pass bot-author "dependabot[bot]"
reject bot-author dependabot
reject bot-author "github-actions[bot]"
reject bot-author "renovate[bot]"
reject bot-author SH-Seol
reject bot-author ""
reject bot-author "dependabot[bot]" extra

# 기존 검사는 그대로다.
pass message "feat(core, api): 저장물 등록 API 추가 (#12)"
reject message "저장물 등록"
pass branch feat/12-item-save
reject branch main

if ((failures > 0)); then
  echo "$failures 개 실패" >&2
  exit 1
fi
echo "모두 통과"
