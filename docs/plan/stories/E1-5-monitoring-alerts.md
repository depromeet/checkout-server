# E1-5 모니터링과 비용 알림

이슈: #159 · 에픽: E1 · 담당: 승환 · 명세: —

<!--
무엇을·왜·완료 조건은 이슈에 있다. 여기에 다시 적지 않는다.
이 스토리의 PR에서 이 파일을 지운다.
-->

## 세부 작업

- [x] 전체 토큰 상한 로그 (코드와 테스트)
  - [x] `LlmUsageGuardTest`: 전체 상한에 걸리면 `하루 전체 토큰 상한` 로그가 남고, 사용자별 상한에 걸리면 남지 않는다(실패하는 테스트 먼저)
  - [x] `LlmUsageGuard`: 전체 상한으로 거절할 때 WARN 로그를 남긴다. 회원 번호·내용은 넣지 않는다
- [x] Grafana 로그 경보 3개 (Grafana 로그 경보 3개)
  - [x] `deploy/prod/observability/grafana/provisioning/alerting/`에 새 파일로 규칙 3개: 작업 실패로 끝남(사용자 쪽 코드·LLM 상한 제외), LLM 크레딧 소진, 전체 토큰 상한
  - [x] 경보 라벨·annotation에 로그 줄 내용, 회원·작업·저장물 번호를 넣지 않는다. 개수만
  - [x] `test-scripts.sh` 설치 검사에 새 파일 경로를 넣는다
- [ ] SQS CloudWatch 경보 2개와 디스코드 알림 (SQS CloudWatch 경보 2개와 메일 구독 → 디스코드로 바꿈)
  - [x] Lambda 중계 코드와 테스트: SNS로 받은 경보를 디스코드 웹훅으로 보낸다. 경보 이름·상태·사유만 보낸다
  - [x] `terraform/prod/app`: 운영 경보 SNS 토픽, Lambda(구독), 작업 큐 가장 오래 기다린 메시지 나이 15분 초과, DLQ 메시지 1개 이상
  - [x] 웹훅 주소는 SSM 파라미터(승환이 `put-param.sh`로 넣음). Grafana와 같은 `/checkout/prod/env/DISCORD_WEBHOOK_URL`을 실행할 때 읽는다(157 세션 확인)
  - [ ] `terraform fmt`·`validate`, PR 리뷰 → main 머지 → plan 승인 → apply
- [ ] 경보마다 한 번씩 울려 보기 (경보마다 한 번씩 울려 확인)
  - [ ] Grafana 3개: 디스코드 PR(#157) 머지·배포 뒤 시험해 디스코드로 오는지
  - [ ] CloudWatch 2개: `aws cloudwatch set-alarm-state`로 디스코드에 오는지
- [ ] 문서 (`docs/deployment.md`·roadmap)
  - [x] `docs/deployment.md` "운영 서버 관측"에 경보별 대응
  - [x] roadmap E1-5 이슈 번호·주차 확인(이미 #159, 4주)
- [ ] 웹 경로 감시: 넣지 않는 쪽 추천(바깥 주소 상태 검사가 Caddy·인증서·DNS를 이미 본다). 승환 확정 뒤 이슈 "정할 것"에 이유 기록

## 참고

- 규칙: `.claude/rules/architecture.md`, `.claude/rules/testing.md`, `.claude/rules/external.md`(로그에 남기지 않는 것)
- 문서: `docs/deployment.md` 7절 "운영 인프라 (Terraform)", "운영 서버 관측", "자동 배포"
- 결정: #157 디스코드 경보 PR(contact point·알림 정책은 그 PR이 넣는다), 개인정보를 디스코드로 보내지 않기(개수·코드만)

## 작업 중 메모

- #157이 열린 채로 착수(12/9 승환 결정, roadmap 선행 규칙의 예외).
- SQS 경보는 메일 대신 디스코드로(12/9 승환, SNS → Lambda → 웹훅). 서버가 죽어도 울리게 서버 밖에 둔다.
- Gemini 429는 호출 한도라 소진 경보에 넣지 않는다(유료 등급은 후불이라 소진 없음). 경보는 `Claude 크레딧·지출 한도 소진`만.
- 확인 못 한 것: 운영 ECS JSON 로그에서 한글 메시지가 이스케이프되지 않는지(규칙이 한글 문구로 거른다). 경보 시험 때 Explore로 확인한다. aws/ssm 관리 키 복호화에 KMS 권한이 따로 필요한지는 apply 뒤 실제 호출로 확인한다.
- 디스코드 PR 머지 뒤 rebase하면서 deployment.md의 "받을 곳" 줄과 "보안·예산·스냅샷 알림은 메일" 문장을 SQS 경보에 맞게 고친다.
- rebase 충돌 예상: `deploy/prod/test-scripts.sh` 설치 검사 목록 줄(디스코드 PR이 `alerting/contact-points.yaml` 추가, 둘 다 남긴다), `docs/deployment.md` "운영 서버 관측"의 Grafana 표 줄·디스코드 경보 줄 근처.
- Grafana 규칙 시험은 디스코드 PR 머지 뒤. 그 PR이 `rules.yaml` 머리 주석을 고치므로 규칙은 새 파일에 둔다.
