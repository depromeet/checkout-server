# E1-4 운영 환경 구성

이슈: #157 · 에픽: E1 인프라 · 담당: 승환 · 명세: —

## 세부 작업

- [ ] 계정 (사람, 콘솔)
  - [x] advanced 가입·유료 플랜, IAM 사용자, 로컬 CLI 프로필 `checkout-prod` (계정)
  - [x] 서울 Lightsail 조회, 조직 미가입(SCP 없음) 확인 (서울 확인)
  - [ ] 루트 MFA (계정)
  - [ ] 서버 담당 두 사람이 IAM 사용자를 따로 쓰고 키는 공유하지 않음, 콘솔 로그인 MFA (계정)
- [ ] Terraform 뼈대 (`terraform/` 뼈대)
  - [x] `.gitignore`에 Terraform 항목(state, `.terraform/`, `*.tfvars`, `*.tfplan`, `backend.hcl`), `terraform.tfvars.example`
  - [x] `terraform/bootstrap`: state 버킷(버전 관리, 공개 차단, 암호화, HTTP 거부, `prevent_destroy`). 이 디렉터리만 로컬 state
  - [x] bootstrap apply (plan 확인받은 뒤)
  - [x] `terraform/prod/<스택>`: S3 backend + `use_lockfile`(스택마다 key 따로), 공용 `prod/backend.hcl`, 기본 태그. 다른 리전은 provider 별칭 대신 자원의 `region` 인자
  - [x] 파일은 자원 종류마다 하나, 정책은 `data.tf` (참고: DevopsArtFactory/terraform-provisioning 스타일을 줄임)
  - [x] `scripts/ci/select-tests.sh` 건너뛰기 목록에 `terraform/`, `docs/architecture.md`의 "인프라 코드화" 수정
- [ ] 비용 (계정)
  - [x] Budgets 월 $25(tfvars, 코드 기본값 30), 실제 80%·100%, 예상 100% 메일 알림(Terraform, `prod/account`). IAM 사용자로 Budgets 조회됨(결제 정보 IAM 접근 따로 켤 필요 없어 보임)
  - [x] account apply
  - [ ] 보안 알림 메일 구독 확인(링크 누르기, 사람)
- [ ] 계정 보안 (`prod/account`, 계정)
  - [x] CloudTrail: 모든 리전 관리 이벤트, 로그 무결성 검증, 로그 버킷 Object Lock COMPLIANCE 90일·365일 뒤 삭제
  - [x] IAM Access Analyzer 외부 접근(무료)만, 서울
  - [x] GuardDuty 쓸 수 있는 17개 리전 전부, 기본 탐지 + S3 보호만
  - [x] 보안 알림: GuardDuty 심각도 4 이상·Access Analyzer 새 외부 접근 → 서울 SNS 메일(다른 리전은 서울 이벤트 버스로 넘김)
  - [x] 계정 전체 S3 공개 차단, IAM 비밀번호 규칙, 서울 EBS 기본 암호화
  - [x] account plan → 확인 → apply (174개 생성, 다시 plan 해 차이 없음 확인)
  - [ ] GuardDuty 무료 30일 끝나기 전 콘솔 사용량(예상 비용) 확인
- [ ] 서버 (서버, `prod/server`)
  - [x] Lightsail 2GB + 고정 IP + 공개 포트 80/443만(접속은 SSM만, 22는 머지 뒤 apply로 닫음) + 자동 스냅샷 add-on(18:00 UTC), `prevent_destroy`, `user_data`는 처음만 (`prod/server` 코드). SSM 등록 전에만 22번을 `lightsail-connect`(브라우저 SSH)에 연다
  - [x] server plan → 확인 → apply (12개, 다시 plan 해 차이 없음, 인스턴스 running·포트 80/443 + 22는 lightsail-connect만·자동 스냅샷 확인)
  - [x] user_data: Docker(journald 드라이버, live-restore, no-new-privileges), swap 2GB, journald 1GB, 옛 이미지 정리 타이머, 보안 업데이트 자동 적용, SSM 에이전트, AWS CLI. Lightsail이 앞에 자기 스크립트를 붙여 sh(dash)로 돌려서 sh 껍데기 + bash 스크립트(`/usr/local/sbin/checkout-bootstrap.sh`)로 바꿈
  - [x] 지금 서버는 처음 user_data가 `pipefail`에서 멈춰서, 고친 스크립트를 Run Command로 실행(성공). 설치 결과 확인
  - [ ] 2GB 메모리 실측 (메모리 실측). 운영 서버에 에이전트까지 모두 켠 상태로 30분 부하(저장 반복 + 링크 정리 작업 4개 동시 + 채팅·목록 조회). `docker stats` 최고값, `free -m`, `vmstat` swap 입출력, OOMKilled 확인
    - 통과: app 최고값 615MB(상한 80%) 이하, 부하 중 swap 입출력 거의 0, 서버 여유 메모리 200MB 이상
    - 떨어지면: app 1GB·postgres 512MB로 조정 → 그래도 모자라면 4GB($24). 사양 변경은 스냅샷으로 새 인스턴스 + 고정 IP 옮기기(런북)
- [ ] SQS (SQS, `prod/app`)
  - [x] 큐 + DLQ(최대 수신 5번, SSE-SQS, HTTP 거부, DLQ는 작업 큐에서만 받음) (`prod/app` 코드)
  - [x] 앱 SQS 전용 IAM 사용자·정책(Terraform, 큐 하나에 발행·받기·삭제만, 서버 고정 IP 조건). 서버 IP가 필요해 `prod/server`에 둠
  - [x] 액세스 키는 CLI로 발급해 화면 출력 없이 `put-param.sh`로 SSM에 넣음. 서버에서 발행·받기·삭제 성공, purge 거부, 노트북에서 같은 키 거부(SQS 엔드포인트는 IPv4만이라 고정 IP 조건이 맞음)
- [ ] 비밀값 (SSM Parameter Store, `prod/app`)
  - [x] `/checkout/prod/env/<환경변수 이름>` SecureString(AWS 관리 키 `aws/ssm`). 값은 state·레포·대화에 남기지 않음 (`prod/app` 코드)
  - [x] `JWT_SECRET`(영숫자 64자 = Base64 48바이트), `DB_PASSWORD`(영숫자 40자): Terraform 임시 무작위 값 + `value_wo`, `prevent_destroy`
  - [x] 사람이 넣는 값(카카오·LLM 키, SQS 액세스 키, `KAKAO_ALLOWED_REDIRECT_URIS`): `terraform/scripts/put-param.sh`(값을 인자·화면에 안 남김, 600 임시 파일, 허용 이름만). 테스트 `test-put-param.sh`
  - [x] 비밀이 아닌 설정(`SPRING_PROFILES_ACTIVE`, `SITE_ADDRESS`, `DB_NAME`, `DB_USERNAME`, `SQS_REGION`, `SQS_QUEUE_URL`)은 String
  - [x] app plan → 확인 → apply (20개), state에 비밀값이 없는지 확인(값 칸 비어 있음, `has_value_wo`)
  - [ ] 서버가 배포 때 SSM에서 `/srv/checkout/.env`(권한 600)를 만듦. SSM 노드 역할 자격 증명을 서버 CLI가 쓸 수 있는지 확인, 되면 앱 SQS도 그 역할로 할 수 있는지 확인
- [ ] 운영 compose (운영 compose)
  - [ ] journald 로그 드라이버, Caddy 메모리 상한(128MB), Caddy 접속 로그(상태 확인 제외)
  - [ ] 서버 `.env` 작성 (사람) → SSM에서 만드는 방식으로 바뀌면 값 입력만 사람
- [ ] 접속·로그 (SSM, CloudWatch 에이전트)
  - [x] SSM 하이브리드 노드 역할(Terraform): 환경변수 읽기, 백업 올리기만, 로그·지표 쓰기 (`prod/server` 코드)
  - [x] 활성화는 CLI, 브라우저 SSH로 등록(Online), 다 쓴 활성화 삭제
  - [x] 노드 역할 확인(Run Command): 환경변수 8개 읽기·복호화, 백업 `postgres/` 올리기만(지우기·읽기·다른 경로·SSM 쓰기 거부)
  - [x] Session Manager 접속 확인(`ssm-user`)
  - [ ] 22번 닫기(`browser_ssh_enabled` 기본값 false, PR 머지 뒤 apply)
  - [ ] 리뷰 반영 apply(PR 머지 뒤): 노드 역할에 앱 경로 밖 파라미터 읽기 거부, 백업은 없는 이름으로만 올리기(If-None-Match 강제)·이전 버전 1일. apply 뒤 서버에서 다른 경로 `GetParameter` 거부, 백업 조건 없이 올리기 거부·같은 이름 다시 올리기 실패·새 이름 성공 확인
  - [x] 로그 그룹 30일(Terraform: app, caddy, system)
  - [ ] CloudWatch 에이전트 설정(app·Caddy 로그, 루트 디스크·메모리), 컨테이너별 구분 확인
- [ ] 연결 (연결)
  - [ ] Porkbun `api` A 레코드 부탁(팀원, Terraform 밖), 인증서 발급 확인
  - [ ] Vercel `API_URL`(웹), 카카오 운영 콜백, Gemini 유료 키, Anthropic 운영 한도 (사람)
- [ ] 백업 (백업, 복원 리허설)
  - [x] 백업 버킷 + 수명 주기(보관 30일, 이전 버전 1일)(Terraform `prod/app` 코드). 서버는 없는 이름으로 올리기만(노드 역할, `prod/server`)
  - [ ] 백업 스크립트(`set -euo pipefail`, `pg_restore --list`·크기 하한 검증, 날짜·시각 이름 `postgres/<UTC 시각>.dump`, `put-object --if-none-match '*'`, 성공 지표) + systemd 타이머
  - [ ] 수동 스냅샷 주 1회 절차
  - [ ] 복원 리허설: 새 인스턴스에서 덤프로 앱 기동
- [ ] 문서 (문서)
  - [x] `docs/deployment.md` 7절 "운영 인프라 (Terraform)": 구조, 실행 순서, 계정 보안 표(서울 단가)
  - [ ] `docs/deployment.md` 운영 절과 런북(접속, 손 배포, 되돌리기, 복원, 사양 올리기)
  - [x] `docs/plan/roadmap.md`: E1-4·E8-2 이슈 번호, E1-6 행 추가(#158)
  - [ ] `docs/plan/roadmap.md`: E1-5 이슈 번호(#159)·주차 (보류, 승환 확인 대기)

## 참고

- 규칙: `.claude/rules/architecture.md` (코드 변경 없음, 경로 규칙만 해당)
- 문서: `docs/deployment.md`(환경변수, 5절 비밀값, 7절 운영 인프라), `docs/ci.md`(테스트 선택), `docs/architecture.md`(배포 구성, 지금 넣지 않는 것)
- 결정: 운영 리전 서울·운영 별도 계정(12/4·12/6 승환), Terraform은 공개 레포 `terraform/`·state와 비밀값 제외(12/6), Terraform으로 할 수 있는 건 다 Terraform으로(12/7 승환), Terraform 확정·`bootstrap` + `prod/{account,server,app}` 구조·비밀값 SSM SecureString(`aws/ssm`)·22번 닫고 SSM만·CloudTrail(Object Lock COMPLIANCE 90일)·Access Analyzer·GuardDuty 넣기·관리자 MFA 필수 역할은 안 함·GuardDuty 17개 리전 전부(유출 키로 다른 리전에 자원 만드는 경우 대비)·알림은 메일(12/7 승환)

## 작업 중 메모

- Terraform으로 못 하는 것: 루트 MFA, SSM 활성화 코드(state에 남지 않게 CLI), 앱 SQS 액세스 키(같은 이유), 외부 키 값(카카오·LLM), Porkbun·Vercel·카카오 콘솔 설정.
- 정할 것(이슈 본문): 백업 보관 기간, Anthropic 지출 한도.
- 예산 금액: 첫 달 $25(12/7 승환), 한 달 실제 비용을 본 뒤 조정.
- 백업 보관 30일(12/7 승환). 처리방침에 탈퇴 뒤 백업에 최대 30일 남는다는 문구 필요(실제 완전 삭제는 만료 뒤 하루 안).
- 디스코드 알림: SNS → Lambda → 웹훅(웹훅 URL은 SSM SecureString). 채널 웹훅 권한이 있는 사람이 URL을 만들어야 함.
- 보안 3종 월 예상(서울 단가는 AWS Price List API 확인, 사용량은 추정): CloudTrail 약 $0.15(S3 PUT), Access Analyzer $0, GuardDuty $0.05~0.25. 합계 $0.5 미만.
- 실측: 컨테이너 없이 OS·Docker·SSM 에이전트·snapd만 떠 있을 때 used 509MB, available 1,396MB(전체 1,905MB). 디스크 4.8G/58G.
- 2GB 메모리 배분: 상한 app 768MB·postgres 640MB·caddy 128MB(예정), 에이전트 2개 100~150MB와 OS·Docker 200~300MB는 추정(미확인). 띄운 직후 실측은 app 355MB·postgres 48MB·caddy 21MB(개발 서버).
