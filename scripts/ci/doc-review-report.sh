#!/usr/bin/env bash
# Codex 문서 정합성 검사 결과(JSON)를 PR 댓글·실행 요약용 마크다운으로 바꾼다. .github/workflows/doc-review.yml 이 실행한다.
# 결과 형식은 .github/codex/doc-review.schema.json 이다. 규칙과 이유는 docs/ci.md 5장에 있다.
#
# 사용: scripts/ci/doc-review-report.sh <결과 JSON 파일>
# 환경변수
#   BLOCKING  true 면 어긋남(error)이 있을 때 실패한다. 기본 false (결과만 남긴다)
#   SPEC_SHA  Codex 에게 준 spec 레포 커밋 해시(40자)
#   REREVIEW  true 면 다시 검사(/doc-review)다. 이전 검사의 지적을 뺀 새 지적만 있으므로 제목과 개수 줄에 그렇게 적는다. 기본 false
set -euo pipefail

result="$1"
BLOCKING=${BLOCKING:-false}
SPEC_SHA=${SPEC_SHA:-}
REREVIEW=${REREVIEW:-false}
spec_repo="depromeet/checkout-spec"

# 다시 검사는 이전 지적을 뺀 결과라 "새" 지적으로 적는다.
title="문서 정합성 검사 (Codex)" none="어긋난 곳 없음." new=""
[[ "$REREVIEW" != "true" ]] || { title="문서 정합성 검사 (Codex, 다시)" none="새 어긋남 없음." new="새 "; }

# 첫 줄은 이 PR 의 이전 검사 댓글을 찾는 표시다. 다시 검사는 이 표시가 있는 봇 댓글의 지적을 뺀다.
echo "<!-- doc-review -->"
echo "## $title"
echo
if [[ -n "$SPEC_SHA" ]]; then
  # 커밋 하나가 spec 레포의 모든 문서 상태를 정한다. 그 시점의 PRD.md 와 be/*.md 전체와 대조했다는 뜻이다.
  # shellcheck disable=SC2016 # 백틱은 마크다운의 코드 표시라 그대로 출력한다
  echo "spec 레포 기준: [${SPEC_SHA:0:7}](https://github.com/$spec_repo/commit/$SPEC_SHA) 시점의 \`PRD.md\`, \`be/*.md\` 전체와 대조"
else
  # shellcheck disable=SC2016
  echo 'spec 레포(`PRD.md`, `be/*.md`): 검사 못 함 (받지 못함)'
fi
echo

if ! jq -e '(.status | IN("pass", "fail")) and (.findings | type == "array")' "$result" > /dev/null 2>&1; then
  echo "검사 못 함: 결과가 없다. 실행 로그를 확인한다 (시크릿 없음, 로그인 만료, Codex 실패 등)."
  exit 0
fi

errors=$(jq '[.findings[] | select(.severity == "error")] | length' "$result")
questions=$(jq '[.findings[] | select(.severity == "question")] | length' "$result")

if ((errors + questions == 0)); then
  echo "$none"
else
  echo "${new}어긋남 ${errors}개, ${new}확인 필요 ${questions}개"
  # 출처마다 절을 나눈다. 순서는 고정하고, 지적이 없는 출처는 절을 뺀다.
  # 출처|제목|고칠 곳
  for section in \
    "server-docs|서버 문서|변경과 같은 PR에서 서버 문서를 고친다" \
    "be-spec|API 스펙 (be/)|코드를 스펙에 맞추거나, spec 레포에 스펙 수정 PR을 올린다" \
    "prd|PRD|코드를 PRD에 맞추거나, PRD의 열린 질문(OQ)으로 올린다"; do
    IFS='|' read -r source title guide <<< "$section"
    count=$(jq --arg s "$source" '[.findings[] | select(.source == $s)] | length' "$result")
    ((count > 0)) || continue
    echo
    echo "### $title"
    echo "고칠 곳: $guide"
    echo
    echo "| 구분 | 문서 | 코드 | 이유 |"
    echo "| --- | --- | --- | --- |"
    # 표 칸이 깨지지 않게 | 와 줄바꿈을 바꾼다.
    # spec 쪽 지적의 문서 위치는 받은 커밋의 그 줄로 링크한다. 커밋을 모르면 위치만 적는다.
    blob=""
    [[ "$source" == "server-docs" || -z "$SPEC_SHA" ]] || blob="https://github.com/$spec_repo/blob/$SPEC_SHA"
    jq -r --arg s "$source" --arg blob "$blob" '
      def cell: gsub("\\|"; "\\|") | gsub("\r?\n"; " ");
      def at: "`\(.file):\(.line)`";
      def loc: "\(at) \(.quote | cell)";
      def docloc: if $blob == "" then loc else "[\(at)](\($blob)/\(.file)#L\(.line)) \(.quote | cell)" end;
      [.findings[] | select(.source == $s)]
      | sort_by(.severity != "error")[]
      | "| \(if .severity == "error" then "어긋남" else "확인 필요" end) | \(.doc | docloc) | \(.code | loc) | \(.reason | cell) |"
    ' "$result"
  done
fi

echo
if [[ "$BLOCKING" == "true" ]]; then
  echo "어긋남이 있으면 이 검사가 실패한다."
  ((errors == 0)) || exit 1
else
  echo "결과만 남기고 머지를 막지 않는다."
fi
