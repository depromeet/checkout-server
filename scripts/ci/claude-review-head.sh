#!/usr/bin/env bash
# Claude 리뷰가 끝난 뒤 PR 의 마지막 커밋이 리뷰한 커밋과 같은지 본다. .github/workflows/claude-review.yml 이 실행한다.
# 다르면(리뷰하는 동안 푸시가 들어오면) 워크플로가 최신 커밋으로 한 번 더 리뷰한다. 규칙과 이유는 docs/ci.md 6장.
#
# 사용: scripts/ci/claude-review-head.sh <PR 번호> <리뷰한 커밋 또는 ref>
# 출력(GITHUB_OUTPUT 형식): changed=true|false, latest=<PR 의 마지막 커밋>
# 최신 커밋은 refs/remotes/pr/latest 로 받는다. 체크아웃하지 않으므로 PR 의 파일이 실행되지 않는다.
# PR 을 받지 못하면 실패하지 않고 changed=false 로 끝낸다. 이미 끝난 리뷰 결과를 버리지 않기 위해서다.
set -euo pipefail

number="$1"
reviewed=$(git rev-parse "$2^{commit}")

if ! git fetch --quiet --no-tags origin "+refs/pull/$number/head:refs/remotes/pr/latest"; then
  echo "PR #$number 의 마지막 커밋을 받지 못해 리뷰한 커밋(${reviewed:0:7}) 결과를 그대로 쓴다" >&2
  echo "changed=false"
  echo "latest=$reviewed"
  exit 0
fi

latest=$(git rev-parse refs/remotes/pr/latest)
if [[ "$latest" == "$reviewed" ]]; then
  echo "changed=false"
else
  echo "리뷰하는 동안 PR #$number 에 커밋이 들어왔다: ${reviewed:0:7} → ${latest:0:7}" >&2
  echo "changed=true"
fi
echo "latest=$latest"
