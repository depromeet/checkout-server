#!/usr/bin/env bash
# Claude 리뷰 결과(JSON)를 PR 댓글·실행 요약용 마크다운으로 바꾼다. .github/workflows/claude-review.yml 이 실행한다.
# 결과는 scripts/ci/claude-review.py 가 쓰고, review 칸의 형식은 .github/claude/review.schema.json 이다. 규칙과 이유는 docs/ci.md 6장.
#
# 댓글 구조: 리뷰한 커밋 → 요약(이 PR, 가장 큰 위험) → 지적 목록 표 → 등급별 절(지적마다 접어 둔 본문) → 부가 정보(작은 글씨)
#
# 사용: scripts/ci/claude-review-report.sh <결과 JSON 파일>
# 환경변수
#   REPO     owner/name. 지적한 줄을 리뷰한 커밋의 파일로 링크한다. 없으면 위치만 적는다
#   COMPACT  true 면 본문 없이 표와 제목만 적는다. 댓글 길이 한도를 넘을 때 워크플로가 쓴다
#   RUN_URL  COMPACT 일 때 전체 내용이 있는 실행 주소
#   NEWER_HEAD  리뷰를 마친 뒤에도 PR 에 더 들어온 커밋. 있으면 그 커밋이 빠졌다고 적는다
set -euo pipefail

result="$1"
REPO=${REPO:-}
COMPACT=${COMPACT:-false}
RUN_URL=${RUN_URL:-}
NEWER_HEAD=${NEWER_HEAD:-}

# 첫 줄은 PR 댓글을 찾아 고쳐 쓰는 표시다.
echo "<!-- claude-review -->"
rereview=false
if jq -e '.rereview == true' "$result" > /dev/null 2>&1; then
  rereview=true
  echo "## Claude 다시 리뷰"
else
  echo "## Claude 리뷰"
fi
echo

if ! jq -e '.status | type == "string"' "$result" > /dev/null 2>&1; then
  echo "리뷰하지 못했습니다: 결과가 없습니다. 실행 로그를 확인해 주세요."
  exit 0
fi

# 리뷰한 커밋은 제목 바로 아래에 둔다. 이 댓글이 어느 커밋까지 봤는지 먼저 보이게 하기 위해서다.
# 리뷰하지 못했으면(성공이라고 왔어도 형식이 깨졌으면) 받은 커밋만 적는다. 아래 본문과 같은 판정(valid)을 쓴다.
valid='.status == "ok" and (.review.summary | type == "object") and (.review.findings | type == "array")'
jq -r "def valid: $valid; "'"커밋 `\(.head_sha[0:7] // "?")`" + (if valid then "까지 리뷰했습니다" else "을 받았습니다" end) + " (`\(.base_ref // "?")` 대상)."' "$result"
echo
if [[ -n "$NEWER_HEAD" ]]; then
  echo "리뷰하는 동안 커밋 \`${NEWER_HEAD:0:7}\`이 더 들어와 이 리뷰에서 빠졌습니다. 포함하려면 이 PR에 \`/claude-review\` 댓글을 쓰세요."
  echo
fi
if [[ "$rereview" == "true" ]]; then
  echo "이전 리뷰에서 지적한 내용은 제외하고 새로운 문제만 찾았습니다."
  echo
fi

# 부가 정보(모델, 토큰)는 맨 아래 작은 글씨로 둔다.
footer() {
  echo
  if jq -e '(.omitted // []) | length > 0' "$result" > /dev/null; then
    jq -r '"<sub>전체 내용을 보내지 않고 diff 만 본 파일: \(.omitted | map("`\(.)`") | join(", "))</sub>\n"' "$result"
  fi
  jq -r '
    [(if .model then "\(.model) · effort \(.effort)" else empty end),
     (if .usage then "토큰 입력 \(.usage.input_tokens) / 출력 \(.usage.output_tokens)" else empty end)]
    | select(length > 0) | "<sub>\(join(" · "))</sub>"
  ' "$result"
  echo
  echo "<sub>머지를 막지 않습니다. 다시 리뷰받으려면 이 PR에 \`/claude-review\` 댓글을 쓰세요. 이전에 지적한 것을 빼고 새로 생긴 문제만 찾아 새 댓글로 남깁니다.</sub>"
}

if ! jq -e "$valid" "$result" > /dev/null; then
  # Claude 가 쓴 글은 리뷰 대상 PR 의 영향을 받을 수 있다. @ 뒤에 폭 없는 공백을 넣어 사람을 호출(멘션)하지 못하게 한다.
  jq -r 'def safe: gsub("@"; "@​"); "리뷰하지 못했습니다: \(.message // "결과 형식이 맞지 않습니다" | safe)"' "$result"
  footer
  exit 0
fi

jq -r --arg repo "$REPO" --arg compact "$COMPACT" --arg run "$RUN_URL" '
  . as $r
  # @ 뒤에 폭 없는 공백을 넣어 사람을 호출하지 못하게 한다.
  | def safe: gsub("@"; "@​");
    def oneline: gsub("\r?\n"; " ");
    # 표 칸 안에서는 줄바꿈과 | 가 표를 깬다.
    def cell: safe | oneline | gsub("\\|"; "\\|");
    def basename: split("/") | last;
    # 위치. 글자는 파일 이름만, 링크는 리뷰한 커밋의 전체 경로다. 지운 파일은 그 커밋에 없어 이름만 적는다.
    def loc:
      (if .line > 0 then ":\(.line)" else "" end) as $l
      | if .file == "" then ""
        elif (.file as $file | $r.deleted // [] | any(. == $file)) then "`\(.file)\($l)` (이 PR에서 지운 파일)"
        elif $repo == "" then "`\(.file | basename)\($l)`"
        else "[`\(.file | basename)\($l)`](https://github.com/\($repo)/blob/\($r.head_sha)/\(.file)\(if .line > 0 then "#L\(.line)" else "" end))"
        end;
    # 코드 블록 울타리는 인용 안의 가장 긴 백틱 줄보다 길게 한다. 짧으면 인용이 블록을 닫고 밖으로 나온다.
    def code:
      ("`" * ([(. | [match("`+"; "g").length] | max // 0) + 1, 3] | max)) as $fence
      | "\($fence)\n\(safe)\n\($fence)";
    def bullets: map("- \(safe | oneline)") | join("\n");

  [["must", "🔴", "반드시 수정", "머지 전에 고쳐야 합니다."],
   ["recommend", "🟡", "권장", "지금 깨지지는 않지만 고치면 좋습니다."],
   ["question", "⚪", "확인 필요", "문제인지 판단하려면 확인이 필요합니다."]] as $sections
  # 번호는 반드시 수정 → 권장 → 확인 필요 순서로 전체에서 이어서 매긴다.
  | [$sections[] as $sec | $r.review.findings[] | select(.severity == $sec[0]) | . + {icon: $sec[1]}]
  | to_entries | map(.value + {n: (.key + 1)}) as $items
  # 지적이 1~2개면 본문을 펼쳐 두고, 그보다 많으면 접어 둔다.
  | (if ($items | length) <= 2 then " open" else "" end) as $open

  | "**이 PR**: \($r.review.summary.change | safe | oneline)\n",
    (if ($r.review.summary.risks | length) == 0 then "**가장 큰 위험**: 없음\n"
     else "**가장 큰 위험**\n\($r.review.summary.risks | bullets)\n" end),

    (if ($items | length) == 0 then
       (if $r.rereview == true then "**새로 찾은 문제가 없습니다.**" else "**의미 있는 문제를 찾지 못했습니다.**" end)
     else
       "| | 문제 | 언제 | 어디 |\n| --- | --- | --- | --- |\n"
       + ($items | map("| \(.icon) \(.n) | \(.title | cell) | \(.when | cell) | \(loc) |") | join("\n")),
       (if $compact == "true" then "\n댓글 길이 한도를 넘어 지적마다 제목과 위치만 적었습니다. 본문은 [실행 요약](\($run))에 있습니다." else empty end),

       ($sections[] as $sec
        | [$items[] | select(.severity == $sec[0])] as $group
        | select($group | length > 0)
        | "\n### \($sec[1]) \($sec[2]) (\($group | length))\n\($sec[3])\n",
          ($group[]
           | if $compact == "true" then "#### \(.n). \(.title | safe | oneline)\n\(loc)\n"
             else
               . as $f
               | "<details\($open)><summary><b>\(.icon) \(.n). \(.title | safe | oneline)</b></summary>\n",
                 "**언제**: \(.when | safe | oneline)\n",
                 "**무슨 일**: \(.impact | safe | oneline)\n",
                 "**어디서**: \(loc)\n" + (if (.quote | length) > 0 then "\n\(.quote | code)\n" else "" end),
                 "**이 코드는**: \(.context | safe | oneline)\n",
                 "**왜 문제인가**\n\(.problems | bullets)\n",
                 (if (.rule | length) > 0 then "**어긴 규칙**\n> \(.rule | safe | oneline)\n" else empty end),
                 (if (.steps | length) >= 3 then
                    # 여러 단계를 거치는 문제는 흐름 표로, 단계마다 코드 위치를 붙인다. 원인이 되는 줄은 ⚠️ 로 표시한다.
                    "**깨지는 흐름**\n\n| # | 일어나는 일 | 코드 |\n| --- | --- | --- |\n"
                    + (.steps | to_entries | map(
                        .value as $s
                        | (if $s.file == $f.file and $s.line == $f.line and $s.line > 0 then "⚠️ " else "" end) as $mark
                        | "| \(.key + 1) | \($mark)\($s.what | cell) | \($s | loc) |") | join("\n")) + "\n"
                  elif (.steps | length) > 0 then
                    "**깨지는 과정**\n"
                    + (.steps | to_entries | map(
                        .value as $s | ($s | loc) as $at
                        | "\(.key + 1). \($s.what | safe | oneline)\(if $at == "" then "" else " (\($at))" end)") | join("\n")) + "\n"
                  else empty end),
                 "**고치기**\n\(.fix | bullets)\n",
                 "</details>\n"
             end))
     end)
' "$result"

footer
