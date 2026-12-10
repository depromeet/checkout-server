# E1-7 운영 Grafana 공개 접속(Cognito 로그인)

이슈: #195 · 에픽: E1 인프라 · 담당: 승환 · 명세: —

## 세부 작업

- [x] 검사 먼저 (설정, 보안 확인)
  - [x] `deploy/prod/test-scripts.sh`: oauth2-proxy 이미지 버전 고정·메모리 상한·호스트 포트 없음, Caddy `grafana` 사이트는 oauth2-proxy로만 넘김, Grafana가 사용자 헤더를 믿는 주소는 oauth2-proxy 하나, `root_url`은 공개 주소. 구현 전에 실패 확인
  - [x] `terraform/scripts/test-put-param.sh`: 새 이름의 종류(클라이언트 비밀값·쿠키 서명 키는 SecureString, 클라이언트 ID·발급자 주소·`GRAFANA_SITE_ADDRESS`는 String)
- [x] 설정 (설정)
  - [x] `compose.yaml`: oauth2-proxy 추가(Cognito OIDC, PKCE, Caddy만 믿음), 고정 주소 망, Grafana 환경변수(auth proxy, 새 사용자 Viewer로 자동 가입, `root_url`)
  - [x] `Caddyfile`: `{$GRAFANA_SITE_ADDRESS}` → oauth2-proxy. 접속 로그 규칙은 API 사이트와 같게
  - [x] `write-env.sh` 필수 값, `put-param.sh` 새 이름, `.env.example` 이름
- [x] 로컬 확인 (보안 확인)
  - [x] 가짜 OIDC 서버로 로그인 흐름, 로그인 안 한 요청은 Grafana에 닿지 않음
  - [x] 위조 헤더 무시: 바깥에서 보낸 `X-Forwarded-Email`, 다른 컨테이너가 Grafana로 바로 보낸 헤더
  - [x] 비상 접속: 포트 포워딩 경로(`127.0.0.1:3000`)에서 관리자 비밀번호로 로그인
  - [x] oauth2-proxy 메모리 사용량(약 10MiB)
- [x] Cognito (사람, 콘솔)
  - [x] 승환: 사용자 풀·앱 클라이언트·로그인 도메인 만들기
  - [x] CLI로 보안 설정 확인: 관리자만 사용자 생성, MFA 필수(OTP 앱), 돌아올 주소 하나
  - [x] 승환: `put-param.sh`로 값 넣기
  - [x] 승환: 사용자 2명(승환·팀원) 만들기(이메일 확인됨으로)
- [ ] DNS (사람)
  - [ ] 팀원: Porkbun `grafana` A 레코드
- [ ] 문서 (문서)
  - [x] `docs/deployment.md`: Grafana 접속, Cognito 설정 목록, 계정 추가·삭제, 비상 접속, 메모리 표, 환경변수 표, 컨테이너 표
  - [x] `docs/plan/roadmap.md` E1-7 행
- [ ] 운영 반영 (설정, DNS·인증서)
  - [ ] PR → 머지 → production 릴리스(새벽) → `write-env.sh` → `install.sh` → oauth2-proxy·Caddy·Grafana 반영
- [ ] 운영 확인 (보안 확인, 계정, 메모리)
  - [ ] 인증서, 로그인 안 한 요청 → Cognito 로그인, MFA 없이 로그인 안 됨, 위조 헤더 무시
  - [ ] 승환·팀원 모두 Admin(첫 로그인 뒤 관리자 계정으로 한 번 올림), 디스코드 경보의 Grafana 링크가 바로 열림
  - [ ] 로그인 1시간 뒤에도 이어지는지(토큰 갱신). oauth2-proxy 로그에 `Refreshing session` 뒤 `Unable to refresh`가 없는지
  - [ ] 메모리 실측으로 상한과 표 맞추기

## 참고

- 규칙: `.claude/rules/architecture.md`(배포 설정만 바꿔 해당 규칙 없음), `CLAUDE.md` 작업 규칙(비밀값, 환경변수 추가)
- 문서: `docs/deployment.md` 환경변수 표, 7절 "운영 서버"(메모리 표, 파일 올리기), "운영 서버 관측"(Grafana 접속)
- 결정: 12/9 승환 — 공개 주소 + Cognito(MFA 필수) + oauth2-proxy, Cognito는 콘솔로 만듦, 사용자 최대 3명(무료 범위)

## 작업 중 메모

- 문서로 확인한 것
  - Cognito managed login(Essentials·Plus 요금제)은 관리자가 만든 사용자가 첫 로그인할 때 OTP 앱 등록(QR)을 띄운다. Lite 요금제에는 예전 hosted UI만 있다.
  - oauth2-proxy는 확인되지 않은 이메일을 기본으로 거절한다(`--insecure-oidc-allow-unverified-email=false`). `--reverse-proxy`를 켜면 기본으로 모든 주소의 `X-Forwarded-*`를 믿으므로 `--trusted-proxy-ip`로 Caddy만 믿게 한다.
  - Grafana auth proxy의 `whitelist`는 IP와 CIDR을 받는다.
- 로컬에서 확인한 것(운영 compose + 가짜 로그인 서버 Dex v2.46.1, 12/10)
  - 이미지는 `quay.io/oauth2-proxy/oauth2-proxy:v7.15.6`(2026-11-05). 플래그 오류 없이 뜨고 OIDC 설정을 읽음.
  - 로그인 전 요청(위조 헤더 포함)은 Grafana에 닿지 않고 로그인 서버로 넘어감. 로그인하면 Viewer로 자동 가입됨(`GF_USERS_ALLOW_SIGN_UP=false`여도 됨).
  - 로그인한 채 보낸 `X-Forwarded-Email`은 무시되고 본인으로 들어감. Grafana에 바로 보낸 위조 헤더는 서버 안·다른 컨테이너 모두 401(`auth-proxy.invalid-ip`).
  - 비상 접속: 헤더 없는 `127.0.0.1:3000`에서 로그인 화면이 뜨고 관리자 비밀번호로 들어감.
  - 로그아웃: Grafana `/logout` → Cognito `/logout`(돌아올 주소 `/oauth2/sign_out`) → oauth2-proxy가 쿠키를 지우고 `/`로 보냄.
  - Dex는 oauth2-proxy가 보내는 `approval_prompt=force` 때문에 승인 화면을 띄움. Cognito가 이 값을 어떻게 다루는지는 운영에서 확인.
- Cognito(12/10 CLI 확인): Essentials, MFA 필수(OTP 앱만), 관리자만 사용자 생성, 이메일로 로그인, 삭제 보호, managed login 도메인, 돌아올 주소·로그아웃 주소 하나씩, scope `openid`·`email`, 토큰 60분·갱신 5일, 사용자 2명 이메일 확인됨. SSM 값 6개 넣음.
- 두 사람의 임시 비밀번호는 12/17쯤 끝난다. 그 전에 운영 반영이 안 되면 콘솔에서 다시 보낸다.
- Cognito 로그인 요청(12/10 curl): oauth2-proxy가 보낼 값 그대로(`approval_prompt=force`, PKCE) 로그인 화면으로 감. 등록하지 않은 돌아올 주소는 `redirect_mismatch`. 로그아웃은 `/oauth2/sign_out`으로 돌려보냄.
- 로컬 토큰 갱신 시험(12/10): Dex v2.46.1은 갱신 요청을 받은 뒤 서버 전체가 응답하지 않음(메모리·SQLite 저장소 모두, 공개 키 주소도). 그래서 갱신 성공은 로컬에서 확인 못 함. oauth2-proxy 쪽에서 확인한 것: 세션이 30분(시험은 1분)을 넘긴 첫 요청에서 토큰 주소로 갱신을 요청함. HTTP 클라이언트에 시간 제한이 없어 로그인 서버가 응답하지 않으면 그 요청도 기다림. 실패하면 그 로그인을 지우고 다시 로그인하게 함.
- 아직 확인 못 한 것: Cognito managed login의 첫 로그인 OTP 등록 화면, Cognito 토큰 갱신(운영 확인 항목).
- 12/10 승환 결정
  - 계정 2개(승환·팀원), 둘 다 Admin. 새 사용자는 Viewer로 자동 가입되고, 관리자 계정이 화면에서 Admin으로 한 번 올린다(Cognito 그룹 → 역할 연결은 하지 않음).
  - Cognito 풀의 사용자는 누구나 들어온다(풀은 관리자만 사용자를 만듦). 이메일 허용 목록은 두지 않는다.
  - Grafana 주소는 `GRAFANA_SITE_ADDRESS`(String)로 `put-param.sh`가 넣는다. Terraform 변수로 두지 않는다.
  - 비상 접속은 SSM 포트 포워딩 + Grafana 관리자 비밀번호로 확정. 이 길로 온 요청의 사용자 헤더는 Grafana가 믿지 않는다(`whitelist`는 oauth2-proxy 주소 하나).
