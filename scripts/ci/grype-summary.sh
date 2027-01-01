#!/usr/bin/env bash
# Grype SARIF 결과를 실행 요약(Summary)용 마크다운으로 바꾼다: 심각도별 개수와 Critical · High 목록.
# 취약점 ID · 심각도 · 패키지 · 고친 버전은 규칙의 help.text("Vulnerability CVE-...", "Severity: ...", "Package: ..." 줄)에서 읽는다.
# 사용법: grype-summary.sh <SARIF 파일>
set -euo pipefail

sarif="${1:-}"
[[ -f "$sarif" ]] || { echo "SARIF 파일이 없다: $sarif" >&2; exit 1; }

# 결과(results)가 가리키는 규칙만 센다. 취약점이 없으면 Grype 가 rules 를 넣지 않아 빈 목록으로 읽는다. 한 줄에 심각도 · ID · 패키지 · 버전 · 고친 버전을 탭으로 나눈다.
rows=$(jq -r '
  .runs[0] as $run
  | (($run.tool.driver.rules // []) | map({key: .id, value: .help.text}) | from_entries) as $help
  | [$run.results[].ruleId] | unique[]
  | ($help[.] // "") as $t
  | def field($name): ($t | capture("(?m)^" + $name + ": (?<v>.*)$").v // "-");
    [ (field("Severity") | ascii_downcase), ($t | capture("(?m)^Vulnerability (?<v>\\S+)").v // "-"), field("Package"), field("Version"), field("Fix Version") ]
  | @tsv' "$sarif")

title() { local s="$1"; printf '%s' "$(tr '[:lower:]' '[:upper:]' <<<"${s:0:1}")${s:1}"; }

echo "### 이미지 취약점 (고친 버전이 있는 것만)"
echo
if [[ -z "$rows" ]]; then
  echo "고친 버전이 있는 취약점 없음"
  exit 0
fi
echo "| 심각도 | 개수 |"
echo "| --- | --- |"
for s in critical high medium low negligible unknown; do
  count=$(awk -F'\t' -v s="$s" '$1 == s' <<<"$rows" | grep -c . || true)
  ((count > 0)) && echo "| $(title "$s") | $count |"
done
echo
top=$(awk -F'\t' '$1 == "critical" || $1 == "high"' <<<"$rows" | sort -t$'\t' -k1,1 -k3,3 -k2,2)
if [[ -n "$top" ]]; then
  echo "| 심각도 | 취약점 | 패키지 | 설치된 버전 | 고친 버전 |"
  echo "| --- | --- | --- | --- | --- |"
  while IFS=$'\t' read -r sev id pkg ver fix; do
    echo "| $(title "$sev") | $id | $pkg | $ver | $fix |"
  done <<<"$top"
fi
