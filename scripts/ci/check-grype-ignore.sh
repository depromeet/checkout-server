#!/usr/bin/env bash
# Grype 예외 목록(.grype.yaml)의 항목마다 취약점 ID, 빼는 이유, 다시 볼 날(reason 안의 "다시 볼 날: YYYY-MM-DD")이 있는지 검사한다.
# 기준 날짜를 주면 다시 볼 날이 그 날짜보다 앞선 항목도 실패로 본다. 예외가 이유 없이 쌓이거나 잊히지 않게 한다(docs/ci.md 8장).
# 사용법: check-grype-ignore.sh <예외 파일> [기준 날짜 YYYY-MM-DD]
# yq 없이 돌도록 정해진 모양만 읽는다: ignore: 아래 "- " 로 시작하는 항목, 그 안의 vulnerability: 와 reason: 줄.
set -euo pipefail

file="${1:-}"
today="${2:-}"
if [[ -z "$file" || $# -gt 2 ]]; then
  echo "사용법: $0 <예외 파일> [기준 날짜 YYYY-MM-DD]" >&2
  exit 2
fi
[[ -f "$file" ]] || { echo "예외 파일이 없다: $file" >&2; exit 1; }
DATE_PATTERN='^[0-9]{4}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])$'
if [[ -n "$today" && ! "$today" =~ $DATE_PATTERN ]]; then
  echo "기준 날짜 형식이 틀렸다: $today (YYYY-MM-DD)" >&2
  exit 2
fi

failures=0
report() { echo "$file 항목 $1: $2" >&2; failures=$((failures + 1)); }

check_entry() {
  local n="$1" vuln="$2" reason="$3" date
  [[ -n "$vuln" ]] || report "$n" "vulnerability 가 없다. 취약점 하나씩만 뺀다(패키지 전체를 빼지 않는다)"
  if [[ -z "$reason" ]]; then
    report "$n${vuln:+ ($vuln)}" "reason 이 없다. 왜 빼는지와 \"다시 볼 날: YYYY-MM-DD\" 를 적는다"
    return
  fi
  if [[ ! "$reason" =~ 다시\ 볼\ 날:\ ([0-9-]+) ]]; then
    report "$n${vuln:+ ($vuln)}" "reason 에 \"다시 볼 날: YYYY-MM-DD\" 가 없다"
    return
  fi
  date="${BASH_REMATCH[1]}"
  # 날짜 부분을 빼고 따옴표 · 문장 부호 · 공백만 남으면 빼는 이유가 없는 것이다.
  local why="${reason/다시 볼 날: $date/}"
  why="${why//[\"\'[:space:][:punct:]]/}"
  [[ -n "$why" ]] || report "$n${vuln:+ ($vuln)}" "reason 에 왜 빼는지가 없다. 다시 볼 날 앞에 이유를 적는다"
  if [[ ! "$date" =~ $DATE_PATTERN ]]; then
    report "$n${vuln:+ ($vuln)}" "다시 볼 날이 날짜가 아니다: $date"
  elif [[ -n "$today" && "$date" < "$today" ]]; then
    report "$n${vuln:+ ($vuln)}" "다시 볼 날($date)이 지났다. 고쳐졌으면 지우고, 아니면 다시 확인해 날짜를 미룬다"
  fi
}

n=0 vuln="" reason="" in_entry=false
while IFS= read -r line || [[ -n "$line" ]]; do
  [[ "$line" =~ ^[[:space:]]*(#|$) ]] && continue
  if [[ "$line" =~ ^[[:space:]]*-[[:space:]] && ! "$line" =~ ^[[:space:]]{6,} ]]; then
    $in_entry && check_entry "$n" "$vuln" "$reason"
    n=$((n + 1)) vuln="" reason="" in_entry=true
  fi
  if [[ "$line" =~ vulnerability:[[:space:]]*\"?([^\"[:space:]]+) ]]; then vuln="${BASH_REMATCH[1]}"; fi
  if [[ "$line" =~ reason:[[:space:]]*(.*)$ ]]; then reason="${BASH_REMATCH[1]}"; fi
done <"$file"
$in_entry && check_entry "$n" "$vuln" "$reason"

if ((failures > 0)); then
  echo "Grype 예외 목록 검사 실패 ${failures}건 (docs/ci.md 8장)" >&2
  exit 1
fi
echo "Grype 예외 목록 통과: 항목 ${n}개"
