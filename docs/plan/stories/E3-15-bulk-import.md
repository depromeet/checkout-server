# E3-15 한 번에 담기

이슈: #402 · 에픽: E3 · 담당: 승환 · 명세: IMPORT-08 · IMPORT-09

## 세부 작업

- [x] 1단계: 이미 담은 링크 확인 `POST /api/v1/import/links/check` (완료 조건: 이미 담은 · 겹치는 · 링크가 아닌 것을 나눠 알림, 받은 주소를 저장하거나 로그에 남기지 않음)
  - [x] 서비스 테스트: 네 가지 판정과 순서, 이미 담은 링크가 두 번 있으면 둘 다 `ALREADY_SAVED`, 지운 저장물과 다른 회원의 링크는 `NEW`, 주소 모양만 다른 같은 링크는 `linkKey`가 같음, 0개 · 1,001개는 400, 동의를 철회해도 됨
  - [x] `ItemService.checkLinks`: 링크 저장과 같은 `SaveInput.extractUrl` · `SavedLink.of`를 쓰고, `linkKey`는 `normalizedUrlHash`를 쓴다
  - [x] 저장소 테스트(실제 DB) 뒤 `SavedItemRepository.findActiveUrlHashes`: 해시 1,000개를 쿼리 한 번으로 조회
  - [x] API 테스트 뒤 컨트롤러 · DTO: 응답 모양, 3MB 본문이 실제 Tomcat에서 통과함, 성공 · 400 로그에 주소가 없음
  - [x] `docs/architecture.md` 7장에 구현 규칙 추가
- [ ] 2단계: 5분 · 1시간 기준과 AI 사용량 나누기
  - [x] 정리와 채팅의 AI 사용량을 따로 세고 상한을 따로 둠 (완료 조건: 정리 사용량이 상한에 닿아도 채팅은 됨)
  - [ ] 5분은 정리를 시작한 때부터 세고, 1시간 안에 시작하지 못하면 실패로 끝냄. 한 번에 담은 것은 50개 묶음을 시작한 때부터 센다 (시작 시각 컬럼을 승환 · 나현이 확인한 뒤)
- [ ] 3단계: 한 번에 담기 · 진행 상황 · 결과 확인 (테이블 구조를 승환 · 나현이 확인한 뒤)
- [ ] 4단계: 30분 뒤 자동 재시도 · 모두 다시 정리
  - [ ] 다시 정리 중인 저장물이 많아도 `ItemService.collectionProgress`를 쓰는 조회(현황 · 목록 등)의 쿼리 수가 늘지 않게 한 번에 읽기. 저장물 수를 늘려도 쿼리 수가 같은지 테스트로 확인 (PR #404 리뷰)
- [ ] 5단계: 이미지 여러 장

## 참고

- 규칙: `.claude/rules/architecture.md`, `api.md`, `storage.md`, `testing.md`, `logging.md`
- 문서: checkout-spec `be/api-import.md` 7절 I-6 ~ I-9, `be/api-collection.md` 7절 S-13 · S-14, `docs/architecture.md` 7장 · 8장
- 결정: 이미지는 일주일 50장, 한 번에 20장으로 시험한다(12/31 승환)

## 작업 중 메모

- 본문 상한은 앱에도 Caddy에도 아직 없다. spec은 I-6 · I-7 3MB, I-10 11MB이고 넘으면 413이다. Caddy에서 64KB로 막는 PR #279(Draft)는 이 세 경로를 따로 둬야 한다.
- 운영과 같은 메모리(컨테이너 896MB, 힙 55%)로 쟀을 때, 다 읽고 나서 개수를 세면 짧은 글자로 채운 40MB 한 개나 3MB 20개 동시 요청에 메모리가 바닥났다. 그래서 읽는 도중에 멈춘다.
- NUL 문자가 든 주소가 하나라도 있으면 공용 규칙(`NulRejectingStringDeserializer`)대로 요청 전체가 400이다.
- 테이블 초안(12/31 승환 확인, 나현 확인 전): `import_batch`(`id`, `member_id`, `request_id`, `item_type`, `total_count`, `duplicate_count`, `created_at`, `finished_at`, `confirmed_at`), `saved_item.import_batch_id`, `processing_job.started_at`. 끝난 개수는 컬럼 없이 처리 상태, 다시 정리 작업, 삭제 여부로 센다.
- 저장물 토큰 상한 회원 400만 · 전체 4,000만으로 시작한다(1/1 승환). 11/24 실험 평균(링크당 4,425)으로 500개의 99%를 어림한 값과, 하루에 10명이 500개씩 담는 경우다. 1/5 운영 배포 전에 나현과 정한다.
