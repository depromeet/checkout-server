# E6-5 채팅 답변 품질 확인

이슈: #78 · 에픽: E6 채팅 · 담당: 나현 · 명세: CHAT-01

## 세부 작업

- [ ] 실제 LLM 응답 검증의 실행 방법을 정한다 (사람 확인 뒤 진행)
- [ ] 챗봇 라이팅 가이드 4절 검증 사례 CT-01 ~ CT-14를 가상 데이터로 돌린다. 프롬프트로 정해지는 사례와 서버 동작으로 정해지는 사례를 나눠 확인한다 (없어야 할 질문에 없다고 답한 비율을 쟀다)
- [ ] 사례별 판정표(PASS / FAIL / N/A / NOT VERIFIED)를 정리한다. FAIL은 고치지 않고 원인을 프롬프트 · 검색 후보 · 서버 로직으로 나눠 보고한다 (결과를 적고 팀에 공유했다)
- [ ] 테스트 질문 30개, 관련 저장물 포함 비율, 저장물 300개 응답 시간 p50 · p95는 이번 작업에서 하지 않는다 (남은 완료 조건)

## 참고

- 규칙: `.claude/rules/architecture.md`, `.claude/rules/external.md`, `.claude/rules/testing.md`
- 문서: spec `ux-writing/CHATBOT_WRITING.md` 4절, `ux-writing/UX_WRITING_CHECKLIST.md` 4절, PRD 4-4 채팅, `docs/llm-evaluation.md`
- 결정: 질문 · 답변 원문은 커밋하지 않는다(가상 데이터만). 결과 문서 위치는 사람에게 확인한다

## 작업 중 메모
