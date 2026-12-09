# E1-4 운영 환경 구성

이슈: #157 · 에픽: E1 인프라 · 담당: 승환 · 명세: —

## 세부 작업

- [ ] 계정 (사람, 콘솔)
  - [x] advanced 가입·유료 플랜, IAM 사용자, 로컬 CLI 프로필 `checkout-prod` (계정)
  - [x] 서울 Lightsail 조회, 조직 미가입(SCP 없음) 확인 (서울 확인)
  - [x] 루트 MFA (계정)
  - [x] 서버 담당 두 사람이 IAM 사용자를 따로 쓰고 키는 공유하지 않음, 콘솔 로그인 MFA (계정)
    - [x] 팀원 그룹 `checkout-prod-team`(`/team/`, Terraform 밖 CLI): 관리형 정책 `checkout-prod-team-self-service`(자기 비밀번호·MFA·키, MFA 없으면 MFA 등록 말고 모두 거부), `checkout-prod-team-operate`(서버 접속·명령, `/checkout/prod/` 로그·지표, 큐 보기·DLQ 다시 보내기, Lightsail 보기·수동 스냅샷·재부팅·켜기(장애 대응), 외부 키 넣기, 백업 받기). 정책 시뮬레이터로 확인
    - [x] 팀원 사용자 만들어 그룹에 넣기, 콘솔 접근·MFA (사람)
    - [ ] EC2·RDS로 옮기면 그룹 정책에 그 권한 추가
    - [x] 승환 관리자 사용자 MFA 확인(사람)
- [x] Terraform 뼈대 (`terraform/` 뼈대)
  - [x] `.gitignore`에 Terraform 항목(state, `.terraform/`, `*.tfvars`, `*.tfplan`, `backend.hcl`), `terraform.tfvars.example`
  - [x] `terraform/bootstrap`: state 버킷(버전 관리, 공개 차단, 암호화, HTTP 거부, `prevent_destroy`). 이 디렉터리만 로컬 state
  - [x] bootstrap apply (plan 확인받은 뒤)
  - [x] `terraform/prod/<스택>`: S3 backend + `use_lockfile`(스택마다 key 따로), 공용 `prod/backend.hcl`, 기본 태그. 다른 리전은 provider 별칭 대신 자원의 `region` 인자
  - [x] 파일은 자원 종류마다 하나, 정책은 `data.tf` (참고: DevopsArtFactory/terraform-provisioning 스타일을 줄임)
  - [x] `scripts/ci/select-tests.sh` 건너뛰기 목록에 `terraform/`, `docs/architecture.md`의 "인프라 코드화" 수정
- [x] 비용 (계정)
  - [x] Budgets 월 $25(tfvars, 코드 기본값 30), 실제 80%·100%, 예상 100% 메일 알림(Terraform, `prod/account`). IAM 사용자로 Budgets 조회됨(결제 정보 IAM 접근 따로 켤 필요 없어 보임)
  - [x] account apply
  - [x] 예산 $35(코드 기본값, 로컬 tfvars 덮어쓰기는 지움). 서버 4GB $24 + 나머지 (Terraform PR) → 12/9 확인: 적용돼 있음(월 35.0)
  - [x] 보안 알림 메일 구독 확인(링크 누르기, 사람) → 12/9 구독 확인 메일을 다시 보내 누름, 시험 메일 받음
- [ ] 계정 보안 (`prod/account`, 계정)
  - [x] CloudTrail: 모든 리전 관리 이벤트, 로그 무결성 검증, 로그 버킷 Object Lock COMPLIANCE 90일·365일 뒤 삭제
  - [x] IAM Access Analyzer 외부 접근(무료)만, 서울
  - [x] GuardDuty 쓸 수 있는 17개 리전 전부, 기본 탐지 + S3 보호만
  - [x] 보안 알림: GuardDuty 심각도 4 이상·Access Analyzer 새 외부 접근 → 서울 SNS 메일(다른 리전은 서울 이벤트 버스로 넘김)
  - [x] 계정 전체 S3 공개 차단, IAM 비밀번호 규칙, 서울 EBS 기본 암호화
  - [x] account plan → 확인 → apply (174개 생성, 다시 plan 해 차이 없음 확인)
  - [ ] GuardDuty 무료 30일 끝나기 전 콘솔 사용량(예상 비용) 확인
- [x] 서버 (서버, `prod/server`)
  - [x] Lightsail 2GB + 고정 IP + 공개 포트 80/443만(접속은 SSM만, 22는 머지 뒤 apply로 닫음) + 자동 스냅샷 add-on(18:00 UTC), `prevent_destroy`, `user_data`는 처음만 (`prod/server` 코드). SSM 등록 전에만 22번을 `lightsail-connect`(브라우저 SSH)에 연다
  - [x] server plan → 확인 → apply (12개, 다시 plan 해 차이 없음, 인스턴스 running·포트 80/443 + 22는 lightsail-connect만·자동 스냅샷 확인)
  - [x] user_data: Docker(journald 드라이버, live-restore, no-new-privileges), swap 2GB, journald 1GB, 옛 이미지 정리 타이머, 보안 업데이트 자동 적용, SSM 에이전트, AWS CLI. Lightsail이 앞에 자기 스크립트를 붙여 sh(dash)로 돌려서 sh 껍데기 + bash 스크립트(`/usr/local/sbin/checkout-bootstrap.sh`)로 바꿈
  - [x] 지금 서버는 처음 user_data가 `pipefail`에서 멈춰서, 고친 스크립트를 Run Command로 실행(성공). 설치 결과 확인
  - [x] 4GB(`medium_3_0`, 2 vCPU, 80GB, $24)로 다시 만들기 (Terraform PR). 서버가 빈 지금 `bundle_id`만 바꿔 새로 만들고 고정 IP 다시 붙이기, `free -m`으로 쓸 수 있는 메모리 확인. 인스턴스 `prevent_destroy`는 이 PR에서 끄고 운영 compose PR에서 다시 켬. 이름이 같아도 고정 IP 연결·공개 포트를 다시 만들게 `replace_triggered_by`(새 인스턴스는 기본 포트 22가 열려 뜸). SSM은 처음처럼 `browser_ssh_enabled`를 잠깐 켜고 브라우저 SSH로 다시 등록한 뒤 끔, 옛 노드 등록 해제 → 12/8 apply(#166): `medium_3_0` running, 고정 IP 다시 붙음, 새 노드 등록·옛 노드 해제·22 닫음, 다시 plan 차이 없음. `free -m` 전체 3,832MB(추정보다 68 적음)
  - [x] 4GB 메모리 실측 (메모리 실측). 관측 도구까지 모두 켠 상태로 30분 부하(저장 반복 + 링크 정리 작업 4개 동시 + 채팅·목록 조회). LLM은 실제로 부르지 않고 가짜 LLM 서버(`baseUrl` 설정)로, 링크 수집도 가짜 페이지 서버로. `docker stats` 최고값, `free -m`, `vmstat` swap 입출력, OOMKilled 확인 → 12/9: 운영 DB에 테스트 데이터가 남지 않게(승환) 운영 app만 멈추고 같은 이미지·같은 상한(1,024MB)의 테스트 app + 빈 postgres(640MB) + 가짜 SQS·카카오·LLM·링크 페이지로 10분. 워커 4개 계속 참(링크 정리 10분 약 1,000건), 조회 초당 약 6건, 채팅 질문 초당 1건. app 최고 506MB / 1,024MB, 서버 사용 최고 1,746MB / 3,832MB, swap 입출력 0, OOM 0. 한계: 채팅 답변은 운영 이미지(V10)에서 LLM 호출 전에 실패해 답변 생성 부하는 빠짐. 운영 DB 건수 변화 없음(회원·저장물·채팅 0) 확인
    - 통과: 컨테이너마다 최고값이 상한의 80% 이하, OOMKilled 없음, 부하 중 swap 입출력 거의 0
    - 떨어지면: 실측에 맞게 상한을 다시 나눔(합은 쓸 수 있는 메모리를 넘지 않음, 여유 768MB 유지)
- [x] SQS (SQS, `prod/app`)
  - [x] 큐 + DLQ(최대 수신 5번, SSE-SQS, HTTP 거부, DLQ는 작업 큐에서만 받음) (`prod/app` 코드)
  - [x] 앱 SQS 전용 IAM 사용자·정책(Terraform, 큐 하나에 발행·받기·삭제만, 서버 고정 IP 조건). 서버 IP가 필요해 `prod/server`에 둠
  - [x] 액세스 키는 CLI로 발급해 화면 출력 없이 `put-param.sh`로 SSM에 넣음. 서버에서 발행·받기·삭제 성공, purge 거부, 노트북에서 같은 키 거부(SQS 엔드포인트는 IPv4만이라 고정 IP 조건이 맞음)
- [x] 비밀값 (SSM Parameter Store, `prod/app`)
  - [x] `/checkout/prod/env/<환경변수 이름>` SecureString(AWS 관리 키 `aws/ssm`). 값은 state·레포·대화에 남기지 않음 (`prod/app` 코드)
  - [x] `JWT_SECRET`(영숫자 64자 = Base64 48바이트), `DB_PASSWORD`(영숫자 40자): Terraform 임시 무작위 값 + `value_wo`, `prevent_destroy`
  - [x] 사람이 넣는 값(카카오·LLM 키, SQS 액세스 키, `KAKAO_ALLOWED_REDIRECT_URIS`): `terraform/scripts/put-param.sh`(값을 인자·화면에 안 남김, 600 임시 파일, 허용 이름만). 테스트 `test-put-param.sh`
  - [x] 비밀이 아닌 설정(`SPRING_PROFILES_ACTIVE`, `SITE_ADDRESS`, `DB_NAME`, `DB_USERNAME`, `SQS_REGION`, `SQS_QUEUE_URL`)은 String
  - [x] app plan → 확인 → apply (20개), state에 비밀값이 없는지 확인(값 칸 비어 있음, `has_value_wo`)
  - [x] 서버가 SSM에서 `/srv/checkout/.env`(root 600)를 만드는 스크립트 `deploy/prod/write-env.sh`. 값은 화면·로그에 안 남김. 서버 CLI는 노드 역할을 쓰는 것 확인함(root만). 앱 컨테이너는 그 자격 증명을 못 쓰므로 앱 SQS는 고정 IP 조건의 정적 키로 둠 → 서버 AWS CLI가 snap이라 리다이렉트(`> 파일`) 출력이 AppArmor에 막혀 파이프로 받음. 서버에서 실행해 .env(root 600) 확인
- [ ] 운영 compose (운영 compose)
  - [x] `deploy/prod/compose.yaml`·`deploy/prod/Caddyfile`: 개발 서버 compose 바탕. journald 로그 드라이버(컨테이너 이름 태그), 이미지 `main`, Caddy 접속 로그(`/actuator/health` 제외) → Caddy 접속·오류 로그 모두 쿼리 문자열·요청 헤더 지움(서버에서 확인)
  - [x] 메모리 상한: 합이 쓸 수 있는 메모리와 딱 맞게. 4GB 3,832MB(실측) = 호스트 572(OS·Docker·SSM 실측 494 + 스크립트) + app 1,024 + postgres 640 + Caddy 128 + Alloy 128 + Loki 256 + Prometheus 224 + Grafana 160 + 여유 700. 다시 만든 뒤 실제 값으로 확정
  - [x] 서버에 올리는 방법: 서버가 main의 `deploy/prod/` 파일을 받아 `/srv/checkout`에 둠(SSM 명령). 자동 배포는 E1-6(#158) → `deploy/prod/install.sh <커밋 SHA>`(GitHub 압축 파일, 커밋 고정)
  - [x] 서버에서 띄우기: postgres·Caddy·app 기동, `docker logs`·`journalctl CONTAINER_NAME=` 로 로그 확인. 외부 키가 없으면 앱이 뜨는지 먼저 확인하고, 안 뜨면 compose·DB·Caddy까지만 확인하고 키 입력(사람) 뒤 다시 확인 → postgres·Caddy 뜸, 인증서 발급(Let's Encrypt) 확인. 앱은 LLM 키가 없으면 뜨지 않음(의도된 동작) → 키 입력 전까지 app 멈춰 둠 → 12/9 확인: 앱도 떠 있음(운영 주소 상태 검사 200)
  - [ ] 외부 키 입력 `put-param.sh` (사람) → 12/9: 카카오 앱 정보·Anthropic 키·디스코드 웹훅 들어감. Gemini 유료 키(12/10) 남음. `KAKAO_ADMIN_KEY`는 없음(없으면 탈퇴 때 카카오 연결 끊기를 건너뛴다)
- [ ] 접속·관측 (SSM, 관측)
  - [x] SSM 하이브리드 노드 역할(Terraform): 환경변수 읽기, 백업 올리기만, 로그·지표 쓰기 (`prod/server` 코드)
  - [x] 활성화는 CLI, 브라우저 SSH로 등록(Online), 다 쓴 활성화 삭제
  - [x] 노드 역할 확인(Run Command): 환경변수 8개 읽기·복호화, 백업 `postgres/` 올리기만(지우기·읽기·다른 경로·SSM 쓰기 거부)
  - [x] Session Manager 접속 확인(`ssm-user`)
  - [x] 22번 닫기(`browser_ssh_enabled` 기본값 false). #162 머지 뒤 apply, 공개 포트 80/443만·Session Manager 접속 확인
  - [x] 리뷰 반영 apply(#162 머지 뒤, 네 스택 다시 plan 해 차이 없음): 노드 역할에 앱 경로 밖 파라미터 읽기 거부, 백업은 없는 이름으로만 올리기(If-None-Match 강제)·이전 버전 1일. apply 뒤 서버에서 다른 경로 `GetParameter` 거부, 백업 조건 없이 올리기 거부·같은 이름 다시 올리기 실패·새 이름 성공 확인
  - [x] 로그 그룹 30일(Terraform: app, caddy, system)
  - [x] Terraform PR(#166): CloudWatch 로그 그룹 3개와 노드 역할의 로그·지표 쓰기 권한 제거, 백업 버킷 `logs/*`에 새 이름으로만 올리기 허용(`postgres/*`와 같은 If-None-Match 조건)
  - [x] 관측 compose(`deploy/prod/` 아래 설정 파일): Alloy가 journald 로그(컨테이너 이름으로 나눔), 호스트·컨테이너 지표, 앱 `/actuator/health` 검사를 모아 Loki·Prometheus(둘 다 서버 15일)로, Grafana로 봄. Grafana 데이터 소스·대시보드·경보 규칙은 파일로 → `deploy/prod/observability/`. 바깥 주소 상태 검사도 추가. 로컬에서 띄워 경보 규칙 10개 평가 확인. Grafana 13.x는 처음 뜰 때 330MB 넘게 써서 12.4로, 관측 768MB를 Alloy 160·Loki 192·Prometheus 192·Grafana 224로 다시 나눔(로컬 실측 90·65·45·120)
  - [ ] 관측 서버 확인(머지·apply 뒤): 네 컨테이너 기동, journald 로그·컨테이너 지표가 Grafana에 보임, 메모리 실측 → #174 배포(12/9): 일곱 컨테이너 기동, swap 0, 경보 11개 정상, 대시보드, Loki에 컨테이너 7개·서버 유닛·앱 수준 라벨, 백업·로그 보관 첫 성공(`logs/` 7,864줄). 컨테이너별 지표가 안 나와(cAdvisor가 Docker를 못 찾음) `cgroup: host`, Docker·containerd 소켓, `/sys` 연결과 CPU·메모리 지표만 모으기로 고침(서버에서 임시로 띄워 확인: 컨테이너 7개 나옴, Alloy anon 80MB). 실측(MB): app 403, grafana 154~174, alloy 122(캐시 포함), loki 74, postgres 44, prometheus 40, caddy 11
  - [x] Grafana 접속: 외부 포트 없이 SSM 포트 포워딩. 사람마다 계정, 관리자 비밀번호는 SSM SecureString(`write-env.sh`) → `GRAFANA_ADMIN_PASSWORD`는 Terraform이 만듦(`value_wo`). 팀원 그룹에 포트 포워딩 권한 이미 있음
  - [x] Grafana 경보: 디스크 70%·85%, 앱 헬스 실패 2분, 5분 에러 로그 급증, 메모리·swap, 백업·로그 보관 실패 → 서버 swap 2GB 사용 경보와 OOM 경보(커널 OOM 횟수 `node_vmstat_oom_kill`. cAdvisor OOM 지표는 커널 로그를 읽어야 해 쓰지 않음), 지표 수집 멈춤·바깥 주소 검사 추가. 컨테이너는 swap을 못 쓰게 `memswap_limit` = `mem_limit`(서버 app 컨테이너가 swap 1GB를 더 쓸 수 있던 것을 확인). 백업·로그 보관은 스크립트가 `metrics/*.prom`에 남긴 성공 시각으로 봄
  - [ ] 경보 받을 곳: 디스코드·Slack 중 정하기(사람). 정할 때까지 Grafana 화면에만 보임 → 12/9 승환: 디스코드 운영 경보 채널. Grafana contact point(`contact-points.yaml`)와 `DISCORD_WEBHOOK_URL`(SSM SecureString). 웹훅 등록·배포 뒤 시험 경보로 확인하면 체크
  - [x] 로그 S3 보관 `deploy/prod/log-archive.sh` + 30분 타이머: journald 커서 파일로 이어 읽기, 압축 `logs/<UTC 시각>.jsonl.gz`, `put-object --if-none-match '*'`, 실패는 Grafana 경보. 테스트(가짜 journalctl·aws). 보관 30일(버킷 수명 주기) → 키는 `logs/<UTC 날짜>/<UTC 시각>.jsonl.gz`, 올린 뒤에만 커서 이동. 보관은 PRD COMMON-07(이용 기록 90일)에 맞춰 `logs/` 90일, `postgres/` 30일로 수명 주기 규칙을 나눔(Terraform, 머지 뒤 apply)
  - [ ] 팀원 그룹 정책 정리(Terraform 밖, CLI): CloudWatch Logs 읽기 빼기, 백업 버킷 `logs/*` 받기 추가
  - [x] journald 영구 저장 유지(`/var/log/journal` 있음·기본 설정 확인함). 죽은 서버 조사는 재부팅 뒤 `journalctl -b -1`, 안 켜지면 스냅샷으로 새 인스턴스
  - [x] 서버 죽음 알림: Lightsail 상태 검사 실패 경보 + 메일. Terraform 리소스가 없어 CLI로 만들고 런북에 적음. 4GB로 다시 만든 뒤, 만들기 전에 가격 확인
  - [x] 운영 프로필 JSON 로그(`logging.structured.format.console`) (#167, 스택 트레이스 8KB 제한)
- [ ] 연결 (연결)
  - [x] Porkbun `api` A 레코드 부탁(팀원, Terraform 밖), 인증서 발급 확인 → 12/9 확인: `api` 주소가 풀리고 HTTPS 상태 검사 200
  - [ ] Vercel `API_URL`(웹), 카카오 운영 콜백, Gemini 유료 키, Anthropic 운영 한도 (사람) → 카카오 운영 콜백 등록(12/9), Gemini 키는 12/10 받기로
  - API 노출은 개발 서버와 같게 둔다: 주소는 열려 있고 API는 로그인 토큰으로만 막음, CORS 없음(웹은 Vercel 서버가 `rewrites`로 부름). 비밀 헤더는 필요해지면 웹팀과 함께
- [ ] 백업 (백업, 복원 리허설)
  - [x] 백업 버킷 + 수명 주기(보관 30일, 이전 버전 1일)(Terraform `prod/app` 코드). 서버는 없는 이름으로 올리기만(노드 역할, `prod/server`)
  - [x] 백업 스크립트 `deploy/prod/backup.sh`(`set -euo pipefail`, `pg_dump -Fc`, `pg_restore --list`·크기 하한 검증, 날짜·시각 이름 `postgres/<UTC 시각>.dump`, `put-object --if-none-match '*'`, 실패는 Grafana 경보) + 테스트(가짜 docker·aws)
  - [ ] systemd 타이머(매일 18:30 UTC, 자동 스냅샷 18:00 뒤) 설치, 한 번 손으로 돌려 S3 업로드·Grafana에서 로그 확인 → 타이머 설치, 손으로 한 번 실행해 S3 업로드 확인(29,874바이트). Grafana 로그 확인은 관측 PR
  - [x] 수동 스냅샷 주 1회 → 12/9 승환: 사람 절차 대신 자동으로. 매주 월요일 Scheduler → Step Functions가 Lightsail API로 날짜 이름 스냅샷을 찍고, 새 스냅샷이 available이 된 뒤에만 available인 weekly 태그 스냅샷 최신 4개를 남기고 지움(error 스냅샷도 지움). 매일 점검으로 30일 넘은 weekly 스냅샷 삭제(12/9 승환: 30일 보관 우선. 서버를 잃으면 점검 스케줄을 꺼야 마지막 것이 남음 → 런북), 8일 안에 찍은 available 스냅샷이 없으면 알림, 목록이 여러 페이지면 지우지 않고 알림. 실패는 보안 알림 메일(Terraform `prod/server/snapshots.tf`, Lambda 없음). PR #185 리뷰로 "지우고 찍기"에서 바꿈(인스턴스가 없으면 다 지워지는 문제, Scheduler 신뢰 정책은 스케줄 그룹 ARN). apply 뒤 손으로 한 번 실행해 확인 → 12/9 apply(추가 8). 손으로 찍기 성공(`checkout-prod-weekly-2026-12-09` available, weekly 태그), 같은 날 다시 찍어 실패 → NotifyFailure 거쳐 Failed, 보안 알림 메일 수신 확인(구독 확인이 빠져 있어 12/9 다시 확인), 점검(`check`) 성공, 점검 스케줄 끄기·켜기(`-target` apply) 확인 뒤 전체 plan 변경 없음
  - [x] 복원 리허설: 덤프로 앱 기동(12/9 승환: 새 인스턴스 대신 로컬 Docker로) → S3 최신 덤프(`20261208T183008Z`)를 postgres:16에 `pg_restore --exit-on-error`로 복원, 운영과 같은 이미지(digest)를 `prod` 프로필로 붙여 health UP·마이그레이션 10개 검증·ERROR 0. 최신 main 이미지로 V11 적용까지 확인. 운영 데이터가 아직 없어 표는 비어 있음
- [ ] 문서 (문서)
  - [x] `docs/deployment.md` 7절 "운영 인프라 (Terraform)": 구조, 실행 순서, 계정 보안 표(서울 단가)
  - [ ] `docs/deployment.md` 운영 절과 런북(접속, Grafana 접속, 파일 올리기, 손 배포, 되돌리기, 백업 확인, 복원, 수동 스냅샷, S3 로그 찾기, 죽은 서버 조사·장애 대응(세션 → compose 재시작 → Lightsail 재부팅·켜기), 팀원 CLI MFA, 사양 올리기), `docs/ci.md` 스크립트 테스트 목록
  - [ ] `docs/architecture.md` 배포 구성에 관측(서버 안 Alloy·Loki·Prometheus·Grafana) 반영
  - [x] `docs/plan/roadmap.md`: E1-4·E8-2 이슈 번호, E1-6 행 추가(#158)
  - [x] `docs/plan/roadmap.md`: E1-5 이슈 번호(#159)·주차 (보류, 승환 확인 대기) → #159, 4주

## 참고

- 규칙: `.claude/rules/architecture.md` (코드 변경 없음, 경로 규칙만 해당)
- 문서: `docs/deployment.md`(환경변수, 5절 비밀값, 7절 운영 인프라), `docs/ci.md`(테스트 선택), `docs/architecture.md`(배포 구성, 지금 넣지 않는 것)
- 결정: 운영 리전 서울·운영 별도 계정(12/4·12/6 승환), Terraform은 공개 레포 `terraform/`·state와 비밀값 제외(12/6), Terraform으로 할 수 있는 건 다 Terraform으로(12/7 승환), Terraform 확정·`bootstrap` + `prod/{account,server,app}` 구조·비밀값 SSM SecureString(`aws/ssm`)·22번 닫고 SSM만·CloudTrail(Object Lock COMPLIANCE 90일)·Access Analyzer·GuardDuty 넣기·관리자 MFA 필수 역할은 안 함·GuardDuty 17개 리전 전부(유출 키로 다른 리전에 자원 만드는 경우 대비)·알림은 메일(12/7 승환), 서버 4GB·관측은 서버 안 Alloy·Loki·Prometheus·Grafana(Grafana Cloud 안 씀, 데이터는 우리 쪽)·CloudWatch는 서버 죽음 알림만·로그는 서버 15일 + S3 30일(30분마다)·Grafana 사람마다 계정(Cognito 안 씀)·예산 $35·부하 테스트에서 LLM 실제 호출 안 함·API 노출은 개발 서버와 같게(12/8 승환)

## 작업 중 메모

- Terraform으로 못 하는 것: 루트 MFA, SSM 활성화 코드(state에 남지 않게 CLI), 앱 SQS 액세스 키(같은 이유), 외부 키 값(카카오·LLM), Porkbun·Vercel·카카오 콘솔 설정.
- 정할 것(이슈 본문): 백업 보관 기간, Anthropic 지출 한도.
- 예산 금액: 첫 달 $25(12/7 승환), 한 달 실제 비용을 본 뒤 조정.
- 백업 보관 30일(12/7 승환). 처리방침에 탈퇴 뒤 백업에 최대 30일 남는다는 문구 필요(실제 완전 삭제는 만료 뒤 하루 안).
- 디스코드 알림: Grafana가 디스코드 웹훅으로 바로 보냄(웹훅 URL은 SSM SecureString). 채널 웹훅 권한이 있는 사람이 URL을 만들어야 함. 보안·예산 알림(SNS 메일)은 그대로.
- 보안 3종 월 예상(서울 단가는 AWS Price List API 확인, 사용량은 추정): CloudTrail 약 $0.15(S3 PUT), Access Analyzer $0, GuardDuty $0.05~0.25. 합계 $0.5 미만.
- 실측: 컨테이너 없이 OS·Docker·SSM 에이전트·snapd만 떠 있을 때 used 509MB, available 1,396MB(전체 1,905MB). 디스크 4.8G/58G.
- 개발 서버를 띄운 직후 실측은 app 355MB·postgres 48MB·caddy 21MB. 관측 도구 상한(Alloy 128·Loki 256·Prometheus 224·Grafana 160)은 추정이라 부하 테스트에서 다시 나눔.
- Lightsail 서버 지표·경보는 CloudWatch가 아니라 Lightsail에 있고, AWS provider 6.75에 Lightsail 경보 리소스가 없음(스키마 확인).