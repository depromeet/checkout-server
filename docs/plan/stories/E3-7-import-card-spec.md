# E3-7 가져오기 카드 칩 · 미분류 목록을 spec에 맞춤 (#113 후속)

이슈: #138 · 에픽: E3 · 담당: 승환 · 명세: IMPORT-04, COMMON-03

## 세부 작업

- [x] 동의를 철회한 회원의 카드 칩 (완료 조건 1)
  - [x] `ItemImportWithdrawalTest`: 외부 AI 로 보낼 수 없는 회원이면 I-2 · I-5 의 정리 중 칩이 `PENDING`, 정리 전 · 정리 실패 칩은 그대로, 재분류 중 저장물은 칩 없음 · 재분류 중 아님 · 미분류 목록에 그대로인 테스트를 먼저 쓴다
  - [x] `ImportCard.of` · `ImportChip.of` 에 외부 AI 로 보낼 수 있는지를 받는 인자를 더한다
  - [x] `ItemService.importCards` 가 회원을 한 번 읽어(`Member.canSendToExternalAi`) 넘긴다
  - [x] main 위로 다시 올림: 재분류 중 판정은 #156(`ReclassifyProgress`)이 맡아, 이 스토리는 정리 중 → `PENDING` 칩만 남긴다
- [x] 재분류 중 저장물이 미분류 목록에 들어가는지 (완료 조건 2): 재분류(#135)는 처리 상태를 정리 완료로 둔 채 재분류 작업만 만들어 지금 조건(`DONE && category == null`)에 이미 들어간다. `ItemReclassifyTest` 가 `UNCLASSIFIED` 목록의 재분류 중 카드를 이미 확인한다
- [ ] spec 레포 `be/api-import.md` 표기 수정 PR (완료 조건 3)
  - [ ] 4행: I-1 · I-2 · I-3 · I-4 · I-5 가 서버에서 동작한다고 적는다
  - [ ] 2절 `chip`: 동의를 철회한 회원의 재분류 중 저장물은 칩이 없고 `reclassifying` 이 거짓이라고 적는다
- [x] `docs/architecture.md` 가져오기 카드 설명에 철회 회원 칩 규칙을 맞춘다

## 참고

- 규칙: `.claude/rules/architecture.md`, `.claude/rules/testing.md`
- 문서: spec `be/api-import.md` 2절 `chip`(79행), 5절 I-2 목록에 들어가는 저장물(232행), PRD COMMON-03
- 결정(12/6 승환): 동의를 철회한 회원의 재분류 중 저장물은 "분류 중"을 띄우지 않는다. 칩 없음, `reclassifying` 거짓, 미분류 목록 그대로다. 워커가 철회 회원의 재분류 작업을 이어 가지 않고 끝내서 "정리 전"도 아니다. PRD에 없는 내용이라 spec PR에 같이 적는다

## 작업 중 메모

- 외부 AI 로 보낼 수 있는지는 `Member.canSendToExternalAi` 로 본다. 동의 철회 외에 필수 약관 미동의 · 비활성 회원도 같다. 정리 작업이 멈추는 기준(`MemberConsentService.canSendToExternalAi`)과 같다
