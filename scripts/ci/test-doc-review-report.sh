#!/usr/bin/env bash
# doc-review-report.sh 가 결과 JSON 을 마크다운으로 바꾸고 BLOCKING 에 따라 성공·실패하는지 검사한다.
# 실행: scripts/ci/test-doc-review-report.sh
set -euo pipefail

script="$(cd "$(dirname "$0")" && pwd)/doc-review-report.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
failures=0

fail() { echo "FAIL: $1" >&2; failures=$((failures + 1)); }

# run <결과 파일> <BLOCKING> [SPEC_SHA] [REREVIEW] → 출력은 $work/out.md, 종료 코드는 $code
run() {
  code=0
  BLOCKING="$2" SPEC_SHA="${3:-}" REREVIEW="${4:-false}" "$script" "$1" > "$work/out.md" 2>&1 || code=$?
}
has() { grep -qF -- "$1" "$work/out.md"; }

cat > "$work/found.json" << 'JSON'
{"status":"fail","findings":[
  {"source":"server-docs","severity":"question","doc":{"file":"docs/a.md","line":3,"quote":"질문"},"code":{"file":"b.kt","line":4,"quote":"x"},"reason":"확실하지 않음"},
  {"source":"server-docs","severity":"error","doc":{"file":"docs/ci.md","line":93,"quote":"이미지 5개 | 남긴다\n둘째 줄"},"code":{"file":".github/workflows/ci.yml","line":185,"quote":"KEEP: \"3\""},"reason":"개수가 다르다"}
]}
JSON
echo '{"status":"fail","findings":[{"source":"server-docs","severity":"question","doc":{"file":"a","line":1,"quote":"q"},"code":{"file":"b","line":2,"quote":"c"},"reason":"r"}]}' > "$work/question.json"
echo '{"status":"pass","findings":[]}' > "$work/pass.json"
echo 'not json' > "$work/broken.json"

# 1. 첫 줄은 댓글을 찾는 표시
run "$work/pass.json" false
[[ "$(head -1 "$work/out.md")" == "<!-- doc-review -->" ]] || fail "첫 줄이 댓글 표시가 아님"

# 2. 어긋난 곳이 없으면 그렇게 적고 성공
has "어긋난 곳 없음." || fail "통과 결과 문구가 없음"
((code == 0)) || fail "통과인데 실패함"

# 3. 지적이 있으면 표로 적는다. 어긋남이 먼저, | 와 줄바꿈은 표를 깨지 않게 바꾼다
run "$work/found.json" false
has "어긋남 1개, 확인 필요 1개" || fail "개수 줄이 틀림"
# shellcheck disable=SC2016 # 백틱은 마크다운의 코드 표시라 그대로 비교한다
has '| 어긋남 | `docs/ci.md:93` 이미지 5개 \| 남긴다 둘째 줄 | `.github/workflows/ci.yml:185` KEEP: "3" | 개수가 다르다 |' || fail "어긋남 행이 틀림: $(cat "$work/out.md")"
first=$(grep -m1 -E '^\| (어긋남|확인 필요) \|' "$work/out.md")
[[ "$first" == "| 어긋남 |"* ]] || fail "어긋남이 먼저 나오지 않음"

# 4. BLOCKING=false 면 어긋남이 있어도 성공
((code == 0)) || fail "BLOCKING=false 인데 실패함"
has "결과만 남기고 머지를 막지 않는다." || fail "막지 않는다는 문구가 없음"

# 5. BLOCKING=true 면 어긋남이 있을 때 실패, 확인 필요만 있으면 성공
run "$work/found.json" true
((code == 1)) || fail "BLOCKING=true 이고 어긋남이 있는데 성공함"
run "$work/question.json" true
((code == 0)) || fail "BLOCKING=true 이고 확인 필요만 있는데 실패함"

# 6. 결과가 없거나 깨졌으면 "검사 못 함"으로 성공 (BLOCKING 이어도 막지 않는다)
for f in "$work/broken.json" "$work/missing.json"; do
  run "$f" true
  has "검사 못 함" || fail "$(basename "$f"): 검사 못 함 문구가 없음"
  ((code == 0)) || fail "$(basename "$f"): 결과가 없는데 실패함"
done

sha=0123456789abcdef0123456789abcdef01234567

# 7. spec 을 받았으면 머리에 대조한 spec 레포 시점(커밋)을 링크로 적는다
run "$work/pass.json" false "$sha"
# shellcheck disable=SC2016 # 백틱은 마크다운의 코드 표시라 그대로 비교한다
has "spec 레포 기준: [0123456](https://github.com/depromeet/checkout-spec/commit/$sha) 시점의 \`PRD.md\`, \`be/*.md\` 전체와 대조" || fail "spec 기준 줄이 없음: $(cat "$work/out.md")"

# 8. spec 을 받지 못했으면 spec 쪽만 검사 못 함으로 적고, 서버 문서 결과는 그대로 적는다
run "$work/pass.json" false ""
# shellcheck disable=SC2016
has 'spec 레포(`PRD.md`, `be/*.md`): 검사 못 함 (받지 못함)' || fail "spec 검사 못 함 문구가 없음"
has "어긋난 곳 없음." || fail "spec 을 받지 못했을 때 서버 문서 결과가 없음"
run "$work/pass.json" false "$sha"
if has "검사 못 함 (받지 못함)"; then fail "spec 을 받았는데 검사 못 함 문구가 있음"; fi

# 9. 출처가 섞여 있어도 서버 문서 → API 스펙 → PRD 순서로 절을 나누고, 절마다 고칠 곳을 안내한다
cat > "$work/mixed.json" << 'JSON'
{"status":"fail","findings":[
  {"source":"prd","severity":"question","doc":{"file":"PRD.md","line":120,"quote":"- **INSIGHT-05** 주간 리포트 · 논의 (11/30)"},"code":{"file":"core/a.kt","line":1,"quote":"weekly"},"reason":"논의인 줄을 구현함"},
  {"source":"server-docs","severity":"error","doc":{"file":"docs/ci.md","line":5,"quote":"s"},"code":{"file":"b.yml","line":2,"quote":"c"},"reason":"서버 문서와 다름"},
  {"source":"be-spec","severity":"error","doc":{"file":"be/api-chat.md","line":40,"quote":"GET /api/v1/chats/current"},"code":{"file":"api/ChatController.kt","line":9,"quote":"@GetMapping(\"/api/v1/chat/now\")"},"reason":"경로가 다름"}
]}
JSON
run "$work/mixed.json" false "$sha"
has "어긋남 2개, 확인 필요 1개" || fail "출처가 섞였을 때 개수 줄이 틀림"
order=$(grep -E '^### ' "$work/out.md" | tr '\n' '/' || true)
[[ "$order" == "### 서버 문서/### API 스펙 (be/)/### PRD/" ]] || fail "절 순서가 틀림: $order"
for pair in "서버 문서|고칠 곳: 변경과 같은 PR에서 서버 문서를 고친다" \
  "API 스펙 (be/)|고칠 곳: 코드를 스펙에 맞추거나, spec 레포에 스펙 수정 PR을 올린다" \
  "PRD|고칠 곳: 코드를 PRD에 맞추거나, PRD의 열린 질문(OQ)으로 올린다"; do
  heading="### ${pair%%|*}" guide="${pair#*|}"
  [[ "$(grep -A1 -xF -- "$heading" "$work/out.md" | tail -1 || true)" == "$guide" ]] || fail "$heading 아래 안내가 틀림"
done
[[ "$(grep -A10 -xF '### PRD' "$work/out.md" | grep -c '^| 확인 필요 |' || true)" == 1 ]] || fail "PRD 절에 PRD 지적이 없음"

# 10. 지적이 없는 출처는 절을 빼낸다
run "$work/found.json" false "$sha"
for heading in "### API 스펙 (be/)" "### PRD"; do
  if grep -qxF -- "$heading" "$work/out.md"; then fail "지적이 없는 $heading 절이 나옴"; fi
done
grep -qxF "### 서버 문서" "$work/out.md" || fail "서버 문서 절이 없음"

# 11. spec 쪽 지적의 문서 위치는 받은 커밋의 그 줄로 링크한다. 서버 문서 쪽은 그대로 적는다
run "$work/mixed.json" false "$sha"
# shellcheck disable=SC2016 # 백틱은 마크다운의 코드 표시라 그대로 비교한다
has "| 어긋남 | [\`be/api-chat.md:40\`](https://github.com/depromeet/checkout-spec/blob/$sha/be/api-chat.md#L40) GET /api/v1/chats/current |" || fail "be 지적의 링크가 틀림: $(cat "$work/out.md")"
has "| 확인 필요 | [\`PRD.md:120\`](https://github.com/depromeet/checkout-spec/blob/$sha/PRD.md#L120) - **INSIGHT-05**" || fail "PRD 지적의 링크가 틀림"
# shellcheck disable=SC2016
has '| 어긋남 | `docs/ci.md:5` s |' || fail "서버 문서 지적의 위치가 바뀜"
# spec 커밋을 모르면 링크를 만들지 않고 위치만 적는다
run "$work/mixed.json" false ""
# shellcheck disable=SC2016
has '| 어긋남 | `be/api-chat.md:40` GET /api/v1/chats/current |' || fail "spec 커밋이 없을 때 be 지적의 위치가 틀림"

# 12. 절 안에서는 어긋남이 먼저 나온다
cat > "$work/be-only.json" << 'JSON'
{"status":"fail","findings":[
  {"source":"be-spec","severity":"question","doc":{"file":"be/api-auth.md","line":7,"quote":"A-5 내 정보 — 새로"},"code":{"file":"api/MeController.kt","line":3,"quote":"@GetMapping"},"reason":"구현이 끝나 상태 표기를 바꿔야 함"},
  {"source":"be-spec","severity":"error","doc":{"file":"be/api-auth.md","line":30,"quote":"nickname"},"code":{"file":"api/MeResponse.kt","line":5,"quote":"name"},"reason":"응답 필드 이름이 다름"}
]}
JSON
run "$work/be-only.json" false "$sha"
first=$(grep -A10 -xF '### API 스펙 (be/)' "$work/out.md" | grep -m1 -E '^\| (어긋남|확인 필요) \|' || true)
[[ "$first" == "| 어긋남 |"* ]] || fail "API 스펙 절에서 어긋남이 먼저 나오지 않음: $first"

# 13. 다시 검사(REREVIEW=true)면 제목에 "다시"를 붙이고, 지적이 없으면 새 어긋남이 없다고 적는다. 첫 줄 표시는 같다
run "$work/pass.json" false "$sha" true
[[ "$(head -1 "$work/out.md")" == "<!-- doc-review -->" ]] || fail "다시 검사의 첫 줄이 댓글 표시가 아님"
has "## 문서 정합성 검사 (Codex, 다시)" || fail "다시 검사 제목이 없음"
has "새 어긋남 없음." || fail "다시 검사의 지적 없음 문구가 없음"
if has "어긋난 곳 없음."; then fail "다시 검사인데 처음 검사의 지적 없음 문구가 나옴"; fi
run "$work/found.json" false "$sha" true
has "새 어긋남 1개, 새 확인 필요 1개" || fail "다시 검사의 개수 줄이 틀림: $(cat "$work/out.md")"

# 14. 처음 검사는 제목에 "다시"가 없다
run "$work/pass.json" false "$sha"
has "## 문서 정합성 검사 (Codex)" || fail "처음 검사 제목이 없음"
if has "(Codex, 다시)"; then fail "처음 검사인데 다시 검사 제목이 나옴"; fi

if ((failures > 0)); then
  echo "$failures 개 실패" >&2
  exit 1
fi
echo "doc-review-report: 모두 통과"
