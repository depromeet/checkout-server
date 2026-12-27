#!/usr/bin/env bash
# grype-summary.sh 가 Grype SARIF 결과를 심각도별 개수와 Critical · High 표로 요약하는지 확인한다.
# 실행: scripts/ci/test-grype-summary.sh
set -euo pipefail

script="$(cd "$(dirname "$0")" && pwd)/grype-summary.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
failures=0

fail() { echo "FAIL: $1" >&2; failures=$((failures + 1)); }
expect_line() { grep -qF -- "$2" <<<"$1" || fail "$3: '$2' 줄이 없음"; }
expect_no_line() { ! grep -qF -- "$2" <<<"$1" || fail "$3: '$2' 줄이 있으면 안 됨"; }

rule() { # id severity package version fix
  printf '{"id":"%s-%s","help":{"text":"Vulnerability %s\\nSeverity: %s\\nPackage: %s\\nVersion: %s\\nFix Version: %s\\nType: deb"}}' "$1" "$3" "$1" "$2" "$3" "$4" "$5"
}
cat >"$work/mixed.sarif" <<JSON
{"runs":[{"tool":{"driver":{"rules":[
  $(rule CVE-1 critical tomcat-embed-core 11.0.27 "9.0.124,11.0.29"),
  $(rule CVE-2 high tomcat-embed-websocket 11.0.27 11.0.29),
  $(rule CVE-3 medium libssl3t64 3.5.5-1 3.5.5-2),
  $(rule CVE-4 medium openssl 3.5.5-1 3.5.5-2),
  $(rule GO-5 unknown stdlib go1.27.3 1.27.4)
]}},"results":[
  {"ruleId":"CVE-1-tomcat-embed-core"},{"ruleId":"CVE-2-tomcat-embed-websocket"},
  {"ruleId":"CVE-3-libssl3t64"},{"ruleId":"CVE-4-openssl"},{"ruleId":"GO-5-stdlib"}
]}]}
JSON
out=$("$script" "$work/mixed.sarif")
expect_line "$out" "| Critical | 1 |" "개수"
expect_line "$out" "| High | 1 |" "개수"
expect_line "$out" "| Medium | 2 |" "개수"
expect_line "$out" "| Unknown | 1 |" "개수"
expect_line "$out" "| Critical | CVE-1 | tomcat-embed-core | 11.0.27 | 9.0.124,11.0.29 |" "Critical 표"
expect_line "$out" "| High | CVE-2 | tomcat-embed-websocket | 11.0.27 | 11.0.29 |" "High 표"
expect_no_line "$out" "| Medium | CVE-3" "Medium 은 표에 넣지 않음"

cat >"$work/none.sarif" <<'JSON'
{"runs":[{"tool":{"driver":{"rules":[]}},"results":[]}]}
JSON
out=$("$script" "$work/none.sarif")
expect_line "$out" "고친 버전이 있는 취약점 없음" "결과 없음"

# Grype 는 찾은 취약점이 없으면 rules 를 아예 넣지 않는다.
cat >"$work/no-rules.sarif" <<'JSON'
{"runs":[{"tool":{"driver":{"name":"grype"}},"results":[]}]}
JSON
out=$("$script" "$work/no-rules.sarif") || fail "rules 가 없어도 성공해야 함"
expect_line "$out" "고친 버전이 있는 취약점 없음" "rules 없음"

! "$script" "$work/missing.sarif" >/dev/null 2>&1 || fail "파일이 없으면 실패해야 함"

if ((failures > 0)); then
  echo "$failures 개 실패" >&2
  exit 1
fi
echo "모두 통과"
