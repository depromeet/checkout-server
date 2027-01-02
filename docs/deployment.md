# 빌드·실행·배포 전제

애플리케이션의 빌드·실행 전제와 개발·운영 서버 구성을 정리한다. 서버 구성은 7절에 있다.

## 1. 요구 사항

| 항목 | 버전 | 비고 |
| --- | --- | --- |
| JDK | 25 | 로컬에 없으면 Gradle이 자동으로 내려받는다 |
| Docker | Compose v2 | 로컬 PostgreSQL·ElasticMQ·S3Mock과 테스트(Testcontainers)에 필요하다 |

## 2. 빌드

```bash
./gradlew build
```

- 테스트가 PostgreSQL·ElasticMQ·S3Mock 컨테이너를 띄우므로 빌드하는 곳에 Docker가 있어야 한다.
- 산출물은 `api/build/libs/` 아래 실행 jar 하나다.
- 실행: `java -jar api/build/libs/api-0.0.1-SNAPSHOT.jar`
- 상태 확인: `GET /actuator/health`. 정상이면 200과 `{"status":"UP"}`을 돌려준다. 배포 후 확인과 외부 상태 점검에 쓴다.

## 3. 이미지

CI가 `develop`·`main`·`production` 푸시에서 이미지를 만들어 GHCR에 올린다. `production`은 다른 실행이 올린 이미지를 쓰지 않고 그 푸시에서 직접 빌드한다. 만드는 조건과 태그 규칙은 [ci.md](ci.md)에 있다.

| 이미지 | 용도 |
| --- | --- |
| `ghcr.io/depromeet/checkout-server:develop` | 개발 서버용 (`develop`의 최신) |
| `ghcr.io/depromeet/checkout-server:main` | `main`의 최신. 운영에 나갈 후보 |
| `ghcr.io/depromeet/checkout-server:production` | `production`의 최신. 사람이 읽는 이름이고, 운영 서버는 이 태그로 받지 않는다(7절 "운영 배포"의 "digest로 받는 이유") |
| `ghcr.io/depromeet/checkout-server:production-<UTC 시각>-<커밋 7자리>` | 운영 서버용. `production`에 올라온 커밋마다 하나. 운영 서버는 이 태그에 digest를 붙인 값(`<이력 태그>@sha256:…`)으로 받는다(7절 "운영 배포") |

- 개발 서버용과 운영 서버용 이미지는 같은 패키지에 태그로 나뉜다. 컨테이너 안에서 `java org.springframework.boot.loader.launch.JarLauncher`로 실행하고, `app` 사용자(root 아님)로 돈다. 포트는 8080이다.
- 직접 만들 때: `./gradlew :api:bootJar && docker build -t checkout-server .`
- GHCR 패키지는 공개다. 서버에서 로그인 없이 받는다.
- 개발 서버 Compose 파일은 레포의 [deploy/compose.yaml](../deploy/compose.yaml)이다(7절). 이 이미지를 쓰는 서비스는 `app`과 `worker` 둘이고(같은 이미지, 역할 플래그만 다르다. 7절 "컨테이너와 메모리"), 태그는 서버 `.env`의 `APP_IMAGE_TAG`로 준다(개발 서버는 `develop`). 아래 명령으로 새 이미지를 받아 두 서비스만 다시 띄운다. 둘은 늘 같은 태그로 함께 바꾼다.

  ```bash
  docker compose pull app && docker compose up -d --no-deps app worker
  ```

  서비스 이미지는 `ghcr.io/depromeet/checkout-server:${APP_IMAGE_TAG}`이고, `.env`에 `APP_IMAGE_TAG`가 없으면 뜨지 않는다. `APP_IMAGE_TAG`에 브랜치 이력 태그(`<브랜치>-<UTC 시각>-<커밋 7자리>`, 예: `develop-20261120-153000-abc1234`)를 넣고 같은 명령을 실행하면 이전 버전으로 되돌린다. 운영 서버는 배포 스크립트가 `.env`의 `APP_IMAGE_TAG`를 `production` 이력 태그@digest로 바꾼다(7절 "운영 배포"). 지금은 이미지 정리가 지울 목록만 출력하고 지우지 않아 GHCR에 있는 이력 태그는 모두 쓸 수 있다. 정리를 켜도 브랜치별 최근 5개 이미지는 남는다([ci.md](ci.md) 4장 "보관"). 태그 목록은 GHCR 패키지 화면에서 본다.

## 4. 프로필

| 프로필 | 쓰는 곳 | 설정을 읽는 곳 |
| --- | --- | --- |
| `local` | 각자 PC | 레포 루트의 `.env` |
| `dev` | 개발 서버 | 서버의 `/srv/checkout/.env` (7절) |
| `prod` | 운영 서버 | 서버의 `/srv/checkout/.env`. 원본은 SSM Parameter Store `/checkout/prod/env/` (7절 "운영 인프라 (Terraform)") |

- `SPRING_PROFILES_ACTIVE`를 주지 않으면 `local`로 뜬다. 서버에서는 반드시 지정한다.
- 프로필별 설정은 `api/src/main/resources/application-{local,dev,prod}.yml`에 있다. `local`은 레포 루트 `.env`를 읽고 ElasticMQ·S3Mock 기본값을 둔다. `dev`는 운영과 같은 JSON(ECS) 로그를 쓴다. `prod`는 Swagger를 끄고 `/actuator/prometheus`와 트레이싱을 켠다. 개발 서버는 `/actuator/prometheus`를 프로필이 아니라 개발 Compose 환경변수로 연다(7절 "개발 서버 지표").
- Swagger는 로컬과 개발 서버에서만 연다. 운영은 앱에서 끄고 Caddy도 막는다(7절 "바깥에 여는 경로").

## 5. 환경변수

값은 코드·설정 파일·문서에 넣지 않는다. 로컬은 레포 루트의 `.env`(커밋 금지), 서버는 `/srv/checkout/.env`(7절)에 둔다. 개발 서버 값은 서버에서 직접 적고 서버 밖에 남기지 않는다. 운영 서버 값의 원본은 SSM Parameter Store이고, 서버 `.env`는 거기서 만든다(7절 "운영 인프라 (Terraform)"). 이름은 `.env.example`에도 같은 목록을 둔다.

"필요한 곳"은 그 값을 읽는 쪽이다. `앱`은 애플리케이션, `Compose`는 Compose 파일(로컬 `compose.yaml`, 개발 서버 `deploy/compose.yaml`, 운영 서버 `deploy/prod/compose.yaml`)이다. `서버`는 개발 서버 `.env`에 반드시 넣고, `로컬`은 로컬에서만 쓴다. `(선택)`은 기본값이 있어 비워도 된다.

| 이름 | 필요한 곳 | 용도 |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | 앱, 서버 | `dev` 또는 `prod`. 비우면 `local` |
| `APP_IMAGE_TAG` | 서버 Compose | `app` · `worker` 서비스의 이미지 태그(둘이 같은 이미지). 개발 서버는 `develop`(되돌릴 때는 이력 태그, 3절). 운영 서버는 `deploy.sh`가 넣는 `production` 이력 태그@digest(7절 "운영 배포") |
| `SITE_ADDRESS` | 서버 Compose | Caddy가 받는 호스트 이름. 이 이름으로 HTTPS 인증서를 받는다. 개발 서버는 `dev-api.check-out.dev` |
| `DB_URL` | 앱, 로컬 | JDBC URL (예: `jdbc:postgresql://localhost:5432/DB이름`). 서버는 Compose가 `DB_NAME`으로 만들어 넘기므로 `.env`에 두지 않는다 |
| `DB_USERNAME`, `DB_PASSWORD` | 앱, Compose | DB 계정. PostgreSQL 컨테이너가 처음 뜰 때 이 계정을 만든다 |
| `DB_NAME` | Compose | PostgreSQL 컨테이너가 처음 뜰 때 만들 DB. 서버 Compose는 `DB_URL`도 이 이름으로 만든다 |
| `KAKAO_CLIENT_ID`, `KAKAO_CLIENT_SECRET` | 앱, 서버 | 카카오 로그인 앱의 REST API 키와 클라이언트 시크릿. 이 둘과 `KAKAO_ALLOWED_REDIRECT_URIS` 중 하나라도 비어 있으면 `dev`·`prod`는 뜨지 않고, `local`은 경고를 남기고 떠서 로그인만 실패한다 |
| `KAKAO_ALLOWED_REDIRECT_URIS` | 앱, 서버 | 로그인 요청의 `redirectUri`로 받을 수 있는 웹 콜백 주소 목록. 쉼표로 구분한다. 카카오 콘솔에 등록한 값과 같아야 한다. 요청 값이 목록의 값과 글자 그대로 같을 때만 카카오와 교환한다 |
| `KAKAO_ADMIN_KEY` | 앱, 서버 | 카카오 앱 어드민 키. 탈퇴할 때 카카오 연결 끊기에 쓴다. 비어 있으면 연결 끊기를 건너뛰고 경고를 남기며, `dev`·`prod`는 시작할 때도 경고를 남긴다(기동은 한다) |
| `APPLE_TEAM_ID` | 앱, 서버 | 애플 개발자 팀 ID. 개발 · 운영이 같다. 애플 값 여섯과 `CREDENTIAL_ENCRYPTION_KEY` 중 하나라도 비어 있거나 읽을 수 없으면 `dev` · `prod`는 기동을 멈추고, `local`은 경고를 남기고 뜨며 애플 로그인 · 알림만 503으로 실패한다 |
| `APPLE_KEY_ID`, `APPLE_PRIVATE_KEY` | 앱, 서버 | 애플 로그인용 `.p8` 키의 Key ID와, `.p8` 파일을 base64 한 줄로 바꾼 값(`base64 < 키.p8 \| tr -d '\n'`). 환경마다 다른 키를 쓴다 |
| `APPLE_WEB_CLIENT_ID` | 앱, 서버 | 그 환경의 웹 로그인용 Services ID. 앱의 Bundle ID가 아니다. 이 값에 발급된 신원 토큰만 받는다 |
| `APPLE_APP_ID` | 앱, 서버 | 위 Services ID가 묶인 앱의 App ID(Bundle ID). 애플은 웹으로 로그인한 사용자의 서버 알림도 이 값 앞으로 보내, 이 값으로 온 알림만 받는다 |
| `APPLE_ALLOWED_REDIRECT_URIS` | 앱, 서버 | 애플 로그인 요청의 `redirectUri`로 받을 수 있는 웹 콜백 주소 목록. 쉼표로 구분한다. 애플 콘솔의 Services ID에 등록한 Return URL과 같아야 하고, 글자 그대로 같을 때만 애플과 교환한다. 애플은 `localhost`와 `http` 주소를 받지 않는다. |
| `CREDENTIAL_ENCRYPTION_KEY` | 앱, 서버 | DB에 저장하는 애플 토큰을 암호화하는 키. Base64 로 32바이트(`openssl rand -base64 32`). 환경마다 다르게 만든다. 바꾸면 저장한 토큰을 풀 수 없어, 애플 회원이 다시 로그인하기 전에 탈퇴하면 애플 연결이 끊기지 않고 남는다 |
| `JWT_SECRET` | 앱, 서버 | 액세스 토큰 서명 키(HS256). Base64 로 32바이트 이상. 비어 있으면 `dev`·`prod`는 뜨지 않고, `local`은 임시 키로 뜬다(재시작하면 토큰 무효). 바꾸면 발급한 액세스 토큰이 모두 무효가 된다 |
| `JWT_ACCESSTOKENVALIDITY` | 앱(선택) | 액세스 토큰 유효 시간(`jwt.access-token-validity`). 기본 `30m`. `24h`처럼 적는다. 개발 서버에서만 늘리려면 개발 서버 `.env`에만 넣는다. 운영 `.env`는 SSM에서 만들어 영향이 없다 |
| `AUTH_REFRESH_TOKEN_REUSE_GRACE` | 앱(선택) | 재발급으로 폐기된 리프레시 토큰이 이 시간 안에 다시 오면 동시 재발급으로 보고 새 토큰 쌍을 준다. 지나서 오면 탈취로 보고 그 토큰과 같은 로그인 묶음의 리프레시 토큰(웹이면 거기서 나온 공유 시트 세션도)을 지운다. 공유 시트 세션 발급은 같은 시간 안이면 받고, 지나면 거절만 한다. 기본 `30s` |
| `SQS_QUEUE_URL` | 앱, 서버 | 작업 큐 URL. 개발 서버는 `team1-dev-jobs`의 URL(6절). 로컬 기본값은 ElasticMQ의 `team1-jobs` |
| `SQS_REGION` | 앱, 서버 | 작업 큐 리전. 개발 서버는 `ap-southeast-2`. 로컬 기본값도 `ap-southeast-2` |
| `SQS_ENDPOINT` | 앱, 로컬 | SQS 호환 서버 주소. 있으면 그 주소에 자격 증명 없이 붙는다. 서버에서는 비운다 |
| `S3_IMAGE_BUCKET` | 앱, 서버 | 이미지 버킷 이름("이미지 저장소 (S3)"). 없으면 앱이 뜨지 않는다. 로컬 기본값은 S3Mock의 `team1-images` |
| `S3_REGION` | 앱, 서버 | 이미지 버킷 리전. 개발 서버는 `ap-southeast-2`. 로컬 기본값도 `ap-southeast-2` |
| `S3_ENDPOINT` | 앱, 로컬 | S3 호환 서버 주소. 있으면 그 주소에 가짜 키로 붙는다. 서버에서는 비운다 |
| `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY` | 앱, 서버 | SQS·S3 자격 증명. 개발 서버는 `team1-dev-app` IAM 사용자의 액세스 키(6절). Lightsail은 IAM 역할을 붙일 수 없어 환경변수로 준다. AWS SDK가 기본 순서(환경변수, 인스턴스 역할 등)로 찾는다 |
| `JOB_MAX_ATTEMPTS` | 앱(선택) | DB 시도 횟수 상한. 기본 3 |
| `JOB_VISIBILITY_TIMEOUT` | 앱(선택) | 받은 메시지의 가시성 제한 시간이자 실행 중인 작업을 멈춘 것으로 보는 시간. ISO-8601(`PT5M`). 기본 5분 |
| `JOB_RETRY_DELAY` | 앱(선택) | 재시도할 수 있는 실패 뒤 다시 실행하기까지 기다리는 시간. ISO-8601. 기본 15초. `JOB_VISIBILITY_TIMEOUT`보다 짧아야 하고, 정리 5분 안에 시도 3번이 모두 끝나게 둔다(시도 하나 최대 약 83초 × 3 + 대기 × 2 < 5분. 인스타그램 게시물은 AI 정리가 끝난 뒤 썸네일을 복사하는 시간이 더 든다. 앞선 시도가 모두 시간 초과였고 복사까지 느리면 5분을 넘겨 정리 실패가 될 수 있다) |
| `JOB_REPUBLISH_AFTER` | 앱(선택) | 이보다 오래 PENDING·QUEUED인 작업을 다시 발행한다. ISO-8601. 기본 10분 |
| `ITEM_PROCESSING_DEADLINE` | 앱(선택) | 처음 정리 · 다시 정리를 요청하고 이 시간 안에 정리 완료가 되지 않으면 정리 실패(일시적 오류)로 끝낸다. ISO-8601. 기본 5분 |
| `WORKER_ENABLED` | 앱(선택) | 작업 큐 받기 루프를 켠다. 기본 `true`. 서버에서는 `compose.yaml`이 정한다(`app`은 `false`, `worker`는 `true`). `.env`에 있어도 `compose.yaml` 값이 쓰인다 |
| `WORKER_CONCURRENCY` | 앱(선택) | 동시에 처리하는 작업 수. 링크 수집의 웹 페이지 연결 풀 크기도 이 값을 쓴다. 기본 4 |
| `SCHEDULER_ENABLED` | 앱(선택) | 예약 작업(멈춘 작업 재발행, 정리 5분 마감, 정리 전에 멈춘 저장물 이어 가기, 벡터 재생성, 만료된 리프레시 토큰 정리, 90일 지난 행동 이벤트 정리, 탈퇴 30일 지난 회원 삭제, 멈춘 채팅 답변 정리, 쓰지 않는 이미지 삭제)을 켠다. 기본 `true`. 서버에서는 `WORKER_ENABLED`와 같이 `compose.yaml`이 정한다 |
| `ANTHROPIC_API_KEY` | 앱, 서버 | 기본 LLM(Claude) API 키. `GEMINI_API_KEY`와 둘 다 있으면 Claude를 쓰고 Claude 크레딧이 소진되면 Gemini로 넘어간다. 하나만 있으면 그 벤더만 쓰고 기동 때 비어 있는 키 이름을 경고로 남긴다. 둘 다 비어 있으면 `dev`·`prod`는 뜨지 않고, `local`은 경고를 남기고 떠서 LLM 호출만 실패한다 |
| `ANTHROPIC_MODEL` | 앱(선택) | Claude 모델 이름. 기본 `claude-haiku-5-5` |
| `GEMINI_API_KEY` | 앱, 서버 | 대체 LLM(Gemini) API 키. 어느 키가 있을 때 어떤 벤더를 쓰는지는 `ANTHROPIC_API_KEY` 행과 같다 |
| `GEMINI_MODEL` | 앱(선택) | Gemini 모델 이름. 기본 `gemini-3.5-flash-lite` |
| `GEMINI_EMBEDDING_MODEL` | 앱(선택) | 저장물 · 질문 벡터를 만드는 Gemini 임베딩 모델. 기본 `gemini-embedding-2`, 768차원. 임베딩은 Gemini만 쓰므로 `GEMINI_API_KEY`가 없으면 벡터를 만들지 못해 처음 정리가 정리 실패로 끝난다. 모델을 바꾸면 저장된 벡터를 다시 만들어야 한다 |
| `LLM_TIMEOUT` | 앱(선택) | LLM 응답 타임아웃(Claude·Gemini 공통). ISO-8601. 기본 60초. `JOB_VISIBILITY_TIMEOUT`이 6절 "가시성 제한 시간"의 합보다 길게 남도록 둔다 |
| `LLM_CHAT_TIMEOUT` | 앱(선택) | 채팅 답변 LLM 응답 타임아웃. ISO-8601. 기본 12초. Claude 소진 시 Gemini 를 같은 타임아웃으로 한 번 더 부르므로, `GEMINI_QUERY_EMBEDDING_TIMEOUT` + 이 값 × 2 를 만드는 중인 답변을 실패로 끝내는 기준(30초)보다 짧게 둔다. 기본값으로 3 + 12 × 2 = 27초다 |
| `GEMINI_QUERY_EMBEDDING_TIMEOUT` | 앱(선택) | 채팅 질문 벡터의 Gemini 응답 타임아웃. ISO-8601. 기본 3초. 저장물 벡터는 `LLM_TIMEOUT`을 쓴다. 위 `LLM_CHAT_TIMEOUT`의 합 조건을 함께 지킨다 |
| `ITEM_IMAGE_ENABLED` | 앱(선택) | 이미지 올리기 · 담기 API(I-10 · I-11)를 연다. 기본 `false`(로컬은 `true`). 끄면 컨트롤러가 뜨지 않는다. 운영에서 켜는 조건은 6절 "이미지 저장소 (S3)"에 있다 |
| `ITEM_SEARCH_MIN_SIMILARITY` | 앱(선택) | 채팅 검색 기준값. 질문과의 코사인 유사도가 이 값을 넘는 저장물만 관련 저장물로 본다. 기본 `0.62`(`docs/llm-evaluation.md` 9절) |
| `LLM_MEMBER_DAILY_TOKEN_LIMIT` | 앱(선택) | 한 사용자가 하루(한국 시간 자정 기준)에 쓸 수 있는 LLM 입력·출력 토큰 합. 넘으면 호출하지 않는다. 기본 1,000,000 |
| `LLM_GLOBAL_DAILY_TOKEN_LIMIT` | 앱(선택) | 모든 사용자가 하루에 쓸 수 있는 LLM 입력·출력 토큰 합. 기본 5,000,000 |
| `TRACING_ENABLED` | 앱(선택) | 트레이싱 켜기(`true`/`false`). 기본은 끔이고 운영 프로필(`application-prod.yml`)만 켠다. 운영에서 끄려면 `false`를 `put-param.sh`로 넣는다(7절 "트레이스") |
| `TRACING_DB_ENABLED` | 앱(선택) | DB 커넥션 · 쿼리 구간만 켜고 끈다. 기본은 `TRACING_ENABLED`를 따른다. `false`면 요청 · 외부 호출 · 작업 구간은 남고 DB 구간만 빠진다 |
| `LINK_FETCH_USER_AGENT` | 앱(선택) | 링크 수집 요청에 싣는 봇 이름. `이름/버전` 형식이고 이름은 영문자·`_`·`-`만 쓴다. 형식이 틀리면 뜨지 않는다. 기본 `TeamOneLinkBot/0.1` |
| `LINK_FETCH_TIMEOUT` | 앱(선택) | 링크 하나를 수집하는 전체 시간 상한(robots.txt, 리다이렉트, 연결 대기 포함). 인스타그램 대표 이미지를 받을 때도 따로 이만큼 쓴다. ISO-8601. 기본 20초. 6절 "가시성 제한 시간"의 합이 `JOB_VISIBILITY_TIMEOUT`보다 짧게 둔다 |
| `GRAFANA_ADMIN_PASSWORD` | 운영 Compose | Grafana 관리자 비밀번호. Terraform이 SSM에 만들고, Grafana 데이터가 처음 만들어질 때만 쓰인다(7절 "운영 서버 관측") |
| `DISCORD_WEBHOOK_URL` | 운영 Compose | Grafana 경보를 보낼 디스코드 채널 웹훅 URL(SecureString). 사람이 `put-param.sh`로 넣는다. Compose가 필수로 읽어서 없으면 `write-env.sh`가 실패한다 |
| `GRAFANA_SITE_ADDRESS` | 운영 Compose | Grafana 공개 주소의 호스트 이름(`grafana.check-out.dev`, String). Caddy가 이 이름으로 인증서를 받고, Grafana 링크와 로그인 뒤 돌아올 주소가 이 이름으로 만들어진다. 아래 Grafana 로그인 값 다섯 개와 함께 사람이 `put-param.sh`로 넣고, Compose가 필수로 읽는다(7절 "운영 서버 관측" Grafana 접속) |
| `COGNITO_DOMAIN` | 운영 Compose | Grafana 로그인용 Cognito 도메인의 호스트 이름(String). Grafana에서 로그아웃할 때 Cognito 로그인을 끊는 주소에 쓴다 |
| `OAUTH2_PROXY_OIDC_ISSUER_URL` | 운영 Compose | Cognito 사용자 풀의 발급자 주소 `https://cognito-idp.ap-northeast-2.amazonaws.com/<사용자 풀 ID>`(String) |
| `OAUTH2_PROXY_CLIENT_ID` | 운영 Compose | Cognito 앱 클라이언트 ID(String) |
| `OAUTH2_PROXY_CLIENT_SECRET` | 운영 Compose | Cognito 앱 클라이언트 비밀값(SecureString) |
| `OAUTH2_PROXY_COOKIE_SECRET` | 운영 Compose | oauth2-proxy가 로그인 쿠키를 암호화하는 키(SecureString, 32바이트 무작위 값). 바꾸면 모든 로그인이 끊긴다 |
| `DEV_LOKI_PASSWORD` | 운영 Compose(선택) | 운영 Grafana가 개발 서버 Loki · Prometheus를 읽는 Basic 인증 비밀번호(SecureString). 사람이 `put-param.sh`로 넣는다. 없어도 Grafana는 뜨고 `Loki (개발)` · `Prometheus (개발)` 데이터 소스만 실패한다(7절 "개발 서버 로그" · "개발 서버 지표") |
| `LOKI_READER_IP` | 개발 서버 Compose | 개발 로그 · 지표를 읽을 수 있는 운영 서버 고정 IP. 개발 서버 Caddy가 이 IP에서 온 요청만 개발 Loki · Prometheus로 넘긴다 |
| `LOKI_READER_PASSWORD_HASH` | 개발 서버 Compose | `DEV_LOKI_PASSWORD`의 bcrypt 해시(`caddy hash-password`). `.env`에 작은따옴표로 감싸 넣는다. 감싸지 않으면 해시 안의 `$`를 Compose가 변수로 읽는다 |

기능이 추가되면 이 표에 함께 추가한다.

## 6. 작업 큐 (SQS) · 이미지 저장소 (S3)

처리 작업을 워커에 알리는 큐다. 구조는 [architecture.md](architecture.md) 8장 "비동기 처리 흐름"에 있다.

| 항목 | 값 | 이유 |
| --- | --- | --- |
| 큐 | 표준 큐 1개와 DLQ 1개, 환경마다 따로 | 순서가 필요 없다 |
| 메시지 내용 | 작업 ID만 | 사용자 데이터를 큐에 남기지 않는다 |
| 받기 | 롱 폴링 20초, 비어 있는 처리 칸 수만큼(최대 10개). 큐의 수신 대기 시간도 20초 | 동시 처리 수 상한을 지키고 빈 응답을 줄인다 |
| 가시성 제한 시간 | 링크 수집 타임아웃 × 2(인스타그램 게시물은 대표 이미지도 받는다) + LLM 타임아웃 × 2(Claude 소진 시 Gemini 재호출) + S3 올리기(시도마다 최대 10초) + 여유. 앱이 받을 때 지정하고(기본 5분), 큐 기본값도 5분 | 중단된 작업 복구를 SQS 재전송으로 한다. 처리 중에 다시 보내지 않게 처리 시간보다 길어야 한다. 재시도할 수 있는 실패는 이 시간을 기다리지 않고 재시도 대기(`JOB_RETRY_DELAY`, 기본 15초) 뒤에 다시 받는다 |
| 최대 수신 횟수 | 5회. 넘으면 DLQ로 옮긴다 | DB 재시도 상한(기본 3)보다 크게 둔다. 실패 판정은 DB의 시도 횟수로 한다. DLQ는 안전망이다 |
| 보관 기간 | 작업 큐 4일(기본), DLQ 14일(최대) | DLQ는 원인을 확인할 시간을 둔다 |
| 암호화 | SSE-SQS (SQS 관리 키) | 추가 비용이 없다 |
| 경보 | 운영만. DLQ에 메시지가 생기거나 작업 큐에서 15분 넘게 기다린 메시지가 있으면 CloudWatch 경보(7절 "운영 서버 관측") | DLQ는 원래 오지 않는 경로다. 오래 기다린 메시지는 워커가 멈췄다는 뜻이다 |
| 권한 | 앱 전용 IAM 사용자에 작업 큐의 발행·받기·삭제·재시도 대기 바꾸기(`sqs:SendMessage`, `sqs:ReceiveMessage`, `sqs:DeleteMessage`, `sqs:ChangeMessageVisibility`)만 | 앱이 쓰는 SQS API는 이 넷뿐이다. 재시도 대기 바꾸기가 거부되면 가시성 제한 시간 뒤에 다시 받는다. DLQ는 사람이 콘솔에서 본다 |

개발 환경에 만든 것은 아래와 같다. 리전은 `ap-southeast-2`다. 운영 환경의 큐(`checkout-prod-jobs`, DLQ `checkout-prod-jobs-dlq`, 서울)와 앱 IAM 사용자는 Terraform으로 만들었다(7절 "운영 인프라 (Terraform)").

| 항목 | 개발 |
| --- | --- |
| 작업 큐 | `team1-dev-jobs` |
| DLQ | `team1-dev-jobs-dlq` |
| 앱 IAM 사용자 | `team1-dev-app` (콘솔 로그인 없음) |
| 권한 정책 | 인라인 정책 `team1-dev-jobs-queue` |
| DLQ 경보 | 없음 |

- 설정의 환경변수 이름은 5절 표에 있다. 가시성 제한 시간, DB 재시도 상한, 재발행 대기 시간은 앱 기본값을 쓴다. 바꾸려면 개발 서버는 서버 `.env`에 적고, 운영 서버는 SSM(`/checkout/prod/env/<이름>`)에 넣은 뒤 `write-env.sh`로 `.env`를 다시 만든다. 운영 `.env`를 손으로 고치면 다음 `write-env.sh`에서 사라진다.
- 가시성 제한 시간은 앱이 메시지를 받을 때 직접 지정한다(`JOB_VISIBILITY_TIMEOUT`). 실행 중인 작업을 멈춘 것으로 보는 시간과 같은 값이라 둘이 어긋나지 않는다. 큐에 둔 기본값은 앱이 지정하지 않은 수신에만 쓰인다.
- 가시성 제한 시간은 위 표의 합보다 길어야 한다. 현재 기본값은 5분이다.
- 최대 수신 횟수는 DB 재시도 상한보다 커야 한다. `JOB_MAX_ATTEMPTS`를 5 이상으로 올리면 큐의 최대 수신 횟수도 함께 올린다.
- 재발행은 5분마다 돈다. 한 번에 100개까지 다룬다.
- 로컬은 `docker compose`의 ElasticMQ(큐 `team1-jobs`, `docker/elasticmq.conf`)를 쓰고, 테스트는 Testcontainers로 ElasticMQ를 띄운다.

### 이미지 저장소 (S3)

사용자 사진(`photos/`)과 인스타그램 게시물의 대표 이미지(`thumbnails/`)를 두는 버킷이다. 구조와 이유는 [architecture.md](architecture.md) 8장 "경계 인터페이스"와 10장에 있다.

| 항목 | 값 | 이유 |
| --- | --- | --- |
| 버킷 | 환경마다 하나. 운영 `checkout-prod-images-<계정 ID>`(서울, Terraform), 개발은 시드니에 콘솔로 만든다 | 개발하다 실제 사용자 사진을 건드리지 않게 한다 |
| 공개 범위 | 모든 퍼블릭 액세스 차단. 운영은 버킷 정책으로 HTTP 요청도 거절한다 | 앱이 서명한 주소로만 연다 |
| 버전 관리 | 끔 | 지운 개인 사진이 남지 않게 한다. 지운 파일은 복구할 수 없다 |
| 권한 | 앱 IAM 사용자에 `s3:PutObject`, `s3:DeleteObject`, `s3:GetObject`만. 운영은 올리기·지우기를 고정 IP에서만 허용하고, 읽기는 IP로 막지 않는다 | 서명한 주소는 앱 사용자의 권한으로 열리는데 요청은 사용자 기기에서 온다 |
| 목록 보기 | `s3:ListBucket`을 주지 않는다 | 키가 새도 무작위 파일 이름을 모르면 이미지를 읽을 수 없다 |

개발 버킷을 만드는 순서(콘솔, 시드니 `ap-southeast-2`). 서버 `.env`에 값이 없으면 앱이 뜨지 않으므로 이 값을 읽는 이미지를 배포하기 전에 끝낸다.

1. S3에서 `team1-dev-images-<계정 ID>` 버킷을 만든다. 객체 소유권은 ACL 비활성화, 모든 퍼블릭 액세스 차단은 켬, 버전 관리는 비활성화, 암호화는 SSE-S3로 둔다.
2. IAM 사용자 `team1-dev-app`에 인라인 정책 `team1-dev-images`를 더한다. 작업은 `s3:PutObject`, `s3:DeleteObject`, `s3:GetObject`, 리소스는 `arn:aws:s3:::team1-dev-images-<계정 ID>/*`다.
3. 개발 서버 `.env`에 `S3_IMAGE_BUCKET`과 `S3_REGION=ap-southeast-2`를 넣는다. `S3_ENDPOINT`는 넣지 않는다.

운영은 `prod/app` → `prod/server` 순서로 apply하고(`prod/server`가 버킷 ARN을 `prod/app`의 output에서 읽는다), 서버의 `write-env.sh`를 새 파일로 바꿔 `.env`를 다시 만든 뒤 앱을 배포한다. 거꾸로 하면 새 앱이 뜨지 않는다.

운영에서 이미지 API(`ITEM_IMAGE_ENABLED`)는 아래가 모두 끝난 뒤에 켠다.

- 이미지 저장물을 읽을 수 있는 앱(V16 이후)이 앞선 릴리스에서 이미 나갔다. 같은 릴리스에서 켜면 앱을 되돌렸을 때 옛 앱이 링크 주소가 빈 저장물을 읽지 못한다.
- API 명세(spec PR #86)가 정해졌다.
- 동의 요청(A-4)에서 약관 버전을 받는 서버(#388)가 앞선 릴리스에서 이미 나갔다. 버전을 보내는 아래 웹 · 앱보다도 먼저 나가 안정돼야 한다. 웹 · 앱이 먼저 나가거나 서버를 그 이전으로 되돌리면, 새 전문에 동의한 회원에게 동의를 다시 묻게 된다. 약관 버전을 올리는 변경과 같은 릴리스에 넣으면, 앱을 되돌렸을 때 옛 앱이 새 버전에서 철회한 회원을 동의한 회원으로 본다.
- 담은 이미지를 외부 AI로 보낸다고 적은 새 동의 전문을 보여 주고, 동의할 때 그 전문의 버전을 `versions`로 보내는 웹 · 앱이 나가 안정됐다. 버전을 올린 뒤에는 버전을 보내지 않는 옛 웹 · 앱(앱 공유 시트 포함)에서 다시 동의할 수 없어, 웹을 되돌리면 동의 화면이 계속 뜬다.
- 그 뒤에 서버가 `AI_TRANSFER` 약관 버전(`TermsType`)을 올렸다. 이미 가입한 회원도 다시 동의한다(PRD COMMON-03).

이미지 내용을 AI로 정리하는 기능보다 먼저 켜면, 메모 없이 담은 이미지는 바로 정리 완료가 되어 나중에 그 기능이 나가도 저절로 정리되지 않는다.

이미지 API를 켜면 그 서버에서 사진 한 장으로 아래를 바로 확인한다. 사진은 사용자 기기가 S3에서 직접 받아, 읽기 권한이 틀려도 서버 로그에는 아무것도 남지 않는다. 주소는 가진 사람이면 누구나 열 수 있으므로 결과에는 상태 코드만 적는다.

1. 사진을 올리고(I-10) 담은 뒤(I-11) 상세의 `originalUrl`이 200으로 열린다. 403이면 앱 IAM 사용자의 `s3:GetObject`를 본다.
2. 그 주소에서 `?` 뒤를 떼면 403이다. 열리면 버킷이 공개된 것이니 바로 API를 끄고 퍼블릭 액세스 차단을 확인한다.
3. 저장물을 지운 뒤 같은 주소가 열리지 않는다. 열리면 `이미지를 지우지 못해` 로그의 `detail`을 본다.

인스타그램 썸네일은 이미지 API가 꺼져 있어도 S3에 올리고 보여 준다. 이 기능을 그 서버에 처음 배포하면 공개 게시물 하나를 저장해 아래를 확인한다. 여기서도 결과에는 상태 코드만 적는다. 제목 없이 링크만 남으면 `miss=POST_UNREADABLE` 로그의 `detail`을 본다. `status=403` · `status=429` · `로그인 화면으로 넘겼다`면 인스타그램이 서버를 막은 것이다. `미리보기 값이 없다`는 비공개 · 지워진 게시물에도 나오므로, 브라우저에서 로그인하지 않고 열리는 다른 게시물도 그런지 본다.

1. 정리가 끝난 뒤 상세의 `thumbnailUrl`이 200으로 열린다. 값이 없으면 `썸네일을 복사하지 못해` 로그의 `detail`을, 403이면 앱 IAM 사용자의 `s3:GetObject`를 본다.
2. 그 주소에서 `?` 뒤를 떼면 403이다. 열리면 버킷이 공개된 것이니 바로 퍼블릭 액세스 차단을 확인한다.
3. 저장물을 지운 뒤 같은 주소가 열리지 않는다.

로컬은 `docker compose`의 S3Mock(버킷 `team1-images`)을 쓰고, 테스트는 Testcontainers로 S3Mock을 띄운다.

## 7. 서버 구성

아래 표는 개발 서버 구성이다. 개발 AWS 리소스는 모두 시드니(`ap-southeast-2`)에 있다. 개발 계정(무료 플랜)은 이 리전에만 리소스를 만들 수 있다. 운영은 별도 AWS 계정의 서울(`ap-northeast-2`)에 있고, 아래 "운영 인프라 (Terraform)"에 있다.

| 항목 | 개발 |
| --- | --- |
| 서버 | Lightsail `team1-dev`, Ubuntu 24.04, 2GB 메모리·2 vCPU·60GB |
| 고정 IP·주소 | Lightsail 고정 IP (실제 값은 팀 디스코드에 공유) · `dev-api.check-out.dev`. Porkbun DNS의 A 레코드가 고정 IP를 가리킨다 |
| 방화벽 | 22, 80, 443 (IPv4·IPv6) |
| 이미지 태그 (`APP_IMAGE_TAG`) | `develop` |
| 프로필 (`SPRING_PROFILES_ACTIVE`) | `dev` |
| 작업 큐·자격 증명 | 6절 |
| 예산 알림 | `team1-dev-monthly` 월 $13 (계정 전체, 크레딧 차감 전 금액) |
| 서버 설정 | Docker CE + Compose 플러그인, swap 2GB(`/swapfile`), 사용자 `deploy`(docker 그룹), `/srv/checkout`(`deploy` 소유), 비밀번호 로그인 꺼짐 |
| 배포 접속 | `deploy` 사용자로 SSH 키 접속. sudo 없이 `/srv/checkout`에 쓰고 `docker compose`를 실행한다. CI의 `deploy-dev` 잡도 이 사용자로 접속한다(아래 "자동 배포"). 공개키 등록은 사람이 한다 |
| 로그 | 앱 로그는 운영 Grafana의 대시보드 `개발` 폴더 → `개발 로그`에서 본다. 외부 API 호출 실패와 재호출 건수는 같은 폴더의 `개발 외부 API 실패 · 재호출`에서 본다. 7일 보관한다. 다른 컨테이너 로그는 서버에서 `docker compose logs`로 본다(아래 "개발 서버 로그") |
| 지표 | 컨테이너 · 서버 · JVM 지표는 운영 Grafana의 `개발` 폴더 → `개발 서버 자원`에서 본다. 7일 보관한다(아래 "개발 서버 지표") |

### AWS 계정 접근

- AWS 계정은 Builder ID 방식(팀 Gmail의 Google 로그인)으로 만들었다. 그래서 IAM 루트 사용자 MFA 화면이 없다.
- 공용 계정은 결제와 팀 관리에만 쓴다. 콘솔 작업은 각자 개인 Builder ID로 한다. 공용 계정의 AWS 설정 → 팀에서 초대받아 들어오고, 팀원은 모두 관리자 권한이다.
- MFA는 공용 계정과 개인 Builder ID에 각각 건다. 각 계정 profile의 보안 메뉴에서 등록한다.
- 앱은 콘솔 계정을 쓰지 않는다. 앱 자격 증명은 IAM 사용자(6절)의 액세스 키다.

### 운영 인프라 (Terraform)

운영 AWS 계정의 자원은 `terraform/`의 코드로 만든다. 개발 서버는 콘솔로 만들었고 Terraform으로 관리하지 않는다. 디렉터리마다 state가 따로 있어, 한 디렉터리를 잘못 apply해도 다른 디렉터리의 자원은 바뀌지 않는다.

| 디렉터리 | 만드는 것 | state |
| --- | --- | --- |
| `terraform/bootstrap` | state 버킷(버전 관리, 공개 차단, 암호화, HTTP 거부). `prevent_destroy` | 로컬 `terraform.tfstate` (커밋하지 않음) |
| `terraform/prod/account` | 월 예산 알림, CloudTrail, IAM Access Analyzer, GuardDuty, 보안 알림 메일, 계정 단위 보안 설정 | bootstrap 버킷 `prod/account/` |
| `terraform/prod/app` | 작업 큐·DLQ, 이미지 버킷 `checkout-prod-images-<계정 ID>`, 앱 환경변수(SSM Parameter Store `/checkout/prod/env/<이름>`), 작업 큐 경보(CloudWatch 경보 2개, 운영 경보 SNS 토픽 `checkout-prod-ops-alerts`, 디스코드로 보내는 Lambda `checkout-prod-alarm-to-discord`), 백업 버킷(DB 덤프 `postgres/` 30일, 로그 원본 `logs/` 90일 뒤 만료. 이전 버전은 1일 뒤 삭제 대상. S3 수명 주기 삭제는 비동기라 실제 삭제는 며칠 늦어질 수 있다) | bootstrap 버킷 `prod/app/` |
| `terraform/prod/server` | Lightsail 인스턴스(`medium_3_0`, 4GB)·고정 IP·공개 포트(80, 443), 자동 스냅샷, 주간 수동 스냅샷(EventBridge Scheduler → Step Functions), SSM 노드 역할, 앱 IAM 사용자(SQS·이미지 버킷. 이미지 읽기 말고는 고정 IP 조건), 운영 배포(GitHub OIDC 공급자, 배포 역할 `checkout-prod-deploy`, 배포 명령 문서 `checkout-prod-deploy`). 인스턴스 `prevent_destroy` | bootstrap 버킷 `prod/server/`. `prod/app`의 출력과 `prod/account`의 보안 알림 토픽을 읽는다 |

- 파일은 자원 종류마다 하나(`s3.tf`, `iam.tf` …)이고, IAM·버킷·토픽 정책은 `data.tf`에 둔다. 다른 리전 자원은 provider 별칭 대신 자원의 `region` 인자로 만든다.
- 실행은 로컬에서만 한다. CI는 Terraform을 실행하지 않고, `terraform/` 변경으로 Gradle 테스트를 돌리지 않는다([ci.md](ci.md) 2장). `terraform/` 아래 스크립트·Lambda 테스트는 문서 검사 잡이 항상 돌린다.
- 운영 계정 관리자 권한이 있는 AWS CLI 프로필(기본 이름 `checkout-prod`)과 Terraform 1.11 이상이 필요하다.
- 계정 ID·메일 주소는 디렉터리마다 `terraform.tfvars`, state 버킷 이름은 `terraform/prod/backend.hcl`에 둔다. 둘 다 커밋하지 않고, 같은 이름의 `.example` 파일을 복사해 채운다. provider는 `account_id`가 아닌 계정에 적용하지 않는다.
- state에 비밀값이 남지 않게, 액세스 키·활성화 코드처럼 만들 때 비밀값이 나오는 것은 Terraform 말고 CLI로 발급한다.
- 앱 환경변수: 비밀이 아닌 설정은 String, `JWT_SECRET`·`DB_PASSWORD`·`GRAFANA_ADMIN_PASSWORD`는 Terraform이 임시 무작위 값을 쓰기 전용 인자(`value_wo`)로 넣어 plan·state에 값이 남지 않는다. 사람이 정하는 값(카카오·애플·LLM 키, `CREDENTIAL_ENCRYPTION_KEY`, SQS 액세스 키, `KAKAO_ALLOWED_REDIRECT_URIS`, `DISCORD_WEBHOOK_URL`, Grafana 로그인 값 여섯 개)은 `terraform/scripts/put-param.sh <이름>`으로 넣는다. 값을 인자·화면에 남기지 않고, 테스트는 `terraform/scripts/test-put-param.sh`이고 CI `docs` 잡이 돌린다.

**운영 서버 접속** (`prod/server`)

- 공개 포트는 80, 443이다. 접속과 서버 명령은 SSM으로 한다. 맥에는 Session Manager 플러그인(`brew install --cask session-manager-plugin`)이 필요하다.
  - 접속: `aws ssm start-session --profile checkout-prod --region ap-northeast-2 --target <노드 ID>`. 노드 ID(`mi-…`)는 `aws ssm describe-instance-information`으로 본다. `ssm-user`로 들어간다.
  - 명령만 보낼 때: `aws ssm send-command --document-name AWS-RunShellScript`. 명령은 `sh`로 실행된다.
- 서버의 AWS CLI는 SSM 노드 역할(`checkout-prod-node`) 자격 증명을 쓴다. 이 자격 증명은 root에만 있어서 Run Command(root로 실행)에서는 바로 쓰이고, Session Manager 세션(`ssm-user`)에서는 `sudo`로 실행해야 한다.
- 노드 역할로는 앱 환경변수(`/checkout/prod/env/`) 읽기, 백업 버킷 `postgres/`(DB 덤프)·`logs/`(로그 원본)에 없는 이름으로 올리기(`aws s3api put-object --if-none-match '*'`, 덮어쓰기 불가)만 된다. 다른 경로의 파라미터 읽기는 명시적으로 거부한다(SSM 에이전트용 AWS 관리 정책이 파라미터 읽기를 넓게 허용하기 때문). 앱 SQS 키는 고정 IP에서만 쓸 수 있다. 이미지 읽기만 예외다(6절 "이미지 저장소 (S3)").
- 인스턴스를 새로 만들면(요금제 변경 등) 고정 IP 연결과 공개 포트 설정도 다시 만든다(`replace_triggered_by`). 새 인스턴스는 Lightsail 기본 포트(22 포함)로 뜨기 때문이다. 고정 IP는 따로 된 자원이라 주소는 그대로다.
- user_data는 Lightsail이 자기 스크립트를 앞에 붙여 `sh`로 실행한다. 그래서 `sh` 껍데기가 설치 스크립트(`/usr/local/sbin/checkout-bootstrap.sh`, bash)를 써서 실행한다. 설치가 중간에 멈추면 고쳐서 이 파일을 다시 실행한다.

**DB 조회**

- postgres는 서버 안(`127.0.0.1:5432`)에서만 열려 있다. 바깥에서는 SSM 포트 포워딩으로 붙는다. 22번은 열지 않아 SSH 터널은 쓰지 않는다.
- SSM 포트 포워딩: 내 터미널에서 아래 명령을 켜 둔 동안 `localhost:15432`로 붙는다.
  `aws ssm start-session --profile checkout-prod --region ap-northeast-2 --target <노드 ID> --document-name AWS-StartPortForwardingSession --parameters 'portNumber=5432,localPortNumber=15432'`
- DB 이름·사용자·비밀번호는 SSM `/checkout/prod/env/`의 `DB_NAME`·`DB_USERNAME`·`DB_PASSWORD`다. 비밀번호는 관리자가 자기 터미널에서 읽는다(`aws ssm get-parameter --name /checkout/prod/env/DB_PASSWORD --with-decryption --profile checkout-prod`). 이 계정은 앱 계정이라 쓰기가 되므로 데이터 소스의 Read-only를 켠다.

새 서버를 SSM에 등록하는 순서(서버를 새로 만들 때만):

1. `terraform/prod/server/terraform.tfvars`에 `browser_ssh_enabled = true`를 넣고, `deploy_node_id`는 지운 채로 apply한다(새 노드 ID는 등록한 뒤에 생긴다. 그동안 배포 역할은 명령을 보낼 수 없다). 22번이 Lightsail 콘솔의 브라우저 SSH(`lightsail-connect`)에만 열린다.
2. 내 터미널에서 활성화를 만든다. 코드는 1회용, 1시간 유효다. state에 남지 않게 Terraform이 아니라 CLI로 만든다.
   `aws ssm create-activation --profile checkout-prod --region ap-northeast-2 --iam-role checkout-prod-node --registration-limit 1 --default-instance-name checkout-prod --expiration-date <1시간 뒤 UTC>`
3. Lightsail 콘솔의 브라우저 SSH에서 `cloud-init status --long`이 `done`인지 보고 등록한다.
   `sudo snap stop amazon-ssm-agent` → `sudo /snap/amazon-ssm-agent/current/amazon-ssm-agent -register -code "<코드>" -id "<ID>" -region ap-northeast-2 -y` → `sudo snap start amazon-ssm-agent`
4. `aws ssm describe-instance-information`에서 Online을 확인하고, 다 쓴 활성화를 지운다(`aws ssm delete-activation`). 내 터미널에서 `aws ssm start-session`으로 실제로 들어가지는지 확인한다. 들어가지지 않으면 다음 단계로 가지 않는다(22번을 닫으면 다시 열어야 들어갈 수 있다).
5. tfvars의 `browser_ssh_enabled`를 지우고, 4번의 노드 ID를 `deploy_node_id`에 넣어 apply한다. 22번이 닫히고 배포 역할이 새 노드에 명령을 보낼 수 있게 된다. GitHub Environment `production`의 `DEPLOY_NODE_ID`도 바꾼다(아래 "운영 배포").

앱 SQS 액세스 키는 화면에 출력하지 않고 바로 SSM에 넣는다. 사용자당 키는 두 개까지라 교체할 때는 새 키를 만든 뒤 아래 순서로 옛 키를 지운다.

1. 아래 명령으로 새 키를 SSM에 넣는다.
2. 서버 `.env`를 SSM에서 다시 만들고 앱 컨테이너 둘을 다시 만든다(`docker compose up -d --force-recreate --no-deps app worker`). 발행은 `app`, 받기는 `worker`가 한다.
3. 앱의 SQS 발행(`app`)·받기(`worker`)가 되는지 확인한다.
4. 옛 키를 지운다(`aws iam delete-access-key`). `app`이나 `worker`가 옛 키로 떠 있는 동안 지우면 작업 발행이나 처리가 멈춘다.

```bash
umask 077; tmp=$(mktemp -d)
aws iam create-access-key --profile checkout-prod --user-name checkout-prod-app --output json >"$tmp/key.json"
python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["AccessKey"]["AccessKeyId"])' "$tmp/key.json" | terraform/scripts/put-param.sh AWS_ACCESS_KEY_ID
python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["AccessKey"]["SecretAccessKey"])' "$tmp/key.json" | terraform/scripts/put-param.sh AWS_SECRET_ACCESS_KEY
rm -rf "$tmp"
```

**계정 보안** (`prod/account`)

| 항목 | 설정 | 비용 (서울 단가, AWS Price List API) |
| --- | --- | --- |
| CloudTrail | 모든 리전 관리 이벤트, 로그 파일 무결성 검증. 로그 버킷은 Object Lock COMPLIANCE 90일(관리자도 지우지 못함), 365일 뒤 삭제 | 관리 이벤트 첫 사본 무료. 버킷 저장 GB당 월 $0.025, PUT 1,000건당 $0.0045 |
| IAM Access Analyzer | 외부 접근 분석(`ACCOUNT`)만, 서울 | 무료. 미사용 권한(역할·사용자당 월 $0.20)과 내부 접근(자원당 월 $9)은 켜지 않는다 |
| GuardDuty | 쓸 수 있는 모든 리전. 기본 탐지 + S3 보호. 런타임·EKS·RDS·Lambda·악성코드 검사는 끈다. Lightsail은 분석 대상이 아니다 | CloudTrail 이벤트 100만 건당 $4.60, S3 데이터 이벤트 100만 건당 $0.90. 리전마다 처음 30일 무료 |
| 보안 알림 | GuardDuty 심각도 4 이상, Access Analyzer 새 외부 접근 → 서울 SNS 메일. 다른 리전 결과는 서울 이벤트 버스로 넘긴다 | 메일 1,000건까지 무료 |
| 그 밖 | 계정 전체 S3 공개 차단, IAM 비밀번호 규칙, 서울 EBS 기본 암호화 | 무료 |

- 메일 구독은 확인 메일의 링크를 눌러야 알림이 온다.

```bash
# 처음 한 번: state 버킷
cd terraform/bootstrap
cp terraform.tfvars.example terraform.tfvars          # 값 채우기
terraform init && terraform plan -out=bootstrap.tfplan && terraform apply bootstrap.tfplan

# 운영 스택 (account 등). backend.hcl 은 prod 아래 스택이 함께 쓴다
cp ../prod/backend.hcl.example ../prod/backend.hcl    # bucket 은 bootstrap 의 output state_bucket
cd ../prod/account
cp terraform.tfvars.example terraform.tfvars          # 값 채우기
terraform init -backend-config=../backend.hcl
terraform plan -out=account.tfplan                    # 바뀌는 내용을 확인한 뒤
terraform apply account.tfplan
```

### 서버 폴더

```text
/srv/checkout/
├── compose.yaml     레포의 deploy/compose.yaml
├── Caddyfile        레포의 deploy/Caddyfile
├── observability/   레포의 deploy/observability/ (Loki·Alloy·Prometheus 설정)
├── .env             서버에서 직접 적는다. 이름은 5절 "서버"·"서버 Compose"·"개발 서버 Compose" 항목
└── postgres-data/   PostgreSQL 데이터 (바인드 마운트)
```

- 서버마다 다른 값은 `.env`로만 준다.
- `.env`에는 `DB_URL`을 두지 않는다. Compose가 `DB_NAME`으로 `jdbc:postgresql://postgres:5432/<DB_NAME>`을 만들어 앱에 넘긴다.
- Caddy가 받은 인증서는 이름 있는 볼륨(`caddy-data`)에 남는다. 개발 로그는 `loki-data`, 개발 지표는 `prometheus-data`, Alloy가 어디까지 읽었는지는 `alloy-data` 볼륨에 남는다.
- Compose 프로젝트 이름은 폴더 이름(`checkout`)을 따라, 컨테이너 이름과 볼륨 이름(`checkout_caddy-data`) 앞에 붙는다. 폴더 이름이 바뀌면 `caddy-data` 볼륨이 새로 생겨 인증서를 다시 받고, `postgres-data/`는 폴더 안의 바인드 마운트라 폴더와 함께 옮겨진다.
- 앱은 Caddy가 붙인 `X-Forwarded-Proto` · `X-Forwarded-Host`로 원래 요청 주소(https)를 안다(`server.forward-headers-strategy: native`). 읽지 않으면 Swagger 문서의 API 주소가 `http`가 되어 https로 연 Swagger 화면에서 API를 부를 수 없다. `native`는 Tomcat이 사설망 · 루프백에서 온 요청의 헤더만 믿는다. Caddy는 같은 Docker 네트워크에서 넘기고, `X-Forwarded-For` · `X-Forwarded-Proto` · `X-Forwarded-Host`는 클라이언트가 보낸 값을 버리고 다시 붙인다. 출처와 관계없이 헤더를 믿는 `framework`는 쓰지 않는다.

### 컨테이너와 메모리

| 서비스 | 이미지 | 메모리 상한 | 바깥 포트 | 비고 |
| --- | --- | --- | --- | --- |
| `app` | `ghcr.io/depromeet/checkout-server:${APP_IMAGE_TAG}` | 768MB | 없음 | API와 채팅 답변 실행기. `WORKER_ENABLED=false`, `SCHEDULER_ENABLED=false`. 힙 상한은 컨테이너 메모리의 55%(약 420MB, `JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=55`). `postgres`가 healthy가 된 뒤 뜬다 |
| `worker` | `app`과 같은 이미지·태그 | 512MB | 없음 | 작업 큐 받기와 예약 작업. `WORKER_ENABLED=true`, `SCHEDULER_ENABLED=true`. 힙 상한은 운영 worker와 같은 약 384MB(`-XX:MaxRAM=768m -XX:MaxRAMPercentage=50`). 컨테이너 상한 512MB는 그대로라 넘는 만큼 서버 swap을 쓴다. 개발에서 잰 메모리로 운영을 짐작하려는 것이다. DB 풀 6개(`SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE`), 트레이스 이름 `checkout-worker`(`SPRING_APPLICATION_NAME`). Caddy는 넘기지 않는다 |
| `postgres` | `postgres:16` | 384MB | 없음 | `max_connections=30` (app 풀 10 + worker 풀 6 + 백업·수동 접속 여유) |
| `caddy` | `caddy:2` | 없음 | 80, 443 | `SITE_ADDRESS`의 HTTPS 인증서를 자동으로 받고 `app:8080`으로 넘긴다. `/loki/api/v1/*`는 `loki:3100`, `/prometheus/api/v1/*`는 `prometheus:9090`으로 넘긴다(아래 "개발 서버 로그" · "개발 서버 지표"). `/actuator`는 `/actuator/health`만 앱으로 넘기고 나머지는 404다 |
| `loki` | `grafana/loki:3.7.11` | 192MB | 없음 | 개발 앱 로그를 7일 보관한다. 로컬 실측 약 130MB(질의 뒤) |
| `alloy` | `grafana/alloy:v1.22.0` | 160MB | 없음 | 앱 컨테이너(app · worker) 로그를 Docker API로 읽어 `loki`에 넣고, 컨테이너 · 서버 · 앱 지표를 모아 `prometheus`에 넣는다. 로그만 모을 때 로컬 실측 약 50MB. 운영은 같은 지표 수집으로 트레이스를 받기 전 104MB를 써, 지표를 더하며 128MB에서 올렸다 |
| `prometheus` | `prom/prometheus:v3.16.0` | 160MB | 없음 | 개발 지표를 7일(또는 1GB) 보관한다. Alloy가 원격 쓰기로 넣는다 |

- 상한을 모두 더하면 2,176MB로 서버 메모리(1,905MB)보다 크다. 상한은 컨테이너 하나가 넘치는 것을 막는 값이고, 모두가 상한까지 쓰지는 않는다. 개발 서버는 `memswap_limit`을 두지 않아 모자라면 swap 2GB를 쓴다. `worker`를 더한 뒤에는 `free -m`과 `docker stats --no-stream`으로 swap이 늘어나는지 본다.
- 개발 서버를 막 띄운 직후(요청·작업 없음) 사용량은 app 355MB, postgres 48MB, caddy 21MB였다.
- 모든 서비스는 `restart: unless-stopped`이고, 로그는 json-file로 20MB × 5개까지 남긴다.
- 개발 서버는 DB를 백업하지 않는다. 운영 서버 백업은 아래 "운영 서버".

### 처음 띄우기

`deploy` 사용자로 `/srv/checkout`에 `compose.yaml`, `Caddyfile`, `observability/`, `.env`를 둔 뒤 실행한다.

```bash
cd /srv/checkout
docker compose up -d
curl -fsS https://<호스트>/actuator/health        # SITE_ADDRESS의 호스트 하나. 200, {"status":"UP"}. 인증서는 Caddy가 처음 뜰 때 받는다
docker stats --no-stream                            # 메모리 확인
```

- 새 이미지 배포는 3절 명령(`docker compose pull app && docker compose up -d --no-deps app worker`)을 `/srv/checkout`에서 실행한다. `develop` 푸시에서는 CI가 실행한다(아래 "자동 배포").
- 되돌리기는 `.env`의 `APP_IMAGE_TAG`를 이력 태그(3절)로 바꾸고 같은 명령을 실행한다. 되돌린 뒤에는 원래 태그(`develop`)로 돌려놓아야 다음 배포가 최신 이미지를 받는다.
- `.env`를 고친 뒤에는 그 값을 쓰는 컨테이너를 다시 만든다. 앱 설정은 `docker compose up -d --force-recreate --no-deps app worker`, `SITE_ADDRESS`와 `LOKI_READER_*`는 `docker compose up -d --force-recreate caddy`다. 인증서는 볼륨에 남아 Caddy를 다시 만들어도 이미 받은 호스트는 다시 받지 않는다. `docker compose restart`는 `.env`를 다시 읽지 않는다.
- `docker compose down`은 쓰지 않는다. 모든 컨테이너를 멈추고 지워 DB와 HTTPS까지 끊기고, `-v`를 붙이면 인증서 볼륨이 지워져 인증서를 다시 받아야 한다.

### 자동 배포

`develop` 푸시에서 CI가 `develop` 이미지를 올린 뒤 `deploy-dev` 잡이 서버에 반영한다([ci.md](ci.md)).

1. `deploy` 사용자로 SSH 접속해 `/srv/checkout`에서 3절 명령을 실행한다.
2. 상태 확인 주소가 2분 안에 `{"status":"UP"}`을 돌려주는지 본다. 안 되면 잡이 실패한다. 자동으로 되돌리지 않는다.

- 서버가 받는 태그는 서버 `.env`의 `APP_IMAGE_TAG`다. CI는 `.env`와 `compose.yaml`을 고치지 않는다. 레포의 `deploy/` 파일을 바꾸면 서버에 사람이 복사한다.
- 파일을 복사한 뒤에는 `docker compose up -d`로 바뀐 서비스를 다시 만든다. CI는 `app` · `worker`만 다시 만들어, 새 서비스는 뜨지 않고 Caddy · Alloy는 옛 설정으로 남는다. `postgres`를 다시 만들면 DB가 잠깐 끊긴다. 설정 파일(`Caddyfile`, `observability/`)만 바뀌어 Compose가 다시 만들지 않는 서비스는 `docker compose up -d --force-recreate --no-deps caddy alloy`처럼 골라 다시 만든다.
- 새 필수 값(`${이름:?}`)을 읽는 `compose.yaml`은 서버 `.env`에 그 값을 먼저 넣은 뒤 복사한다. 거꾸로 하면 CI의 `docker compose pull`부터 보간 오류로 멈춘다.
- CI 명령이 새 서비스를 부르면(`up -d --no-deps app worker`처럼) 그 서비스가 있는 `compose.yaml`을 서버에 먼저 복사한다. 거꾸로 하면 `no such service`로 배포가 실패한다.
- CI의 상태 확인은 바깥 주소라 `app`만 본다. `worker`는 서버에서 `docker compose ps`와 `docker compose logs worker`로 본다.
- 접속 정보는 GitHub Environment `dev`에 둔다.

| 종류 | 이름 | 값 |
| --- | --- | --- |
| Secret | `DEPLOY_SSH_KEY` | 배포 전용 SSH 개인키. 공개키는 서버 `deploy` 사용자에 등록한다 |
| Variable | `DEPLOY_HOST`, `DEPLOY_USER` | 서버 고정 IP, `deploy` |
| Variable | `DEPLOY_KNOWN_HOSTS` | 서버 호스트 키 한 줄(`ssh-keyscan -t ed25519 <고정 IP>`). 다른 키면 접속하지 않는다 |
| Variable | `DEV_HEALTH_URL` | `https://dev-api.check-out.dev/actuator/health` |

### 개발 서버 로그

개발 서버 로그는 운영 Grafana(아래 "운영 서버 관측"의 Grafana 접속)의 대시보드 목록에서 `개발` 폴더 → `개발 로그`로 본다. 운영 로그는 `운영` 폴더 → `운영 로그`다. 두 화면 모두 위쪽에서 도메인을 고른 뒤 수준과 검색어(대소문자 구분 없음)로 거르고, `운영 로그`는 컨테이너도 고른다. 줄은 "도메인 · 위치 · 메시지 (예외 종류)"로 보이고, 줄을 누르면 스택 트레이스 같은 나머지 내용이 펼쳐진다. 앱은 직접 만들지 않은 예외의 메시지를 뺀 사본(`MessageRemovedException`, 메시지는 원래 클래스 이름)을 스택으로 붙이므로, 예외 종류가 이 이름이면 화면은 메시지(원래 클래스 이름)를 예외 종류로 보인다. 이 조건은 두 대시보드에 같게 있고 `test-scripts.sh`가 확인한다.

- 도메인은 core 기능 이름(chat·item·member·job·llm·metric)이다. `link`·`image`는 저장물과, `auth`는 회원과 함께 보려고 item · member에 넣는다. 그 밖의 우리 코드는 `common`, Spring 같은 라이브러리는 `기타`다. 에러 응답 줄은 에러 코드(`ITEM_…` → item, `AUTH_…` → member)로, 예외가 붙은 줄은 스택 트레이스에서 처음 나오는 우리 코드로, 나머지는 로그를 남긴 클래스의 패키지로 정한다. 연동 코드는 쓰는 기능에 넣는다(카카오·애플·JWT → member, 링크·이미지 → item, SQS·워커·예약 작업 → job, LLM 연동 → llm).
- 위치는 예외가 붙은 줄이면 그 우리 코드 줄(`클래스.메서드(파일:줄)`), 아니면 로그를 남긴 클래스다.
- 도메인은 로그에 저장된 값이 아니라 화면이 줄마다 계산한다. core에 기능 패키지를 새로 만들면 두 대시보드의 도메인 목록(`domain` 변수)에 더한다. 다른 도메인에 넣으려면 `link` · `auth`처럼 규칙에서 그 도메인으로 바꾼다. 둘 다 하지 않으면 그 기능의 로그는 도메인 `All`에서만 보인다.
- 도메인을 정하는 규칙은 두 대시보드의 질의 네 곳(대시보드마다 건수 그래프·로그 목록)에 똑같이 들어 있다. 규칙을 고치면 네 곳을 같이 고친다. 한 곳만 고치면 건수와 목록이 다르게 나뉜다.

**외부 API 실패 · 재호출**: 외부 API(Claude · Gemini · 링크 사이트 · 카카오 · 애플) 호출이 얼마나 실패하고, 그 때문에 서버가 정리 작업을 얼마나 다시 돌렸는지 센다. 서버마다 따로 있다. `운영` 폴더 → `운영 외부 API 실패 · 재호출`은 운영 `Loki`만, `개발` 폴더 → `개발 외부 API 실패 · 재호출`은 `Loki (개발)`만 읽어 두 서버 숫자가 섞이지 않는다. 고를 것 없이 기간만 바꿔 본다.

- 외부 API 재호출: 링크 정리(분석 · 임베딩) 중 외부 API가 실패하면 서버가 그 작업을 처음부터 다시 돌린다. 처음 시도까지 합쳐 `JOB_MAX_ATTEMPTS`(기본 3)번까지다. 다시 돌린 횟수를 원인(LLM 응답 없음 · 오류, LLM 호출 한도, 링크 사이트 응답 없음 · 오류, 링크 사이트 호출 한도)별로 센다. 작업 단위로 세므로 개별 HTTP 호출 수와는 다르다.
- 재호출 끝에 정리 실패: 위 원인으로 시도 횟수를 다 써서 정리 실패로 끝난 작업이다. 사용자 화면에 정리 실패로 보인다.
- 외부 API 호출 실패: Claude · Gemini · Gemini 임베딩 · 카카오 로그인(토큰 발급 · 사용자 조회) · 카카오 탈퇴(연결 끊기) · 애플 로그인(공개 키 조회 · 토큰 발급) · 애플 탈퇴(연결 끊기) 호출 실패를 서비스와 종류(호출 실패 · 호출 한도 초과 · 크레딧 소진)별로 센다. 카카오 · 애플은 서버가 다시 호출하지 않아(로그인은 사용자가 다시 한다) 재호출에는 없다. 애플 탈퇴(연결 끊기) 실패는 탈퇴가 성공으로 끝나므로 API 실패 로그 대신 따로 남긴 로그로 센다. 링크 받기 실패는 따로 로그를 남기지 않아 재호출 원인으로만 보인다. 카카오 · 애플의 인가 코드 · 신원 토큰 거절은 사용자 쪽 사정이라 넣지 않는다.
- Claude → Gemini 대체 호출: Claude 크레딧 · 지출 한도가 소진돼 Gemini 로 넘긴 횟수다.
- 외부 API와 상관없이 다시 돌리는 경우(분석 중 메모 수정 충돌 `ITEM_VERSION_CONFLICT`, 우리 코드 오류 `JOB_UNEXPECTED_ERROR`)는 세지 않는다. 같은 서버의 로그 화면(`운영 로그` · `개발 로그`)에서 찾는다.
- 성공한 호출은 로그로 남기지 않아 비율(재호출 / 전체 호출)은 보지 못하고 건수만 본다. 사용자가 누르는 다시 정리 · 다시 묻기도 세지 않는다.
- 맨 아래에 센 줄 목록이 있고, 작업 번호(`jobId`)로 같은 서버의 로그 화면(`운영 로그` · `개발 로그`)에서 앞뒤 줄을 찾는다. 이 대시보드는 로그 문구를 센다. 세는 문구는 `.claude/rules/logging.md` "경보 · 대시보드가 읽는 로그"에 있다.

- 직접 질의하려면 Explore에서 데이터 소스 `Loki (개발)`을 고른다(`Loki`는 운영 로그). 두 서버의 컨테이너 이름이 같아서 같은 질의(예: `{container=~"checkout-(app|worker)-1", level="ERROR"}`)가 양쪽에서 돈다. 개발 로그에는 모두 `env="dev"` 라벨이 붙는다.
- 운영 경보는 운영 `Loki`만 보므로 개발 서버 오류로는 울리지 않는다.

- `alloy`가 앱 컨테이너(`checkout-app-1`, `checkout-worker-1`) 로그만 Docker API로 읽어 `loki`에 넣는다. DB·Caddy 등 다른 컨테이너 로그는 모으지 않는다. 필요하면 서버에서 `docker compose logs <서비스>`로 본다.
- 라벨은 `env`(늘 `dev`), `container`, `level`, `job`(늘 `docker`)이다. 앱은 `dev` 프로필에서도 운영과 같은 JSON 한 줄(ECS)로 남긴다(`application-dev.yml`). 그래서 서버에서 `docker compose logs app worker`로 보면 JSON이다.
- 7일 보관한다. 개발 서버는 백업하지 않으므로 `loki-data` 볼륨을 지우면 그때까지의 로그가 사라진다.
- 개발 로그는 개발 서버에만 있다. 운영 Grafana가 개발 서버 Caddy의 `/loki/api/v1/*`로 읽으러 오고, 운영 서버로 들어가는 길은 없다.
- Caddy는 이 경로로 온 요청을 아래 순서로 검사한다. 그 밖의 경로는 앱으로 가므로 Loki의 다른 경로(`/ready`, `/config`, `/flush` 등)는 바깥에서 닿지 않는다.
  1. `LOKI_READER_IP`(운영 서버 고정 IP)에서 온 요청이 아니면 403이다. IP를 먼저 봐서, 다른 곳에서 온 요청에는 비밀번호 해시를 계산하지 않는다(틀린 비밀번호 한 번에 로컬 실측 약 0.8초).
  2. GET이 아니면 405다. 로그 쓰기(push)와 삭제가 여기서 막힌다. Grafana의 질의·라벨·로그 양·실시간 보기는 모두 GET이다.
  3. Basic 인증이다. 사용자는 `grafana`다. 비밀번호 원문은 운영 쪽에만 있다. SSM의 `DEV_LOKI_PASSWORD`를 `write-env.sh`가 운영 서버 `.env`로 꺼내 Grafana에 넘긴다. 개발 서버에는 bcrypt 해시(`LOKI_READER_PASSWORD_HASH`)만 둔다.
- 운영 Grafana는 `DEV_LOKI_PASSWORD`가 없어도 뜬다. 그때는 `Loki (개발)` · `Prometheus (개발)`만 401로 실패한다.
- 개발 로그는 운영 Grafana 계정이 있는 사람만 본다. Grafana 무료판에는 데이터 소스별 권한이 없어서, 개발 로그만 보게 할 수 없다.

비밀번호를 정하거나 바꿀 때는 아래를 차례로 한다. 비밀번호는 화면에 나오지 않고 해시만 나온다.

```bash
# 내 터미널(운영 계정). 레포 루트에서
openssl rand -hex 32 | tr -d '\n' | pbcopy
pbpaste | terraform/scripts/put-param.sh DEV_LOKI_PASSWORD
pbpaste | docker run --rm -i caddy:2 caddy hash-password    # 나온 해시를 개발 서버 .env 에
pbcopy </dev/null
```

1. 개발 서버 `.env`의 두 값을 넣거나 고친다. 해시는 작은따옴표로 감싼다. 운영 서버 고정 IP는 `aws lightsail get-static-ips --profile checkout-prod --region ap-northeast-2 --query 'staticIps[].ipAddress' --output text`로 본다.

   ```bash
   LOKI_READER_IP=<운영 서버 고정 IP>
   LOKI_READER_PASSWORD_HASH='<해시>'
   ```

2. 개발 서버에서 `docker compose up -d --force-recreate caddy`.
3. 운영 서버에서 `./write-env.sh` 뒤 `docker compose up -d --force-recreate grafana`(아래 "운영 서버"). Grafana는 비밀번호를 뜰 때 읽는다.

확인: 내 맥에서 `curl -s -o /dev/null -w '%{http_code}\n' https://dev-api.check-out.dev/loki/api/v1/labels`가 403(운영 IP가 아님)인지, 운영 Grafana의 Connections → Data sources → `Loki (개발)` → Save & test가 성공하는지 본다.

### 개발 서버 지표

개발 서버 지표는 운영 Grafana의 `개발` 폴더 → `개발 서버 자원`으로 본다. 부하를 줄 때 app · worker 메모리가 운영 상한 안에 드는지, 힙 밖이 얼마나 느는지 보려는 것이다.

- 패널: 컨테이너 메모리 · swap, app · worker 메모리 + swap(운영 상한 선과 함께), 컨테이너 CPU, 서버 메모리 · swap, JVM 힙(사용 · 잡아 둠 · 상한), 힙 밖 전체(추정), 힙 밖 영역(메타스페이스 · 코드 캐시 · 압축 클래스 · 다이렉트 버퍼), JVM 스레드, DB 커넥션, GC 멈춤.
- 힙 밖 전체(추정)는 컨테이너 메모리 + swap에서 잡아 둔 힙(committed)을 뺀 값이다. 스레드 스택과 그 밖의 네이티브 메모리는 JVM 지표에 없어 이 값으로만 본다.
- 판정은 app · worker의 메모리 + swap을 운영 상한(app 896MB, worker 768MB)과 견준다. 개발 worker는 상한이 512MB라 넘는 만큼 swap을 쓰지만, 힙 상한은 운영과 같다.
- `alloy`가 cAdvisor(컨테이너 메모리 · CPU), 서버 지표(node exporter), app · worker의 `/actuator/prometheus`를 15초마다 모아 `prometheus`에 원격 쓰기로 넣는다. 앱 지표는 DB 커넥션 풀, JVM 메모리(힙 · 힙 밖, 사용 · 잡아 둠 · 상한), 스레드 수, 다이렉트 버퍼, GC 멈춤만 남긴다. 운영은 힙 밖 영역과 잡아 둔 양을 버린다.
- app · worker는 `MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE=health,prometheus`(개발 Compose)로 지표를 연다. Caddy는 `/actuator` 중 `/actuator/health`만 앱으로 넘겨, 지표는 바깥에서 닿지 않는다.
- 운영 Grafana가 개발 서버 Caddy의 `/prometheus/api/v1/*`로 읽으러 온다(데이터 소스 `Prometheus (개발)`). 위 "개발 서버 로그"의 Loki 경로와 같은 순서(운영 서버 IP → GET만 → Basic 인증)와 같은 값(`LOKI_READER_IP`, `LOKI_READER_PASSWORD_HASH`, 운영의 `DEV_LOKI_PASSWORD`)을 쓴다. 새 비밀값은 없다. Caddy가 `/prometheus`를 떼고 넘긴다. 지표 쓰기(원격 쓰기)는 POST라 막힌다.
- Grafana는 Prometheus에 기본으로 POST로 묻는다. Caddy가 GET만 넘기므로 데이터 소스에 `httpMethod: GET`을 둔다.
- 직접 질의하려면 Explore에서 데이터 소스 `Prometheus (개발)`을 고른다(`Prometheus`는 운영 지표). 운영 경보는 운영 `Prometheus`만 보므로 개발 지표로는 울리지 않는다.
- 작업 처리 수는 앱이 지표로 내지 않아 이 화면에 없다. 처리 작업 실패 · 재호출은 `개발 외부 API 실패 · 재호출`과 `개발 로그`에서 본다.

확인: 내 맥에서 `curl -s -o /dev/null -w '%{http_code}\n' https://dev-api.check-out.dev/prometheus/api/v1/query?query=up`이 403(운영 IP가 아님)인지, `https://dev-api.check-out.dev/actuator/prometheus`가 404인지, 운영 Grafana의 Connections → Data sources → `Prometheus (개발)` → Save & test가 성공하는지 본다.

### 운영 서버

운영 서버(`terraform/prod/server`)의 앱·PostgreSQL·Caddy 구성은 개발 서버와 같다. 관측 도구는 개발 서버에 Alloy·Loki·Prometheus가 있고, 운영 서버에는 Tempo·Grafana까지 다섯 개와 Grafana 앞 로그인 프록시(oauth2-proxy)가 있다. 파일은 레포의 `deploy/prod/`다. 개발 서버와 다른 점은 아래와 같다.

| 항목 | 운영 |
| --- | --- |
| 서버 | Lightsail `checkout-prod`, 서울, 4GB 메모리(쓸 수 있는 메모리 3,832MB)·2 vCPU·80GB |
| 주소 | `api.check-out.dev`(API), `grafana.check-out.dev`(Grafana). Porkbun A 레코드 둘이 같은 고정 IP를 가리킨다(AAAA 레코드는 두지 않는다. 서버를 새로 만들면 IPv6 주소가 바뀐다) |
| 접속·실행 | SSM으로 접속한다(위 "운영 서버 접속"). 파일·스크립트·`docker compose`는 root로 실행한다 |
| `.env` | `write-env.sh`가 SSM Parameter Store에서 만든다(root 600). 서버에서 손으로 고치지 않는다 |
| 이미지 태그 | `production` 이력 태그@digest(`production-<UTC 시각>-<커밋 7자리>@sha256:<64자리>`). 배포·되돌리기(`deploy.sh`)가 `.env`의 `APP_IMAGE_TAG`를 바꾸고, `write-env.sh`는 이 값을 유지한다(`.env`가 없을 때만 `production`) |
| 바깥에 여는 경로 | API 주소는 우리 API(`/api/v1/*`)와 상태 확인(`/actuator/health`)만 앱으로 넘긴다. 나머지 경로(Swagger, `/actuator`의 다른 경로, 인터넷 전체를 훑는 스캐너의 경로 등)는 Caddy가 앱까지 보내지 않고 404로 끝낸다. 허용 목록은 접두어라 `/api/v1` 아래에 API를 추가할 때는 Caddyfile을 고치지 않는다. `/api/v1` 밖에 경로를 만들면 `ApiPathPrefixTest`(api)가 실패하므로, 그때 Caddyfile의 허용 목록을 같은 PR에서 고친다. `test-scripts.sh`가 Caddyfile의 허용 목록을 확인한다 |
| 로그 | 모든 컨테이너가 journald 드라이버(태그는 컨테이너 이름). 앱은 JSON 한 줄씩(ECS 형식, `application-prod.yml`). Caddy 접속 로그는 JSON이고, 상태 확인 요청은 남기지 않으며 주소의 쿼리 문자열과 요청 헤더를 지운다. 허용 목록 밖이라 막은 요청은 남기되 `"blocked":"true"`를 붙인다 |
| DB 백업 | `backup.sh`를 systemd 타이머 `checkout-backup.timer`가 매일 18:30 UTC(03:30 KST, 자동 스냅샷 30분 뒤)에 실행한다 |
| 서버 스냅샷 | 자동 스냅샷 매일 18:00 UTC(03:00 KST), 최근 7개. 인스턴스를 지우면 함께 지워져서 주간 수동 스냅샷을 따로 둔다: 매주 월요일 04:10 KST에 Scheduler가 Step Functions(`snapshots.tf`)를 실행해 `checkout-prod-weekly-<KST 날짜>`를 찍고, 새 스냅샷이 available이 된 뒤에만(2분 간격으로 45번, 90분 남짓 확인) available인 weekly 스냅샷 최신 4개를 남기고 지운다. error 상태 weekly 스냅샷도 지운다. 찍지 못하거나 새 스냅샷이 error가 되면 아무것도 지우지 않는다. 매일 04:30 KST에는 같은 상태 머신이 점검으로 돌아(`mode=check`) 만든 지 30일 넘은 weekly 스냅샷을 개수와 상관없이 지우고(백업 보관 30일. 완성 확인 없이 돌아서, 새로 찍지 못하는 상태가 30일 넘게 이어지면 마지막 것도 지워진다. 아래 "죽은 서버 조사" 4), available인 weekly 스냅샷 가운데 최근 8일 안에 찍은 것이 없으면 알린다. 스냅샷 목록이 한 페이지를 넘으면 아무것도 지우지 않고 알린다. 상태 머신 안에서 실패하면 보안 알림 메일로 온다. Scheduler가 상태 머신을 시작하지 못하면 메일이 오지 않는다. 주간 찍기가 시작되지 않은 것은 매일 점검의 8일 알림으로 잡히지만, 매일 점검 자체가 시작되지 않는 것은 잡지 못한다. 지우기는 태그 `checkout-snapshot=weekly`가 붙은 스냅샷만 할 수 있다. 확인은 `aws lightsail get-instance-snapshots`, 손으로 찍기는 `aws stepfunctions start-execution --state-machine-arn <checkout-prod-weekly-snapshot ARN> --input '{"mode":"take"}'`(같은 날 두 번이면 이름이 겹쳐 실패한다), 점검은 `{"mode":"check"}` |
| 관측 | 서버 안 Alloy·Loki·Prometheus·Tempo·Grafana. Grafana는 Cognito 로그인을 거쳐 공개 주소로 본다. 로그 원본은 `log-archive.sh`가 30분마다 S3 `logs/`에 올린다(아래 "운영 서버 관측") |

| 서비스 | 메모리 상한 | 비고 |
| --- | --- | --- |
| 호스트(OS·Docker·SSM 에이전트·스크립트) | 512MB | 4GB 서버를 막 띄운 뒤 실측 542MB, 운영 중 실측 약 350MB(커널 · containerd · dockerd · SSM 에이전트) |
| `app` | 896MB | API와 채팅 답변 실행기. 힙 상한 55%(약 490MB). 운영 실측 최대 667MB(worker와 한 프로세스일 때) |
| `worker` | 768MB(+ swap 256MB) | 작업 큐 받기와 예약 작업. 힙 상한 50%(약 384MB), DB 풀 6개. 작업이 없어도 약 500MB를 쓰고(힙 밖 메타스페이스 · 코드 캐시 · 스레드 · 네이티브 약 370MB) 천천히 늘어나, 512MB에서는 OOM으로 거듭 죽었다. 힙 상한과 힙 밖을 더해도 768MB 안에 들도록 50%로 두어, swap은 힙 밖이 늘 때만 쓰인다 |
| `postgres` | 384MB | `max_connections=30`. 운영 실측 최대 77MB(백업 중 포함, DB 9.5MB) |
| `caddy` | 128MB | |
| `alloy` | 224MB | 로컬 실측 약 90MB, 운영 실측 104MB(트레이스 받기 전). 트레이스 · 앱 지표 수집까지 한다 |
| `loki` | 192MB | 로컬 실측 약 65MB |
| `prometheus` | 192MB | 로컬 실측 약 45MB |
| `tempo` | 192MB | `GOMEMLIMIT=150MiB`. 운영 실측 최대 55MB. Drilldown용 최근 구간 모으기(`local-blocks`)와 메서드 구간을 켠 상태로 로컬 실측 약 100~160MB(Go가 메모리를 늦게 돌려줘 힙보다 크다) |
| `grafana` | 224MB | 12.4. 로컬 실측 약 120MB. 13.x는 처음 뜰 때 330MB 넘게 써서 쓰지 않는다 |
| `oauth2-proxy` | 64MB | Grafana 앞 로그인. 로컬 실측 약 10MB |
| 여유 | 56MB | |

- `worker`를 뺀 컨테이너는 swap을 쓰지 못한다(`memswap_limit` = `mem_limit`). 상한을 넘으면 그 컨테이너만 OOM으로 죽고 다시 뜬다. 서버 swap(2GB)은 호스트와 `worker`(최대 256MB)가 함께 쓴다.
- `worker`만 swap을 256MB까지 쓴다(`memswap_limit` = `mem_limit` + 256). 뒤에서 도는 작업이라 느려지는 편이 OOM으로 처리 중인 작업이 끊기는 것보다 낫다. swap은 디스크라 아래 상한 합에 넣지 않는다. swap 사용이 늘면 경보 "워커 swap 사용"이 울린다. API는 느려지면 사용자가 바로 느끼므로 `app`에는 허용하지 않는다.
- 상한의 합은 쓸 수 있는 메모리(3,832MB)와 같게 둔다. 상한을 넘겨 잡으면 몰릴 때 서버 전체가 흔들린다. `worker` 몫은 운영 실측 최대값(위 표)이 작은 `postgres`·`tempo`, 호스트 몫, 여유에서 덜어 냈다.

```text
/srv/checkout/            root 750
├── compose.yaml          deploy/prod/compose.yaml
├── Caddyfile             deploy/prod/Caddyfile
├── write-env.sh          SSM → .env
├── backup.sh             DB 덤프 → S3 postgres/
├── log-archive.sh        journald 로그 → S3 logs/
├── deploy.sh             배포·되돌리기 (아래 "운영 배포")
├── .deploy.lock          .env 를 바꾸는 일(deploy.sh, write-env.sh)을 한 번에 하나만 돌리는 잠금 파일
├── observability/        deploy/prod/observability (Alloy·Loki·Prometheus·Tempo·Grafana 설정)
├── DEPLOYED_REF          파일을 받은 커밋
├── .env                  write-env.sh 가 만듦 (root 600)
├── metrics/              백업·로그 보관의 마지막 성공 시각(Alloy 가 읽음)
├── log-archive.cursor    로그 보관이 마지막으로 올린 journald 위치
└── postgres-data/
/etc/systemd/system/checkout-backup.{service,timer}
/etc/systemd/system/checkout-log-archive.{service,timer}
```

**파일 올리기**: 서버가 레포의 커밋 하나에서 `deploy/prod/`를 받아 둔다(`install.sh`). 새 `compose.yaml`이 필수로 읽는 값(`${이름:?}`)이 지금 `.env`에 없으면 아무것도 바꾸지 않고 멈춘다. 그대로 올리면 백업을 포함한 모든 `docker compose` 명령이 실패하기 때문이다. 새 값이 생긴 배포는 값을 SSM에 넣고(Terraform apply나 `put-param.sh`) `write-env.sh` → `install.sh` 순서로 한다. `observability/`는 통째로 바꾼다. `.env`·`postgres-data/`·`metrics/`·커서는 건드리지 않고 컨테이너도 다시 띄우지 않는다. `<SHA>`는 `production`에 나간 `main` 커밋(`production` 끝 커밋의 두 번째 부모)을 써서, 운영에 나가지 않은 서버 파일이 먼저 올라가지 않게 한다. GitHub는 포크의 커밋도 이 레포 주소로 내주므로, 보내기 전에 `gh api repos/depromeet/checkout-server/compare/main...<SHA> --jq .status`가 `identical`이나 `behind`인지(main에 있는 커밋인지) 확인한다.

```bash
# 내 터미널에서. <SHA> 는 main 의 커밋 40자
aws ssm send-command --profile checkout-prod --region ap-northeast-2 --instance-ids <노드 ID> \
  --document-name AWS-RunShellScript \
  --parameters 'commands=["curl -fsSL https://raw.githubusercontent.com/depromeet/checkout-server/<SHA>/deploy/prod/install.sh | bash -s <SHA>"]'
```

**처음 띄우기** (서버에서 root로, `cd /srv/checkout`)

```bash
./write-env.sh                                   # SSM 값으로 .env. 비밀값은 출력하지 않는다(이름과 APP_IMAGE_TAG만)
docker compose up -d --no-deps postgres caddy    # 앱은 아직 띄우지 않는다
./deploy.sh '<마지막 운영 배포 값>'                # 앱은 digest로만 띄운다
docker compose up -d                             # 관측 등 나머지
curl -fsS https://api.check-out.dev/actuator/health
journalctl CONTAINER_NAME=checkout-app-1 -n 50    # 컨테이너별 로그(worker 는 checkout-worker-1)
```

- `.env`가 없는 새 서버에서는 `write-env.sh`가 `APP_IMAGE_TAG`를 `production`(태그)으로 둔다. 이 값으로 앱을 띄우지 않는다. 앱은 운영 비밀값을 받으므로, 누구나 옮길 수 있는 태그로 받지 않고 처음부터 `deploy.sh`로 digest로 띄운다(아래 "운영 배포"의 "digest로 받는 이유").
  - `caddy`는 `app`에 의존하게 묶여 있어 `--no-deps` 없이 올리면 앱이 태그로 함께 뜬다. `deploy.sh`는 caddy 컨테이너 안에서 상태를 확인하므로 caddy를 먼저 올린다.
  - 마지막 운영 배포 값은 가장 최근에 성공한 배포의 값이다. 그 배포의 `deploy.sh` 출력 "배포 완료: <값>"이나, 아래 "되돌리기"의 성공한 배포 명령 목록에서 가장 최근 것을 쓴다.
  - 운영을 처음 여는 서버라 성공한 배포가 없으면 `production` 실행을 한 번 돌리고, 그 실행의 `release-image` 잡 요약 "배포 값"을 쓴다. 이때 `deploy-prod`는 실패할 수 있지만(노드 ID·`.env`가 아직 없음), 값은 그 실행이 직접 빌드한 이미지다. 잡 요약 값을 쓰는 건 이 경우뿐이다.
  - 앱이 한 번도 뜨지 않은 새 DB는 스키마가 없어 `deploy.sh`가 덤프를 건너뛴다(덤프할 것이 없다). 스키마는 앱이 뜨면서 Flyway로 만든다.
- 새 이미지 배포와 되돌리기는 `deploy.sh`로 한다(아래 "운영 배포"). `.env`의 `APP_IMAGE_TAG`를 손으로 바꾸지 않는다.
- SSM 값을 바꾼 뒤에는 `./write-env.sh`를 다시 실행하고 그 값을 쓰는 컨테이너를 다시 만든다(앱 값이면 `docker compose up -d --force-recreate --no-deps app worker`). 예외로 `DB_PASSWORD`는 postgres가 처음 초기화할 때만 쓰이므로, 바꾸려면 DB 안에서 `ALTER ROLE`로 먼저 바꾼 뒤 SSM 값을 맞춘다.
- `write-env.sh`는 필수 값(Terraform이 만드는 값, SQS 액세스 키, `DISCORD_WEBHOOK_URL`, Grafana 로그인 값 여섯 개)이 하나라도 SSM에 없으면 `.env`를 만들지 않고 실패한다(기존 `.env`는 그대로). Compose가 `${이름:?}`로 읽는 값은 모두 여기에 든다(`test-scripts.sh`가 확인). `${이름:-}`로 없어도 되게 읽는 값(`DEV_LOKI_PASSWORD`)은 선택 목록에 두어, 없으면 이름만 알린다(`test-scripts.sh`가 확인). 새 서버에서는 사람이 정하는 필수 값을 `put-param.sh`로 먼저 넣는다. 앱이 뜨지 못할 값(카카오 앱 정보 셋, 애플 값 여섯과 `CREDENTIAL_ENCRYPTION_KEY`, LLM 키가 하나도 없음)이 비어 있으면 `.env`는 만들고 그 이름을 알린다. 이 값이 없으면 앱은 재시작을 반복한다. SSM은 빈 값을 저장할 수 없어 이름이 있으면 값도 있다.
- 관측 설정(`observability/`)이나 `compose.yaml`·`Caddyfile`을 바꾼 배포는 파일을 올린 뒤 해당 컨테이너를 다시 만든다(`docker compose up -d --force-recreate alloy grafana` 등). `deploy.sh`는 `app` · `worker`만 다시 만들므로, 다른 서비스의 `compose.yaml` 설정(메모리 상한 등)은 그 서비스를 `--no-deps`로 다시 만들어야 걸린다. `postgres`를 다시 만들면 DB가 몇 초 끊기므로 새벽에 한다. 새로 생긴 컨테이너를 보는 관측 설정(상태 검사 · 지표 수집)은 그 컨테이너가 뜬 뒤에 `alloy` · `grafana`를 다시 만든다. 먼저 만들면 대상이 없어 경보가 울린다. 새 환경변수를 읽는 설정이면 위 `install.sh` 명령 뒤에 `&& cd /srv/checkout && docker compose up -d --no-deps <서비스>`를 붙여 한 명령으로 실행한다. 파일만 바뀐 채 컨테이너가 다시 켜지면(재부팅·메모리 부족) 옛 환경변수로 새 설정을 읽어 뜨지 못한다. `Caddyfile`이면 API 사이트까지 함께 뜨지 못한다. `caddy`는 `app`에 묶여 있어 `--no-deps`를 빼면 `.env`가 바뀐 `app`까지 다시 만들어진다.

**DB 백업 확인**

```bash
systemctl list-timers checkout-backup.timer      # 다음 실행 시각
journalctl -u checkout-backup -n 20              # 결과. 성공하면 "백업 완료: postgres/<UTC 시각>.dump"
systemctl start checkout-backup                  # 손으로 한 번 실행
```

- 덤프가 하한(10KB)보다 작거나 `pg_restore`가 끝까지 읽지 못하면 올리지 않고 실패한다. 부팅 직후 실행되면 postgres가 준비될 때까지 5분까지 기다린다. 성공하면 `metrics/backup.prom`에 시각을 남기고, 26시간 넘게 성공이 없으면 Grafana 경보가 울린다. 서버는 새 이름으로만 올릴 수 있어 이미 올린 덤프를 덮어쓰거나 지울 수 없다.
- 덤프 목록은 내 터미널에서 `aws s3 ls s3://checkout-prod-backup-<계정 ID>/postgres/ --profile checkout-prod`로 본다.
- 스크립트 테스트는 `deploy/prod/test-scripts.sh`이고 CI `docs` 잡이 돌린다. 스크립트의 `CHECKOUT_DIR`, `CHECKOUT_UNIT_DIR`, `CHECKOUT_REPO`, `CHECKOUT_TARBALL`, `CHECKOUT_SKIP_SYSTEMCTL`, `CHECKOUT_ALLOW_NONROOT`, `CHECKOUT_HEALTH_TIMEOUT`은 테스트에서 경로와 실행 조건을 바꾸는 값이다. 앱 환경변수가 아니라 `.env`·`.env.example`에 두지 않고, 서버에서는 쓰지 않는다.

### 운영 배포

`main` → `production` 릴리스 PR을 머지 커밋으로 머지하면 CI가 운영 서버에 반영한다([ci.md](ci.md) 1장, 릴리스 PR은 [conventions.md](conventions.md) 4절).

1. `release-image` 잡: 머지 커밋의 두 번째 부모(`main` 커밋)가 `main`에 있고 트리가 `production`과 같은지 확인한다. 그 커밋의 `main` CI(`main` 푸시 실행, 전체 테스트)가 성공했는지 GitHub Actions API로 보고, 진행 중이면 20분까지 기다린다. 성공했으면 그 트리로 jar와 이미지를 직접 빌드해 `production`·`production-<UTC 시각>-<커밋 7자리>` 태그로 올리고, 올린 digest를 다음 잡에 넘긴다.
2. `deploy-prod` 잡(GitHub Environment `production`): OIDC로 운영 계정의 배포 역할을 받아, 배포 명령 문서 `checkout-prod-deploy`에 1번의 `<이력 태그>@<digest>`를 넣어 운영 노드에 보낸다. 명령이 끝날 때까지 기다리고 출력을 잡 로그에 남긴다.
3. 서버의 `deploy.sh <이력 태그>@<digest>`(root): 배포 잠금(다른 배포나 `write-env.sh`가 진행 중이면 바로 실패) → 배포 직전 DB 덤프(`backup.sh`, S3 `postgres/`. 스키마가 없는 새 DB는 건너뜀) → 그 digest로 `docker compose pull app`(`worker`도 같은 이미지) → `.env`의 `APP_IMAGE_TAG`를 그 값으로 → `docker compose up -d --no-deps app worker` → 서버 안(`caddy` 컨테이너 → `app:8080`, `worker:8080`)에서 둘 다 `/actuator/health`가 3분 안에 UP인지 본다. 하나라도 UP이 아니면 실패하고 어느 쪽인지 알린다.
4. `deploy-prod` 잡이 바깥 주소(`PROD_HEALTH_URL`)도 2분 안에 UP인지 본다.

- 배포는 새벽에만 한다. 서버가 한 대이고 앱 컨테이너를 바꿔 띄우므로, 새 앱이 뜨고 상태가 UP이 될 때까지(상태 확인은 최대 3분 기다림) 요청을 받지 못한다. `worker`가 내려가는 동안 처리하던 작업은 가시성 제한 시간 뒤 SQS가 다시 보낸다. 두 컨테이너가 함께 떠도 Flyway가 DB 잠금으로 마이그레이션을 한 번만 적용한다. 채팅 답변 실행기는 만들던 답변을 최대 10초 기다린 뒤, 실행 칸을 기다리던 답변을 실패(`ERROR`)로 기록한다. 앱 컨테이너의 종료 대기는 `stop_grace_period`를 두지 않아 Docker 기본 10초라, 이 기록 전에 프로세스가 내려갈 수 있다. 그렇게 남은 답변과 만들던 답변은 30초 실패 처리로 끝난다(`.claude/rules/worker.md`).
- **digest로 받는 이유**: GHCR 태그는 이 레포의 어느 브랜치 워크플로든(`packages: write`) 붙이거나 다른 이미지로 옮길 수 있다. 그래서 운영 이미지는 태그로 찾지 않는다. `production` 실행이 직접 빌드하고, 서버는 그 실행이 올린 digest로 받는다. 배포를 정한 뒤 누가 태그를 옮겨도 서버가 받는 이미지는 바뀌지 않는다. `태그@digest`로 받으면 태그는 무시되고 digest만 쓰인다. 태그는 사람이 이력을 읽고 정리(보관)에 쓰는 이름이다.
- 테스트는 다시 돌리지 않는다. 같은 트리를 `main` CI가 전체 테스트했다. jar는 같은 코드면 바이트 단위로 같다([ci.md](ci.md) 4장).
- 다시 돌린 옛 실행이 새 릴리스 위에 옛 코드를 배포하지 않게, `release-image`와 `deploy-prod`는 그 실행의 커밋이 지금 `production` 끝 커밋일 때만 진행한다. 연속으로 머지하면 앞 실행은 이 확인에서 실패하고 뒤 실행이 배포한다.
- `main` CI가 실패·취소로 끝났으면 바로 실패한다. 그 실행을 다시 돌려 성공한 뒤 `release-image`를 다시 돌리거나, `main` 끝 커밋으로 릴리스 PR을 다시 올린다.
- 덤프나 이미지 받기가 실패하면 `.env`와 컨테이너를 바꾸지 않고 멈춘다. 상태 확인이 실패하면 잡이 실패하고, 자동으로 되돌리지 않는다. `deploy.sh` 출력에 되돌릴 이전 값이 남는다.
- `.env`를 바꾼 뒤 앱 띄우기가 실패하면 `.env`만 새 값으로 남는다. 앱을 바꾼 뒤 상태 확인 중에 실패하거나 명령이 실행 제한(10분)에 걸려 멈추면 `.env`와 앱 컨테이너가 모두 확인되지 않은 새 값으로 남는다. 그때는 아래 되돌리기를 실행한다. 이 상태에서 `docker compose up -d`를 그대로 실행하면 확인되지 않은 새 이미지가 뜬다.
- 명령은 노드에 660초(전달 대기 60초 + 문서의 실행 제한 600초) 안에 전달되지 않으면 실행되지 않는다. SSM이 두 값을 더한 시간까지 전달을 시도하기 때문이다. `deploy-prod`는 그보다 긴 720초를 기다린다. 기다리다 끝나거나 잡이 실패·취소됐을 때 아직 실행되지 않은 명령(Pending·Delayed)은 `deploy-prod`가 취소한다. 노드가 늦게 다시 연결돼 옛 명령이 실행되는 일을 막는다. 이미 실행 중인 명령은 끊지 않는다. `.env` 교체와 앱 띄우기 사이에서 끊으면 앱이 멈출 수 있어서다. 실행 중인 명령은 10분 안에 스스로 끝나므로, 잡 요약에 "실행 중이라 취소하지 않았다"나 "상태를 읽지 못해 취소하지 않았다"가 남으면 SSM에서 결과를 본다(`get-command-invocation`, 아래 "되돌리기"). 상태를 읽은 뒤 취소를 보내기 전의 짧은 사이에 명령이 실행을 시작하면 실행 중인 명령이 취소될 수 있다. SSM의 취소는 "전달 전일 때만"을 지정할 수 없어 이 경우는 막지 못한다. 앞 단계가 실패·취소됐을 때만 일어나므로, 그때는 SSM 결과와 서버 `.env`·앱을 확인하고 필요하면 되돌린다.
- SSM으로 실행한 스크립트에는 `HOME`이 없어 `deploy.sh`가 `/root`로 둔다. `backup.sh`의 AWS CLI(snap)가 설정 폴더를 찾게 하기 위해서다(systemd 서비스의 `Environment=HOME=/root`와 같은 이유).
- 배포 순서는 `deploy.sh`에 있고 `install.sh`로 서버에 올린다. 명령 문서는 `deploy.sh`에 값 하나만 넘기므로, 순서를 바꿔도 Terraform을 다시 apply하지 않는다. `deploy.sh`를 바꾼 PR은 머지한 뒤 `install.sh`로 서버에 올려야 다음 배포부터 쓰인다.
- 배포 실패 알림은 GitHub의 잡 실패 알림뿐이다. 앱이 내려가 있으면 Grafana의 앱 상태 경보도 울린다.

**권한**

- GitHub에는 AWS 키가 없다. 배포 역할 `checkout-prod-deploy`는 OIDC 토큰의 `sub`가 `repo:depromeet@18240792/checkout-server@1452686604:environment:production`일 때만 받을 수 있다. 이 레포 토큰의 `sub`는 숫자 ID가 붙는 형식이다([ci.md](ci.md) 6장). Environment `production`은 `production` 브랜치에서만 쓸 수 있게 막는다.
- 역할은 운영 노드 하나에 배포 명령 문서 하나만 보내고, 그 결과를 읽거나 취소한다. 보내기는 문서와 노드로 좁혔지만 결과 읽기와 취소는 자원을 좁히지 않아 운영 계정의 다른 Run Command에도 할 수 있다. 기본 문서(`AWS-RunShellScript`)는 보낼 수 없다. 문서는 `ImageTag`를 `^production-[0-9]{8}-[0-9]{6}-[0-9a-f]{7}@sha256:[0-9a-f]{64}$`로 막고 10분 넘게 돌지 않는다. `deploy.sh`도 같은 형식을 다시 검사한다.

GitHub Environment `production` (레포 관리자가 만든다)

| 종류 | 이름 | 값 |
| --- | --- | --- |
| 배포 브랜치 | — | `production` 하나 |
| Secret | `AWS_DEPLOY_ROLE_ARN` | `terraform/prod/server`의 output `deploy_role_arn`. 계정 ID가 들어 있어 공개 실행 로그에 남지 않게 Secret으로 둔다 |
| Variable | `DEPLOY_NODE_ID` | 운영 SSM 노드 ID(`mi-…`). `terraform.tfvars`의 `deploy_node_id`와 같다 |
| Variable | `PROD_HEALTH_URL` | `https://api.check-out.dev/actuator/health` |

- 서버를 SSM에 다시 등록해 노드 ID가 바뀌면 `deploy_node_id`를 고쳐 apply하고 `DEPLOY_NODE_ID`도 바꾼다.

**되돌리기**

이전 배포 값(`<이력 태그>@<digest>`)으로 같은 명령을 보낸다. 값은 실제로 배포에 성공한 것에서 고른다. 잡 요약의 값은 그 실행이 빌드하거나 보낸 이미지라, 빌드는 성공하고 배포는 실패한 실행의 값일 수 있다. 아래에서 찾는다.

- 성공한 배포 명령 목록: `aws ssm list-commands --profile checkout-prod --region ap-northeast-2 --filters key=DocumentName,value=checkout-prod-deploy key=Status,value=Success --query 'Commands[].[RequestedDateTime,Parameters.ImageTag[0]]' --output text`. 요청 시각으로 고른다. 성공한 배포를 되돌릴 때는 가장 최근 것(지금 떠 있는 값)의 바로 앞 것을 쓴다. 배포가 실패해 확인되지 않은 값이 떠 있을 때는 이 목록에 그 값이 없으므로, 가장 최근 것(마지막 성공 값)을 쓴다. 마이그레이션은 마지막 운영 앱과만 호환되게 만들므로 그보다 앞 값은 뜨지 않을 수 있다. 서버에서 `deploy.sh`를 직접 실행한 배포는 여기에 없고, SSM은 명령 기록을 30일만 남긴다.
- 지금 배포의 `deploy.sh` 출력 "배포 완료: <값> (app · worker 상태 UP). 되돌리기: deploy.sh <이전 값>"의 `<이전 값>`. 이전 값은 서버 `.env`에서 읽은 것이라, 그 앞 배포가 상태 확인에 실패한 채 남아 있었다면 실패한 값일 수 있다. 위 목록에서 성공한 값인지 확인한다.

GHCR 화면의 태그로 digest를 찾지 않는다. 태그는 누구나 옮길 수 있다(위 "digest로 받는 이유"). 지금은 이미지 정리가 아무것도 지우지 않는다. 정리를 켜도 `production` 태그나 `production` 이력 태그가 붙은 이미지는 지우지 않는다([ci.md](ci.md) 4장 "보관"). 정리를 켠 뒤 누가 그 태그를 다른 이미지로 옮기면 원래 이미지가 정리 대상이 될 수 있다. 그때는 받기가 실패해 아무것도 바뀌지 않고 멈춘다.

```bash
# 내 터미널에서
aws ssm send-command --profile checkout-prod --region ap-northeast-2 --instance-ids <노드 ID> \
  --document-name checkout-prod-deploy --parameters 'ImageTag=production-<UTC 시각>-<커밋 7자리>@sha256:<64자리>'
aws ssm get-command-invocation --profile checkout-prod --region ap-northeast-2 --command-id <명령 ID> --instance-id <노드 ID>
```

- 이 명령도 되돌리기 직전에 DB를 덤프한다.
- 이 명령은 이미지만 되돌린다. 서버 파일(`compose.yaml` 등)을 `install.sh`로 옛 커밋에 되돌리는 것은 따로다. `worker` 서비스가 없는 `compose.yaml`로 되돌릴 때는 파일을 되돌리기 전에 `worker` 컨테이너를 지운다(`docker compose rm -sf worker`). 파일을 되돌린 뒤에는 이 명령이 서비스를 찾지 못하므로 `docker compose up -d --remove-orphans`로 지운다. 남겨 두면 `app`(플래그 기본값 켬)과 `worker` 양쪽에서 작업 큐 받기와 예약 작업이 돌고, 이후 배포에서 `worker`만 옛 이미지로 남는다.
- 배포가 서버에서 아직 도는 중이면(잡 요약 "실행 중이라 취소하지 않았다") 되돌리기는 "다른 배포가 진행 중"으로 바로 실패한다. 그 명령이 끝난 뒤(최대 10분) 다시 보낸다.
- 되돌리기는 DB를 복원하지 않는다. 앱 이미지만 바꾸고, 옛 앱은 새 마이그레이션이 적용된 스키마로 뜬다. 그래서 마이그레이션은 지금 운영에서 돌고 있는 앱(`main`이 아니라 `production`에 나간 것)이 새 스키마에서도 돌게, 호환되지 않는 변경은 넓히기 → 옮기기 → 좁히기(expand/contract)로 나눠 만든다(`.claude/rules/storage.md`). 흔히 쓰는 방식이다([Parallel Change](https://www.martinfowler.com/bliki/ParallelChange.html), [GitLab의 마이그레이션 규칙](https://docs.gitlab.com/development/database/avoiding_downtime_in_migrations)).
- 덤프로 복원하지 않는 이유: 복원하면 배포 뒤에 쌓인 데이터가 사라지고, 그 사이에 한 외부 AI 전송 동의 철회와 탈퇴가 되살아난다. 되살아난 철회와 탈퇴는 PRD(COMMON-03, COMMON-04)와 어긋난다.
- 배포 직전 덤프는 DB가 깨졌을 때 복구하는 데만 쓴다. 그때도 복원하기 전에 지금 DB에서 덤프 뒤의 철회·탈퇴(회원의 `terms_agreements`·`status`·`withdrawn_at`, 로그인 수단의 `revoked_at`)와 저장물·대화 삭제(`deleted_at`)를 뽑아 두고, 복원한 뒤 다시 반영하고 탈퇴 회원의 리프레시 토큰을 지운다. 지금 DB를 읽을 수 없으면 덤프 뒤의 철회·탈퇴를 알 수 없어, 복원한 뒤 서비스를 열기 전에 사람에게 확인한다. 덤프 뒤에 보관 기한이 지나 지운 탈퇴 회원도 되살아나지만, 탈퇴 상태와 시각이 그대로라 다음 02:30(KST) 예약 작업이 다시 지운다.
- 다음 `production` 푸시는 다시 그 커밋을 빌드해 배포한다. 되돌린 원인을 고친 커밋을 `main`에 넣고 릴리스한다.

### 운영 서버 관측

<!-- 이 제목을 바꾸면 deploy/prod/observability/grafana/provisioning/alerting/ 의 rules.yaml · user-features.yaml 의 runbook_url(#운영-서버-관측)도 함께 고친다. -->

로그·지표·트레이스는 서버 안에 모으고, Cognito 로그인을 거친 Grafana 공개 주소로 본다. 관측 데이터를 바깥으로 보내는 것은 S3 `logs/`(로그 원본 보관)와 디스코드 운영 경보 채널뿐이다(Cognito에는 로그인 정보만 가고, 개발 서버 Loki · Prometheus에는 질의만 간다). 디스코드에는 Grafana 기본 메시지(경보 이름·라벨·설명·지표 값, Grafana 링크)가 가고, 규칙의 라벨·설명에는 로그 내용이나 회원 번호를 넣지 않는다. 설정 파일은 `deploy/prod/observability/`다.

| 구성 | 하는 일 | 보관 |
| --- | --- | --- |
| Alloy | journald 로그(컨테이너는 `container`, 서버 서비스는 `unit` 라벨), 서버 지표(node exporter), 컨테이너 지표(cAdvisor), 상태 검사(서버 안 `app:8080` · `worker:8080`, 바깥 주소 `https://api.check-out.dev`), `metrics/*.prom`, 앱 지표(서버 안 `app:8080` · `worker:8080`의 `/actuator/prometheus`에서 DB 커넥션 풀 · JVM 힙만)를 모은다. 앱 로그(`checkout-app-1`, `checkout-worker-1`)는 `log.level`을 `level` 라벨로 꺼낸다. 앱이 보낸 트레이스를 서버 안에서만 받아(OTLP HTTP 4318, 바깥 포트 없음) Tempo로 넘긴다 | 없음 |
| Loki | 로그 검색 | 15일 |
| Prometheus | 지표 | 15일(2GB 넘으면 오래된 것부터 지움) |
| Tempo | 트레이스(요청 하나가 거친 DB 쿼리 · 외부 호출 · 작업 처리, 아래 "트레이스") | 15일 |
| Grafana | 대시보드와 경보. 대시보드는 `운영` 폴더(골든 시그널 네 개와 서버 상태를 보는 "운영 서버 한눈에", 컨테이너·도메인·수준·검색어로 거르는 "운영 로그", "운영 외부 API 실패 · 재호출")와 `개발` 폴더("개발 로그", "개발 외부 API 실패 · 재호출", "개발 서버 자원", 위 "개발 서버 로그" · "개발 서버 지표")로 나뉜다. 데이터 소스·대시보드·경보 규칙·받을 곳(디스코드)·알림 정책은 파일로 두고 화면에서 고칠 수 없다 | |
| oauth2-proxy | Grafana 앞 로그인. Cognito 로그인을 통과한 요청만 Grafana로 넘긴다(아래 "Grafana 접속") | 없음 |
| `log-archive.sh` | 30분마다 journald 로그를 S3 `logs/<UTC 날짜>/<UTC 시각>.jsonl.gz`로 올린다. 올리기가 성공한 뒤에만 커서를 옮겨, 실패한 구간은 다음 실행이 다시 올린다 | 90일(PRD COMMON-07 이용 기록 90일) |

**운영 서버 한눈에**: 맨 위에 API 요청의 골든 시그널 네 개를 숫자(위 기간 합계 · 지금 값)와 그래프로 둔다. 서버 상태 · 백업 · 컨테이너 · 로그 패널은 아래 "서버 · 백업 · 로그 상세" 줄을 펼쳐 본다.

| 신호 | 보는 값 | 데이터 |
| --- | --- | --- |
| 지연 | 응답 시간 p50 · p95 · p99. 숫자 칸은 p95(1초 노랑, 3초 빨강) | Caddy 접속 로그의 `duration` |
| 트래픽 | 요청 수, 그래프는 상태 2xx · 3xx · 4xx · 5xx 별 | Caddy 접속 로그 |
| 에러 | 5xx 비율과 건수(1건 노랑, 1% 빨강). 4xx 는 요청 쪽 사정이라 넣지 않는다 | Caddy 접속 로그의 `status` |
| 포화 | DB 커넥션 풀(쓰는 커넥션 / 풀 크기), JVM 힙, 앱 메모리(컨테이너 상한 `mem_limit` 대비). 셋 다 app · worker 중 높은 쪽. 서버 CPU · 메모리, 그래프에는 디스크와 커넥션을 기다리는 요청 수도(70% 노랑, 85% 빨강) | Prometheus(앱 지표 · cAdvisor · node exporter) |

- 지연 · 트래픽 · 에러는 사용자가 받은 응답 그대로를 Caddy 접속 로그(`{container="checkout-caddy-1"}`, 문구 `handled request`)로 센다. Grafana 주소로 온 요청과 Caddy 가 막은 요청(`blocked` 필드가 `true`, 위 "바깥에 여는 경로")은 뺀다. 상태 확인(`/actuator/health`)은 Caddy 가 접속 로그에 남기지 않는다.
- Caddyfile 의 접속 로그 형식(`status` · `duration` · `request.host` · `blocked` 필드, `wrap json`)을 바꾸면 이 네 패널의 질의도 고친다.

**Grafana 접속**: `https://grafana.check-out.dev`. Caddy → oauth2-proxy → Grafana 순서로 간다. oauth2-proxy가 Cognito 로그인(이메일·비밀번호·OTP 앱)을 통과한 요청만 Grafana로 넘기고, Grafana는 oauth2-proxy가 붙인 이메일 헤더(`X-Forwarded-Email`)로 사람을 알아본다.

- Grafana는 oauth2-proxy 주소(`grafana-auth` 망의 `10.250.0.3`)에서 온 이메일 헤더만 믿는다. 다른 컨테이너나 포트 포워딩으로 이 헤더를 보내면 401이다. oauth2-proxy는 클라이언트가 보낸 같은 이름의 헤더를 지우고 붙이고, X-Forwarded-*는 Caddy 주소(`10.250.0.2`)에서 온 것만 믿는다. 세 주소는 `compose.yaml`에 고정돼 있고 `test-scripts.sh`가 서로 맞는지 확인한다.
- 처음 들어온 사람은 Viewer로 자동 가입된다. 관리자가 Administration → Users and access → Users에서 역할을 올린다.
- oauth2-proxy는 Cognito 토큰(1시간)을 30분마다 새로 받아 로그인을 잇는다. 다시 로그인하는 주기는 Cognito 갱신 토큰 유효 기간(5일)이다(oauth2-proxy 쿠키는 7일). Grafana에서 로그아웃하면 브라우저가 Cognito 로그아웃 → oauth2-proxy 로그아웃(`/oauth2/sign_out`)으로 옮겨 가며 둘 다 끊는다. 중간에 탭을 닫는 등으로 끊기면 그 브라우저에는 로그인이 남는다. 그때는 Grafana에 다시 들어가 로그아웃한다.
- 사람 추가: Cognito 콘솔 Users → Create user(초대 메일, 임시 비밀번호 생성, 이메일은 확인됨으로 표시. 확인되지 않은 이메일은 oauth2-proxy가 거절한다). 그 사람이 Grafana 주소에서 임시 비밀번호로 로그인해 새 비밀번호를 정하고 OTP 앱을 등록한다. 들어온 뒤 관리자가 Grafana에서 역할을 정한다.
- 사람 빼기: Cognito와 Grafana(Administration → Users and access → Users)에서 모두 지운다. 바로 끊어야 하면 `OAUTH2_PROXY_COOKIE_SECRET`을 `put-param.sh`로 바꾸고 `write-env.sh` → `docker compose up -d --force-recreate oauth2-proxy`(모든 로그인이 끊긴다).

Cognito는 콘솔에서 만든다. 사람 2명이 쓰고 한 번 만들면 거의 바뀌지 않아 Terraform에 두지 않는다(앱 클라이언트 비밀값도 state에 남지 않는다). 다시 만들 때는 아래대로 만들고, 새 값을 `put-param.sh`로 넣는다.

| 항목 | 설정 |
| --- | --- |
| 사용자 풀 | 서울. 요금제 Essentials(첫 로그인 때 OTP 앱 등록 화면을 띄우는 managed login이 Essentials 이상에만 있다. 월 10,000명까지 무료). 로그인 식별자 이메일. 자가 가입 끔(관리자만 사용자를 만든다) |
| MFA | 필수(Require MFA), Authenticator apps(OTP 앱)만 |
| 앱 클라이언트 | Traditional web application(클라이언트 비밀값 있음). Authorization code grant, scope `openid`·`email`. Allowed callback URLs `https://grafana.check-out.dev/oauth2/callback`, Allowed sign out URLs `https://grafana.check-out.dev/oauth2/sign_out`. 토큰 유효 기간 ID·액세스 60분, 갱신 5일 |
| 도메인 | Cognito 접두사 도메인, Branding version은 managed login |

**Grafana 비상 접속**: Cognito나 oauth2-proxy가 안 될 때는 SSM 포트 포워딩으로 서버의 `127.0.0.1:3000`에 붙어 관리자 계정(`admin`)으로 로그인한다. 팀원 그룹도 포트 포워딩 권한이 있다.

```bash
# 내 터미널에서. 켜 둔 동안 http://localhost:3000
aws ssm start-session --profile checkout-prod --region ap-northeast-2 --target <노드 ID> \
  --document-name AWS-StartPortForwardingSession --parameters 'portNumber=3000,localPortNumber=3000'
```

- 관리자 비밀번호는 관리자만 자기 터미널에서 읽는다(`aws ssm get-parameter --name /checkout/prod/env/GRAFANA_ADMIN_PASSWORD --with-decryption --profile checkout-prod`).
- 관리자 비밀번호는 Grafana 데이터가 처음 만들어질 때만 쓰인다. 그 뒤에 SSM 값을 바꿔도 Grafana 비밀번호는 바뀌지 않는다.

**경보**: 서버 상태 규칙은 `observability/grafana/provisioning/alerting/rules.yaml`, 사용자 기능 규칙은 같은 폴더의 `user-features.yaml`에 있다.

| 경보 | 조건 |
| --- | --- |
| 디스크 70%·85% | 루트 디스크 사용률, 10분·5분 이어질 때 |
| 메모리 90% | 서버 메모리 사용률, 10분 이어질 때 |
| swap 사용 | 서버 swap 256MB 초과, 10분 이어질 때. "워커 swap 사용"이 함께 울리지 않았으면 호스트 쪽을 본다(`worker` 말고는 swap을 못 쓴다) |
| 워커 swap 사용 | `worker` 컨테이너의 swap 사용이 10분 사이 1MB 넘게 늘어난 상태가 5분 이어질 때(메모리 상한 768MB를 넘음). swap으로 밀려난 페이지는 메모리가 남아도 바로 돌아오지 않아, 쓰는 양이 아니라 늘어난 양을 본다 |
| 메모리 부족으로 프로세스가 죽음 | 커널 OOM 횟수(`node_vmstat_oom_kill`)가 10분 안에 늘어남. 컨테이너 상한 초과도 여기 잡힌다. 어느 컨테이너인지는 대시보드와 `docker compose ps`로 본다 |
| 지표 수집 멈춤 | Alloy가 서버 지표를 보내지 않음(다른 경보도 울리지 않을 수 있다) |
| 앱 컨테이너 지표 없음 | cAdvisor가 앱 컨테이너(`checkout-app-1`, `checkout-worker-1`) 중 하나라도 메모리 지표를 10분 넘게 내지 않음. 컨테이너가 죽어도 울리므로 상태 검사 실패와 함께 올 수 있다 |
| 앱 상태 검사 실패 | 서버 안 `app:8080/actuator/health`가 2분 넘게 200이 아님 |
| 워커 상태 검사 실패 | 서버 안 `worker:8080/actuator/health`가 2분 넘게 200이 아님. 새 저장물 정리와 예약 작업(재발행 · 정리 5분 마감)이 멈춘다 |
| 바깥 주소 상태 검사 실패 | `https://api.check-out.dev/actuator/health`가 2분 넘게 200이 아님. 앱은 정상인데 이것만 울리면 Caddy·인증서·DNS |
| 앱 에러 로그 급증 | 5분 동안 앱(app · worker) ERROR 로그 10건 초과. 트레이스 전송 실패(로거 `io.opentelemetry.exporter.*`)는 로그에는 남고 여기서는 세지 않는다(Alloy 멈춤은 "지표 수집 멈춤"이 알린다) |
| DB 백업 | 26시간 넘게 성공 없음(`metrics/backup.prom`). 성공 기록이 아직 한 번도 없어도 울린다 |
| 로그 S3 보관 | 1시간 넘게 성공 없음(`metrics/log_archive.prom`). 새 로그가 없어 올리지 않은 실행도 성공으로 친다. 성공 기록이 아직 한 번도 없어도 울린다 |
| 작업이 실패로 끝남 | 5분 안에 앱 로그 `작업 실패로 끝낸다` 또는 `정리 5분 마감으로 끝낸다` 1건 이상. 사용자 쪽에서 끝난 코드(`ITEM_DELETED`, `LINK_NOT_FOUND`, `LINK_BLOCKED`, `RECLASSIFY_WITHDRAWN`, `RETRY_WITHDRAWN`, `MEMO_CLASSIFY_NO_RESULT`)와 `LLM_LIMIT_EXCEEDED`는 뺀다 |
| Claude 크레딧·지출 한도 소진 | 5분 안에 앱 로그 `Claude 크레딧·지출 한도 소진` 1건 이상 |
| 하루 전체 토큰 상한 도달 | 5분 안에 앱 로그 `하루 전체 토큰 상한에 걸렸다` 1건 이상 |
| 탈퇴 회원 삭제가 밀림 | 5분 안에 앱 로그 `보관 기한이 3일 지난 탈퇴 회원을 지우지 못했다` 또는 `탈퇴 회원 목록을 읽지 못해 아무도 지우지 못했다` 1건 이상. 삭제는 하루 한 번(02:30 KST)이라 그때만 울리고, 못 지우면 다음 날 다시 울린다. 삭제 작업이 아예 돌지 않으면 울리지 않는다(워커가 죽은 것은 "워커 상태 검사 실패"가 알린다) |

- 관측을 처음 띄운 뒤에는 `systemctl start checkout-backup checkout-log-archive`로 한 번씩 실행해 성공 기록을 남긴다. 기록이 없으면 백업·로그 보관 경보가 바로 울린다.
- 경보는 디스코드 운영 경보 채널로 온다(`provisioning/alerting/contact-points.yaml`, 웹훅 URL은 `DISCORD_WEBHOOK_URL`). 처음 울리면 30초 모아 보내고, 계속 울리면 4시간마다 다시 보내고, 풀리면 풀렸다고 보낸다. 웹훅을 바꾸려면 디스코드 채널 설정 → 연동 → 웹후크에서 새로 만들고 `put-param.sh DISCORD_WEBHOOK_URL` → `write-env.sh` → `docker compose up -d --force-recreate grafana` → Grafana Alerting → Contact points → 디스코드 View → Test로 시험 메시지가 채널에 오는지 본다. 값이 틀려도 Grafana는 그대로 뜨고 보내기만 실패하므로 이 확인을 빼지 않는다. 보안·예산·스냅샷 알림은 메일(SNS)로 따로 온다.
- 서버가 통째로 죽으면 Grafana도 함께 죽는다. 이때는 Lightsail 상태 검사 경보(`checkout-prod-status-check`, 메일)가 알린다. Terraform에 리소스가 없어 CLI로 만들었다(`aws lightsail get-alarms --profile checkout-prod --region ap-northeast-2`로 확인).

**서버 밖 경보(CloudWatch)**: 서버가 죽어도 울리게 작업 큐 경보는 CloudWatch에 둔다(`terraform/prod/app/cloudwatch.tf`, 토픽 `sns.tf`, Lambda `lambda.tf`). 경보 → SNS `checkout-prod-ops-alerts` → Lambda `checkout-prod-alarm-to-discord` → 디스코드 운영 경보 채널로 간다. 회복(OK)도 보낸다. Lambda는 Grafana와 같은 웹훅 주소(`/checkout/prod/env/DISCORD_WEBHOOK_URL`)를 부를 때마다 읽는다. Terraform은 이 값을 읽지 않는다.

| 경보 | 조건 |
| --- | --- |
| `checkout-prod-jobs-oldest-age` | 작업 큐에서 가장 오래 기다린 메시지가 15분 넘음(5분 최댓값) |
| `checkout-prod-jobs-dlq-messages` | DLQ 메시지 1개 이상(5분 최댓값) |

- 디스코드에 오지 않으면 Lambda 로그를 본다: `aws logs tail /aws/lambda/checkout-prod-alarm-to-discord --since 1h --profile checkout-prod --region ap-northeast-2`. 웹훅 주소를 바꾸면 `put-param.sh`로 넣기만 하면 된다(Lambda는 다시 만들지 않아도 된다).
- 처음 apply는 `DISCORD_WEBHOOK_URL`을 `put-param.sh`로 넣은 뒤에 한다. 파라미터가 없으면 Lambda가 실패하고, SNS가 몇 번 다시 시도한 뒤 경보를 버린다. 경보는 ALARM에 머무는 동안 다시 보내지 않는다.
- 시험: `aws cloudwatch set-alarm-state --alarm-name <경보> --state-value ALARM --state-reason "시험" --profile checkout-prod --region ap-northeast-2`. 다음 평가(5분 안)에 실제 지표로 OK로 돌아온다.

**경보별 대응**

| 경보 | 대응 |
| --- | --- |
| 작업이 실패로 끝남 | 대시보드 `운영 로그`에서 검색어 `작업 실패로 끝낸다`, `정리 5분 마감으로 끝낸다`로 하나씩 코드를 본다. `LLM_UNAVAILABLE`·`LLM_RATE_LIMITED`면 LLM 키·벤더 상태를, `LINK_UNAVAILABLE`·`LINK_RATE_LIMITED`면 링크 수집을, `JOB_UNEXPECTED_ERROR`면 같은 `jobId`·`attempt`의 ERROR 줄 `예상하지 못한 예외로 작업이 실패했다`를 펼쳐 스택을 본다. 예외 메시지는 빼고 남기지만 줄 끝 예외 종류에는 잡힌 예외의 원래 이름이 보이고(위 "개발 서버 로그"의 `MessageRemovedException` 설명), 스택은 가장 안쪽 원인부터 적힌다(`stacktrace.root: first`). `정리 5분 마감으로 끝낸다`면 정리가 5분 안에 끝나지 않은 것이다. `stage`(`WAITING` 큐 대기, `ANALYZING` 수집·분석, `EMBEDDING` 벡터, `NO_JOB` 작업 없이 정리 중에 남음)로 어디서 늦었는지 보고, 같은 시각의 작업 큐 대기(`checkout-prod-jobs-oldest-age`)와 LLM 응답 시간을 본다. `WAITING`이면 수준과 상관없이 `SQS 호출이 실패했다` 줄이 있는지도 본다(정해 둔 권한 · 인증 · 설정 오류만 ERROR 이고 나머지는 WARN 이다). 발행이 막히면 큐가 비어 큐 대기 경보는 울리지 않는다. ERROR 면 아래 "앱 에러 로그 급증"대로 하고, WARN 이면 `vendorCode` · `cause`로 원인을 본다. 사용자는 저장물 상세에서 다시 정리할 수 있다(원문 접근 제한이면 할 수 없고, 정리 한도로 실패했으면 다음 날부터) |
| 앱 에러 로그 급증 | 대시보드 `운영 로그`에서 수준 ERROR로 어떤 줄이 쌓였는지 본다. `SQS 호출이 실패했다`면 SQS 권한 · 인증 · 설정 오류다. `vendorCode`를 보고 앱 SQS 키 · IP 조건을 확인한다: 키 오류(`InvalidClientTokenId`, `SignatureDoesNotMatch` 등)면 7절 "운영 인프라 (Terraform)"의 앱 SQS 액세스 키 교체 순서를 따르고, `AccessDenied`면 앱 SQS IAM 사용자의 정책과 고정 IP 조건(`terraform/prod/server/data.tf`의 `aws:SourceIp`)이 서버의 고정 IP와 같은지 보고, 큐 주소 오류(`InvalidAddress`, `AWS.SimpleQueueService.NonExistentQueue`)면 `SQS_QUEUE_URL`과 `SQS_REGION`을 본다. `vendorCode` 없이 `cause`만 있으면 앱이 SQS 키를 찾지 못한 것이므로 컨테이너에 `AWS_ACCESS_KEY_ID` · `AWS_SECRET_ACCESS_KEY`가 들어갔는지 본다(값은 출력하지 않는다). 고치기 전까지 새 저장물은 정리되지 않고 5분 뒤 정리 실패가 되어, "작업이 실패로 끝남" 경보도 함께 온다. 그 밖의 줄은 스택으로 원인을 찾는다 |
| Claude 크레딧·지출 한도 소진 | Anthropic 콘솔에서 크레딧을 충전하거나 지출 한도를 올린다. 그동안 Gemini 키가 있으면 Gemini로 넘어가고(비용이 Gemini로 나간다), 없으면 새 정리·채팅이 모두 실패한다 |
| 하루 전체 토큰 상한 도달 | 한국 시간 자정까지 모든 사용자의 새 정리·채팅이 막힌다. 비정상 사용(한 사람이 몰아 씀)인지 `llm_usage`를 회원별로 합쳐 본다. 정상 사용이 늘어난 것이면 상한(`LLM_GLOBAL_DAILY_TOKEN_LIMIT`, 기본 500만)을 올리는 것을 팀과 정한다 |
| 탈퇴 회원 삭제가 밀림 | `운영 로그`에서 검색어 `보관 기한이 3일 지난 탈퇴 회원을 지우지 못했다`, `탈퇴 회원 목록을 읽지 못해 아무도 지우지 못했다`로 줄을 찾아 펼치고, 스택으로 어느 데이터를 지우거나 읽다 실패했는지 본다. 목록을 읽지 못한 것이 그날만의 DB 오류였으면 다음 날 저절로 지워진다. 원인을 고쳐 배포하면 다음 02:30(KST)에 처음부터 다시 지운다. DB에서 손으로 지우지 않는다. 일부만 지우고 회원 행을 먼저 없애면 남은 데이터가 대상에서 빠진다 |
| 앱 컨테이너 지표 없음 | 앱 · 워커 상태 검사 실패도 울렸으면 그 컨테이너부터 본다. 둘 다 떠 있는데 이것만 울리면 cAdvisor가 컨테이너를 등록하지 못한 것이다. 대시보드 "컨테이너 메모리"에서 빠진 쪽을 본다. `docker compose logs alloy`에서 `containerd.sock` 오류를 찾고, 서버의 `stat -c %i /run/containerd/containerd.sock`과 `docker compose exec -T alloy stat -c %i /run/containerd/containerd.sock`이 같은지 본다. 다르면 `docker compose up -d --force-recreate alloy`로 다시 만든다. Alloy는 containerd 소켓을 폴더(`/run/containerd`)로 연결해 containerd가 다시 시작해도 새 소켓을 보므로, 이 숫자가 다르면 compose 연결부터 확인한다 |
| 워커 swap 사용 | 대시보드 "컨테이너 메모리"에서 `checkout-worker-1`(메모리)과 `checkout-worker-1 swap`이 작업이 몰린 동안만 올랐는지, 작업이 없어도 계속 오르는지 본다. 몰린 동안만이면 작업이 끝난 뒤 swap이 더 늘지 않는지 지켜본다(밀려난 페이지는 바로 돌아오지 않아 줄지 않을 수 있다). 계속 오르면 swap(256MB)까지 차서 OOM으로 죽기 전에 새벽에 `docker compose up -d --force-recreate --no-deps worker`로 다시 띄우고(설정이 그대로면 `--force-recreate` 없이는 다시 만들지 않는다), 상한이나 힙(`JAVA_TOOL_OPTIONS`)을 다시 정한다 |
| 워커 상태 검사 실패 | `docker compose ps`로 `worker`가 재시작을 반복하는지 보고, `journalctl CONTAINER_NAME=checkout-worker-1 -n 100`이나 `운영 로그`(컨테이너 worker)에서 기동 오류를 본다. 메모리 부족이면 "메모리 부족으로 프로세스가 죽음"도 함께 온다. 컨테이너만 멈췄으면 `docker compose up -d --no-deps worker`로 띄운다(이미지 태그는 `.env` 그대로라 app과 같다) |
| `checkout-prod-jobs-oldest-age` | `worker`가 떠 있는지(`docker compose ps`), 워커 로그(컨테이너 `checkout-worker-1`)에 SQS 받기 오류가 있는지 본다. ERROR 줄 `SQS 호출이 실패했다`가 있으면 SQS 권한 · 인증 · 설정 오류이므로 위 "앱 에러 로그 급증"대로 앱 SQS 키 · IP 조건 · 큐 주소를 확인한다 |
| `checkout-prod-jobs-dlq-messages` | 앱이 작업 메시지를 받은 뒤 지우지 못하고 5번 넘게 다시 받았다. 콘솔에서 DLQ 메시지를 열어 작업 번호를 보고 DB의 `processing_job` 상태를 확인한다. 원인을 고친 뒤 메시지는 지운다(작업은 DB 기준으로 다시 발행된다) |

**로그 찾기**

```bash
# 서버에서. 최근 로그
journalctl CONTAINER_NAME=checkout-app-1 --since "-1h"      # worker 는 checkout-worker-1
journalctl -u checkout-log-archive -n 20         # 로그 보관 결과. 성공하면 "로그 보관 완료: logs/..."
# 15일보다 오래된 로그는 S3 원본에서. 내 터미널에서
aws s3 ls s3://checkout-prod-backup-<계정 ID>/logs/2026/12/08/ --profile checkout-prod
aws s3 cp s3://checkout-prod-backup-<계정 ID>/logs/<날짜>/<파일> - --profile checkout-prod | gunzip | grep -E 'checkout-(app|worker)-1'
```

- Grafana 대시보드 `운영 로그`에서 컨테이너(기본 app · worker)·도메인·수준·검색어로 찾는다. 처리 작업 · 예약 작업 로그는 worker, API · 채팅 답변 · 작업 발행 로그는 app에서 나온다. 직접 질의하려면 Explore에서 Loki로 `{container=~"checkout-(app|worker)-1", level="ERROR"}`처럼 찾고, 앱 로그 본문은 JSON이라 `| json`으로 필드를 꺼낸다.
- 팀원 그룹은 `logs/`를 받아 볼 수 있다.

**앱 지표**

운영 앱은 `application-prod.yml`로 `/actuator/prometheus`를 연다. 개발 서버는 개발 Compose 환경변수로 열고, 남기는 지표가 더 많다(위 "개발 서버 지표"). 운영은 서버 안 Alloy가 30초마다 `app:8080`(`job="app"`)과 `worker:8080`(`job="worker"`)에서 읽고, DB 커넥션 풀(`hikaricp_connections*`)과 JVM 힙(`jvm_memory_*_bytes`의 `area="heap"`)만 Prometheus에 남긴다(시계열 약 24개). 풀 크기와 힙 상한이 달라 `job`으로 갈라 본다. 나머지(요청 · 쿼리 시간 등)는 Caddy 로그와 트레이스로 보고, 모두 남기면 Prometheus 메모리를 많이 써서 버린다. Caddy는 `/actuator` 중 상태 확인(`/actuator/health`)만 바깥으로 넘기고 나머지는 404로 막는다(위 "바깥에 여는 경로", `test-scripts.sh`가 확인). 앱 보안 설정은 이 경로를 토큰 없이 받는다.

**트레이스**

운영 앱만 켠다(`application-prod.yml`). 개발 서버와 로컬은 끈다. 요청을 모두 남긴다(표본 비율 1.0). 앱은 Alloy 주소(`alloy:4318`)만 알고, Alloy가 Tempo로 넘긴다.

- API별로 보기: 왼쪽 메뉴 Drilldown → Traces. 구간 이름(API)별 요청 수 · 에러 · 걸린 시간 그래프가 나오고, Traces 탭에서 트레이스 목록을, 오른쪽 위 Trace ID 칸에서 `traceId`로 바로 연다. Tempo가 최근 구간을 따로 모아(`local-blocks`) 그리고, 지난 시간대는 저장된 트레이스 블록에서 그린다. 모은 구간을 저장소에 한 번 더 쓰지 않는다(`flush_to_storage: false`). 에러 그래프는 구간 상태가 에러인 것만 세므로 예외 처리기가 응답으로 바꾼 500은 빠진다. 필터 `status`(응답 코드)로 찾는다.
- 보기: Explore에서 앱 로그 원본 줄(`{container=~"checkout-(app|worker)-1"}`)을 펼치면 `traceId` 옆 "트레이스 보기"로 그 요청의 트레이스가 열린다. `운영 로그` 대시보드는 줄을 `도메인 · 위치 · 메시지`로 다시 써서 이 버튼이 없다. 줄을 펼쳐 `traceId` 값을 복사하고, Explore에서 데이터 소스 `Tempo`를 골라 그 값을 넣으면 열린다. 트레이스에서 구간을 고르면 "Logs for this span"으로 같은 `traceId`의 앱 로그를 본다. 직접 찾으려면 Explore에서 데이터 소스 `Tempo`를 고르고 Search에서 이름(`http post /api/v1/items` 등)이나 걸린 시간으로 찾는다.
- 남는 구간: 요청(경로는 `{id}` 같은 틀로), DB 커넥션 · 쿼리(쿼리 문장만, 파라미터 값은 남지 않는다), LLM · 임베딩 호출, 작업 처리(`job.process`, 작업 번호 `job.id`), 메서드(`ItemService.summary`처럼 `클래스.메서드`). 채팅 답변의 DB · 임베딩 · LLM 구간은 질문 요청 아래에 붙는다. 분석 · 임베딩 작업은 작업마다 따로 트레이스가 되고, 저장 요청의 트레이스와는 잇지 않는다. 작업 번호(`job.id`)로 찾는다. 작업 트레이스의 서비스 이름은 `checkout-worker`, API · 채팅 답변은 `checkout-server`다.
- 메서드 구간: core 서비스와 infra 경계 구현(저장소 · LLM 등)의 public 메서드를 다른 빈에서 부를 때마다 생기고, 그 메서드의 쿼리 · 외부 호출이 아래에 붙는다(`api`의 `MethodTracingConfig`). 같은 클래스 안에서 부른 메서드, `@Bean`으로 만든 닫힌 클래스(링크 수집기 등)는 구간이 없다. 목록 항목마다 불리는 계산 빈(`GuavaRegistrableDomains`)은 요청 하나에 구간이 백 개 넘게 생겨 뺀다. 메서드가 예외를 던지면 응답이 4xx여도 그 메서드 구간은 에러로 표시된다.
- 구간으로 남기지 않는 호출: 링크 수집(주소가 사용자 링크다. 분석 작업 안에서 LLM 호출 앞의 빈 시간으로 보인다), 카카오 · 애플 로그인.
- 남기지 않는 구간: 상태 확인 · 지표 수집 요청(`/actuator`), 예약 작업 전부(멈춘 답변 정리 · 작업 다시 발행 · 정리 5분 마감 · 정리 전에 멈춘 저장물 이어 가기 · 벡터 재생성 · 만료된 리프레시 토큰 정리 · 90일 지난 행동 이벤트 정리 · 탈퇴 30일 지난 회원 삭제 · 쓰지 않는 이미지 삭제), 요청 · 작업 밖에서 돈 쿼리 · 메서드(워커 받기 루프, 기동). 트레이스 목록이 이것들로 차지 않게 한다(`api`의 `TracingConfig`).
- 예외는 종류(`exception.type`)만 남는다. 예외 메시지 · 스택에는 외부 응답 본문이나 쿼리 값이 섞일 수 있어 Alloy가 Tempo로 넘기기 전에 지운다(`config.alloy`의 `scrub`). 스택은 같은 `traceId`의 앱 로그에서 본다.
- 끄기: 트레이싱 때문에 앱이 느려지거나 메모리가 모자라면 아래처럼 끈다. DB 구간만 끄려면 이름을 `TRACING_DB_ENABLED`로 바꾼다. 다시 켜려면 같은 순서로 `true`를 넣는다. 앱 컨테이너(app · worker)를 다시 만들므로 수 초 동안 API와 작업 처리가 멈춘다.

```bash
# 내 터미널에서. 레포 루트
printf false | terraform/scripts/put-param.sh TRACING_ENABLED
# 서버에서 (root, cd /srv/checkout)
./write-env.sh && docker compose up -d --force-recreate --no-deps app worker
```

**죽은 서버 조사**

1. `aws ssm start-session`으로 들어가지는지 본다. 들어가지면 `docker compose ps`, `journalctl -b -1 -p warning`(재부팅 전 로그), `free -m`, `df -h`를 본다.
2. 컨테이너만 문제면 `docker compose up -d`로 다시 띄운다(`down`은 쓰지 않는다).
3. 세션이 안 되면 Lightsail 콘솔에서 재부팅(`aws lightsail reboot-instance`)하고, 켜지지 않으면 최근 스냅샷으로 새 인스턴스를 만든다.
4. 인스턴스를 잃어 바로 살리지 못하면 스냅샷 점검 스케줄을 끈다. `terraform/prod/server`에서 `terraform apply -var snapshot_check_enabled=false -target=aws_scheduler_schedule.snapshot_check`로 이 스케줄만 바꾼다(전체 apply는 없는 인스턴스를 새로 만들려 한다). CLI `update-schedule`은 설정 전체를 다시 넣어야 하고, 나중에 apply하면 되켜지므로 쓰지 않는다. 끄지 않으면 만든 지 30일 넘은 주간 스냅샷이 매일 지워져, 새로 찍지 못하는 동안 마지막 것까지 사라진다. 살린 뒤 변수를 빼고 다시 apply해 켠다.

## 8. 로컬 실행

```bash
cp .env.example .env        # 처음 한 번. 비밀번호 칸을 채운다
docker compose up -d        # PostgreSQL, 작업 큐(ElasticMQ), 이미지 저장소(S3Mock)
./gradlew :api:bootRun      # 앱 (local 프로필)
```

PostgreSQL 데이터는 Docker 볼륨에 남는다. 처음부터 다시 만들려면 `docker compose down -v`.
