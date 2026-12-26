#!/usr/bin/env bash
# check-grype-ignore.sh 가 Grype 예외 목록(.grype.yaml)의 형식과 다시 볼 날을 검사하는지 확인한다.
# 실행: scripts/ci/test-check-grype-ignore.sh
set -euo pipefail

script="$(cd "$(dirname "$0")" && pwd)/check-grype-ignore.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
failures=0

fail() { echo "FAIL: $1" >&2; failures=$((failures + 1)); }
pass() { local name="$1"; shift; "$script" "$@" >/dev/null 2>&1 || fail "통과해야 함: $name"; }
reject() { local name="$1"; shift; ! "$script" "$@" >/dev/null 2>&1 || fail "실패해야 함: $name"; }

cat >"$work/empty.yaml" <<'YAML'
ignore: []
YAML
pass "예외 없음" "$work/empty.yaml"
pass "예외 없음 · 날짜 검사" "$work/empty.yaml" 2027-01-01

cat >"$work/ok.yaml" <<'YAML'
ignore:
  # 주석은 건너뛴다.
  - vulnerability: CVE-2026-0001
    package:
      name: libfoo
    reason: "컨테이너에서 쓰지 않는 기능. 다시 볼 날: 2027-01-15"
  - vulnerability: GHSA-abcd-efgh-ijkl
    reason: "잘못 잡힘(grype#1234). 다시 볼 날: 2027-02-01"
YAML
pass "형식 맞음" "$work/ok.yaml"
pass "다시 볼 날 전" "$work/ok.yaml" 2027-01-15
reject "다시 볼 날 지남" "$work/ok.yaml" 2027-01-16

cat >"$work/no-reason.yaml" <<'YAML'
ignore:
  - vulnerability: CVE-2026-0001
YAML
reject "이유 없음" "$work/no-reason.yaml"

cat >"$work/no-date.yaml" <<'YAML'
ignore:
  - vulnerability: CVE-2026-0001
    reason: "나중에 본다"
YAML
reject "다시 볼 날 없음" "$work/no-date.yaml"

cat >"$work/date-only.yaml" <<'YAML'
ignore:
  - vulnerability: CVE-2026-0001
    reason: "다시 볼 날: 2027-01-15"
YAML
reject "빼는 이유 없이 날짜만" "$work/date-only.yaml"

cat >"$work/bad-date.yaml" <<'YAML'
ignore:
  - vulnerability: CVE-2026-0001
    reason: "이유. 다시 볼 날: 2027-13-40"
YAML
reject "없는 날짜" "$work/bad-date.yaml"

cat >"$work/no-vuln.yaml" <<'YAML'
ignore:
  - package:
      name: libfoo
    reason: "패키지 전체. 다시 볼 날: 2027-01-15"
YAML
reject "취약점 ID 없이 패키지 전체 예외" "$work/no-vuln.yaml"

# 두 번째 항목만 틀려도 실패한다.
cat >"$work/second-bad.yaml" <<'YAML'
ignore:
  - vulnerability: CVE-2026-0001
    reason: "이유. 다시 볼 날: 2027-01-15"
  - vulnerability: CVE-2026-0002
YAML
reject "두 번째 항목 이유 없음" "$work/second-bad.yaml"

reject "파일 없음" "$work/missing.yaml"
reject "기준 날짜 형식 틀림" "$work/ok.yaml" 20270101

if ((failures > 0)); then
  echo "$failures 개 실패" >&2
  exit 1
fi
echo "모두 통과"
