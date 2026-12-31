# 서버 아키텍처

| 항목 | 내용 |
| --- | --- |
| 범위 | 배포 구성, 모듈·패키지 구조, 도메인 모델, 확장 지점, 공통 규약 |
| 범위 밖 | 에이전트 작업 규칙([.claude/rules/](../.claude/rules/)), 테스트 전략([testing.md](testing.md)), 브랜치·커밋 규칙([conventions.md](conventions.md)), 빌드·배포([deployment.md](deployment.md)) |

> 이 문서는 서버의 지금 구조다. 기능의 원본은 PRD(`.spec/PRD.md`)이고, 서버가 맡는 범위는 [plan/scope.md](plan/scope.md)에 있다.
> 결정과 이유는 [10. 결정 기록](#10-결정-기록)에 모았다.

---

## 1. 전제와 제약

- **서비스**: 저장만 하고 다시 쓰지 않는 정보를 "저장 → 다시 꺼내기 → 재사용"하게 만든다.
- **방향**: 사용자가 저장한 링크로 관심사를 해석하고, 목적이 생기면 내 저장물에서 찾아 묶어 준다. 입력은 링크로 받는다. 이미지를 담는 API(I-10 · I-11, I-7의 `IMAGE`)는 만들어 두고 설정으로 꺼 놓았다(7장 "이미지 저장물").
- **인력**: 서버 2명, 퇴근 후 작업.
- **규모**: 이후 확장을 전제로 한다.
- **비용**: 서버·LLM 비용을 팀이 직접 부담한다. 서버는 최소 사양으로 시작한다.
- **핵심 지표**: 방문(주간 재방문율). 지표와 이벤트는 [metrics.md](metrics.md)에 있다.
- **스택**: JDK 25, Kotlin 2.3, Spring Boot 4.1(Spring MVC, 가상 스레드), Gradle 9, PostgreSQL 16, Amazon SQS(작업 큐), Swagger(springdoc). 정확한 버전은 `gradle/libs.versions.toml`과 Gradle wrapper 설정이 원본이다.

## 2. 설계 원칙

1. **이미지 하나로 시작하고, 나눌 수 있게 만든다.** 실행 파일(이미지)은 하나지만 코드는 모듈로 나눠, 배포 단위나 DB 기술이 늘어날 때 모듈 추가로 대응한다. 서버에서는 같은 이미지를 역할 플래그로 나눠 컨테이너 둘(app · worker)로 띄운다.
2. **바뀔 수 있는 기술은 경계 뒤에.** LLM 벤더, 작업 큐, 링크 수집, 소셜 로그인처럼 바뀔 수 있는 부분은 경계 인터페이스 뒤에 둔다.
3. **개인정보 최소 수집.** 서버는 필요한 것만 받고 남긴다. 링크 본문은 분석에만 쓰고 저장하지 않는다. 작업 큐 메시지에는 작업 ID만 싣는다.
4. **비밀값은 환경변수로만.** 키·비밀번호·접속 문자열 실제값은 코드·설정·문서·커밋 어디에도 넣지 않는다. 저장소에는 `.env.example`(이름만)만 둔다.
5. **LLM 비용 통제.** 팀 공용 키를 쓰므로 모든 LLM 호출은 사용량 상한 검사를 거친다. 예상 비용은 서버보다 LLM 쪽이 크다.

## 3. 만든 범위와 범위 밖

범위 밖은 PRD 5절(이번 범위에서 뺀 것)을 따른다.

| 영역 | 만든 것 | 범위 밖 |
| --- | --- | --- |
| 저장물 | 링크 · 이미지, 사용자 메모, 썸네일(대표 이미지 주소. 인스타그램 게시물만 파일을 복사), 요약·카테고리·주제어, 처리 상태, 확인 상태, 북마크, 본 횟수(쌓기만 함). 삭제는 소프트 딜리트 | 다른 링크의 썸네일 복사, 컬렉션 목록 검색 |
| 가져오기 | 링크 단건 저장, 이미 담은 링크 확인, 링크 여러 개 한 번에 담기, 이미지 한 장 · 여러 장 담기(기본은 꺼짐) | 이미지 AI 정리, 동영상 파일 저장 |
| 분석 | 처리 작업 + SQS + 워커, 재시도, LLM 상한. 링크 본문·메타데이터 수집, 텍스트 LLM 분석, 임베딩 | 수집 범위와 수준은 PRD 4-1 데이터 표를 따른다 |
| 꺼내기 | 인사이트(대시보드 · 컬렉션), 채팅 검색, 열람 로그 | — |
| 예약 작업 | 멈춘 작업 회수·남은 작업 재발행, 차례를 기다리는 작업 발행, 정리 5분 마감, 정리 전에 멈춘 저장물 이어 가기, 벡터 재생성, 만료된 리프레시 토큰 정리, 90일 지난 행동 이벤트 정리, 탈퇴 30일 지난 회원 삭제, 멈춘 채팅 답변 실패 처리, 쓰지 않는 이미지 삭제 | — |
| 인증 | 카카오 로그인, 애플 로그인, JWT 액세스·리프레시 토큰(응답 본문 전달, 리프레시 로테이션), "현재 사용자" 추상화 | — |
| 탈퇴 | 카카오 · 애플 연결 끊기, 로그인 수단 · 리프레시 토큰 정리. 회원 데이터는 30일 보관한 뒤 예약 작업이 지운다(PRD COMMON-04) | — |

## 4. 배포 구성

- **이미지 하나, 컨테이너 둘**: 산출물은 컨테이너 이미지 1개다(`api`가 실행 모듈이고 `worker`를 포함한다). 개발 · 운영 서버는 이 이미지를 컨테이너 둘로 띄운다. `app`은 API와 채팅 답변 실행기, `worker`는 작업 큐 받기와 예약 작업을 맡는다. 가져오기 작업이 몰리거나 워커 쪽이 메모리를 넘겨도 API가 함께 느려지거나 죽지 않게 하려는 것이다. 두 컨테이너는 늘 같은 이미지 태그로 함께 바꾼다([deployment.md](deployment.md) 7절).
- **역할 켜고 끄기**: 워커와 스케줄러는 설정 플래그(`WORKER_ENABLED`, `SCHEDULER_ENABLED`)로 켜고 끈다. 서버에서는 `compose.yaml`이 `app`은 둘 다 끄고 `worker`는 둘 다 켠다. 로컬은 기본값(둘 다 켬)으로 한 프로세스에서 모두 돈다. `worker`도 같은 실행 클래스로 떠서 API 컨트롤러가 함께 올라오지만, 바깥 포트가 없고 Caddy가 넘기지 않아 상태 확인 · 지표에만 쓴다.
  - 예외: 채팅 답변 실행기(`worker/chat/ExecutorChatAnswerRunner`)는 플래그와 상관없이 켠다. 질문을 받은 프로세스가 커밋 뒤 바로 답변을 만들어야 해서다(작업 큐를 거치지 않는다). 서버가 재시작해 만드는 중이던 답변이 사라지면 30초 실패 처리(예약 작업과 채팅 화면 읽기)가 `FAILED`로 끝낸다.
- **환경**: `local`(각자 PC, Docker Compose) / `dev`(개발 서버) / `prod`(운영 서버). 운영 서버는 별도 AWS 계정의 서울 Lightsail 한 대(4GB)이고, 구성은 개발 서버와 같다(앱·PostgreSQL·Caddy Compose). 운영 AWS 자원은 Terraform(`terraform/`)으로 관리한다([deployment.md](deployment.md) 7절).
- **개발 서버**: AWS Lightsail 서버 한 대(2GB)에 앱·PostgreSQL·Caddy(HTTPS) 컨테이너를 Docker Compose로 띄운다. 구성은 [deployment.md](deployment.md) 7절에 있다.
- **도메인**: 웹과 API를 `check-out.dev`(Porkbun, DNS도 Porkbun) 한 도메인 아래에 둔다. API는 서브도메인이고, 웹은 루트 도메인이나 서브도메인이다. 개발 서버 API는 `dev-api.check-out.dev`다. 개발 웹은 `dev.check-out.dev`다. 운영 API는 `api.check-out.dev`, 운영 웹은 루트 도메인 `check-out.dev`다.
- **운영 배포**: `production` 브랜치에 올라온 것만 운영에 나간다. `main`에서 검사를 통과한 트리를 `production` 푸시에서 빌드하고, 서버는 그 digest로 받는다. 배포 직전에 DB를 덤프한다. GitHub에는 AWS 키를 두지 않고 OIDC로 배포 명령 하나만 보낼 수 있는 역할을 받는다([deployment.md](deployment.md) 7절 "운영 배포").
- **배포 중 끊김 허용**: 무중단 배포는 하지 않는다. 배포로 중단된 처리 작업은 가시성 제한 시간 뒤 SQS가 다시 보낸다(8장).
- **DB 위치**: 개발 서버는 PostgreSQL을 앱과 같은 서버에 컨테이너로 띄운다. 관리형 DB는 서버 한 대 분의 비용이 더 든다.
- **DB 백업**: 운영 서버는 하루 한 번 덤프를 S3 백업 버킷에 30일 보관하고, Lightsail 자동 스냅샷(최근 7개)과 인스턴스를 지워도 남는 주간 수동 스냅샷(최근 4개. 주간 정리는 새 스냅샷이 다 만들어진 뒤에만 하고, 이와 따로 매일 30일 넘은 것을 지운다)을 함께 둔다. 서버는 새 이름으로만 올릴 수 있어 이미 올린 덤프를 지울 수 없다. 개발 서버는 백업하지 않는다([deployment.md](deployment.md) 7절 "운영 서버").
- **관측**: 운영 서버는 로그·지표·트레이스를 서버 안에서 모아(Alloy) Loki·Prometheus·Tempo에 15일(Prometheus는 2GB를 넘으면 더 일찍 지움) 두고 Grafana로 본다. 앱 지표(DB 커넥션 풀 · JVM 힙)와 트레이스는 운영 앱만 남기고(트레이스는 OpenTelemetry), 요청 하나가 거친 DB 쿼리 · LLM 호출을 한 트레이스로 본다. 채팅 답변은 질문 요청의 트레이스에 붙고, 작업 큐의 작업은 작업마다 따로 트레이스가 된다. Grafana는 공개 주소(`grafana.check-out.dev`)에 두고, 앞의 로그인 프록시(oauth2-proxy)가 Cognito 로그인(MFA 필수)을 통과한 요청만 넘긴다. 포트 포워딩 없이 휴대폰과 경보 링크로 바로 보기 위해서다. 개발 서버 로그도 이 Grafana에서 본다. 대시보드는 운영·개발 폴더로 나뉘고, 폴더마다 도메인(chat·item·member 등)·수준·검색어로 거르는 로그 화면이 있다. 개발 서버는 앱 로그만 서버 안 Loki에 7일 두고, 운영 Grafana가 개발 서버로 읽으러 간다. 외부 관측 서비스는 쓰지 않는다. 로그 원본은 30분마다 S3 백업 버킷 `logs/`에 90일 보관한다(PRD COMMON-07 이용 기록 90일). 서버 밖에는 서버가 통째로 죽을 때의 Lightsail 상태 검사 경보와 작업 큐(SQS) CloudWatch 경보만 둔다([deployment.md](deployment.md) 7절 "운영 서버 관측").
- **작업 큐**: SQS 표준 큐와 DLQ를 환경마다 따로 둔다. 설정값은 [deployment.md](deployment.md)에 둔다.
- **서버가 2대 이상이 될 때**: 예약 작업은 `worker` 컨테이너 하나에서만 돈다. `worker`를 둘 이상 띄우거나 서버가 2대 이상이 되면 예약 작업이 중복 실행되므로 잠금 장치가 필요하다. 워커는 처리 작업의 실행을 조건부 UPDATE로 잡으므로 같은 메시지를 여러 인스턴스가 받아도 한 번만 처리한다.

## 5. 모듈 구조

```mermaid
flowchart TB
    api["api<br/>컨트롤러 · 설정 · 실행 클래스"]
    worker["worker<br/>작업 큐 수신 · 스케줄러 · 채팅 답변 실행기"]
    core["core<br/>도메인 모델 · 서비스 · 경계 인터페이스"]
    infra["infra<br/>DB 구현 · 외부 연동 구현"]

    api --> core
    worker --> core
    infra --> core
    api -. 실행 시 조립 .-> infra
    api -. 실행 시 조립 .-> worker
```

| 모듈 | 역할 | 의존 가능 대상 | 쓸 수 있는 기술 |
| --- | --- | --- | --- |
| `core` | 도메인 모델, 서비스, 경계 인터페이스 | 없음 | Spring은 `@Service`, `@Transactional`까지. JPA, 웹, HTTP 클라이언트, LLM SDK 금지 |
| `infra` | 경계 인터페이스의 구현. DB(`storage`), 외부 연동(`external`), 토큰 서명·검증(`security`)을 패키지로 나눈다 | `core` | JPA, PostgreSQL 드라이버, Flyway, HTTP 클라이언트(Spring `RestClient`, Apache HttpClient 5), HTML 파서(jsoup), robots.txt 파서(crawler-commons), 공용 접미사 목록(Guava, 등록 도메인 계산만), AWS SDK(SQS), Spring Security JOSE(JWT). LLM은 SDK 없이 HTTP로 부른다 |
| `api` | 요청으로 시작하는 진입점(컨트롤러)과 설정. 실행 모듈 | `core` (코드에서), `infra`·`worker` (실행 시 조립만) | Spring MVC, Bean Validation, Spring Security Resource Server, springdoc, actuator, Micrometer(Prometheus) · OpenTelemetry 트레이싱 |
| `worker` | 요청 스레드 밖에서 도는 진입점(작업 큐 수신, 스케줄러, 채팅 답변 실행기) | `core` | Spring 스케줄링, Micrometer Observation(트레이스 전파) |

- 화살표는 전부 `core`를 향한다. `core`의 서비스는 자기 안의 경계 인터페이스만 알고, 구현이 어떤 기술인지 모른다.
- `api`는 `infra`·`worker`를 Gradle `runtimeOnly`로 의존한다. 컨트롤러에서 JPA 엔티티나 LLM 클라이언트를 직접 쓰면 컴파일되지 않는다.
- 실행 파일은 `api` 하나이고 `worker`를 포함한다. 서버에서는 이 실행 파일을 역할 플래그만 달리해 `app` · `worker` 컨테이너 둘로 띄운다(4장). 로컬은 한 프로세스에서 모두 돈다.
- SQS 수신 루프는 `worker`에 두고 `core`의 `JobQueue`로 메시지를 받는다. SQS 클라이언트는 `infra`의 구현만 쓴다.

**모듈 경계마다 컴파일러가 막아 주는 것**

| 경계 | 막는 것 |
| --- | --- |
| `core` ↔ `infra` | 서비스가 DB 기술, LLM SDK, HTTP 클라이언트를 직접 쓰는 것 |
| `api`·`worker` ↔ `infra` | 진입점이 서비스를 건너뛰고 구현을 직접 쓰는 것 |
| `api` ↔ `worker` | 컨트롤러와 워커가 서로의 코드를 부르는 것. 공유할 로직은 `core`의 서비스에 둔다 |

`infra` 안에서 저장소 구현과 외부 연동 구현이 서로를 부르는 것과, `core` 안에서 기능이 서로를 참조하는 방향은 컴파일러가 막지 못한다. 아키텍처 테스트가 막는다(6장).

**확장할 때 하는 일**

| 생기는 일 | 하는 일 | 기존 코드 변경 |
| --- | --- | --- |
| DB 기술 추가 (캐시, 검색 등) | `infra`의 `storage`에 기술 패키지 추가 | `core`에 인터페이스 추가 |
| 워커·스케줄러를 서버 여러 대로 늘림 | 예약 작업 중복 실행 잠금을 둔다(4장 "서버가 2대 이상이 될 때"). 컨테이너는 지금처럼 역할 플래그로 나눈다 | 워커 코드는 이미 `worker`에 있어 그대로 |
| 작업 큐 서비스 교체 | `infra`의 `external`에 구현 추가 | `JobQueue` 구현체 교체 |
| 입력 방식 추가 (이미지 등) | `infra`에 분석기·저장소 구현, `api`에 입력 컨트롤러 | `core`에 경계 인터페이스 추가 |

## 6. 패키지 구조

기본 패키지는 `com.depromeet.checkout`이다. 각 모듈 안에서는 기능 단위로 먼저 나눈다.

```
core        com.depromeet.checkout.core
├── item/               저장물
│   ├── SavedItem.kt, Category.kt …        도메인 모델 (프레임워크 어노테이션 없음)
│   ├── SavedItemRepository.kt             경계 인터페이스
│   ├── ItemService.kt                     가져오기(저장 · 이미 담은 링크 확인 · 한 번에 담기와 진행 상황 · 정리 상태 목록 · 확인 · 다시 정리 · 남은 한도) · 컬렉션 · 저장물 상세 · 메모 · 카테고리 고르기 · 재분류 · 이미지 올리기와 담기 · 쓰지 않는 이미지 삭제 · 확인/북마크/삭제 · 원문 열기/조회 기록 · 다시 동의 이어 가기(resumePendingItems) · 정리 5분 마감 · 정리 전에 멈춘 저장물 이어 가기 · 벡터 재생성 · 채팅이 묻는 저장물 상태와 요약(memberState, summaries) 서비스
│   ├── ItemSearchService.kt               채팅 검색(searchRelated). 채팅 답변이 부른다
│   ├── ItemWriteService.kt                저장물(링크 · 이미지)과 첫 정리 작업, 메모와 임베딩 · 메모 자동 분류 작업, 재분류 작업, 다시 정리 작업을 함께 만들고, 여러 개를 한 번에 담거나 다시 정리하고, 정리 5분 마감으로 작업과 저장물을 함께 끝내고, 멈춘 저장물의 작업을 다시 만드는 트랜잭션
│   ├── FindMine.kt                        내 저장물 찾기(살아 있는 것만, 없으면 404, 지운 것 포함, 여러 개). 판정은 `SavedItem`
│   ├── ItemCollection.kt, ItemInsight.kt, ItemDetail.kt   조회 모델 (카드, 현황, 목록 조건 · 개수 · 페이지, 인사이트, 상세)
│   ├── ItemSummary.kt                     다른 기능(채팅)에 주는 조회 모델 (회원의 저장물 상태, 저장물 요약)
│   ├── ItemReclassify.kt                  재분류 요청 결과
│   ├── EmbeddingRecreation.kt             벡터 작업을 예약 작업이 다시 만들어도 되는지(내용이 바뀌었는지, 하루 한도 초과, 기다리는 시간, 횟수)
│   ├── ReclassifyProgress.kt              자동 분류(재분류 · 메모 자동 분류) 5분 제한, 마지막 분류 시각, 진행 상태(분류 중, 마지막 결과)
│   ├── RetryProgress.kt                   카테고리가 있는 정리 실패 저장물의 다시 정리 진행 상태(S-3 `retry`의 `IN_PROGRESS`)와 판정 재료를 정해진 순서로 읽는 함수
│   ├── ProcessingDeadline.kt              정리 5분 마감(마감 판정, 마감으로 끝낸 저장물 · 단계)
│   ├── AnalysisResult.kt, SavedItemKeyword.kt, SavedItemEmbedding.kt, SavedItemInsertResult.kt  분석 결과 · 주제어 · 벡터 · 저장물 삽입 결과
│   ├── ImportCard.kt, ItemLimitSettings.kt 정리 상태 카드 · 목록 페이지 · 확인 결과, 저장 일주일 한도와 다시 정리 · 재분류 하루 한도
│   ├── ItemImage.kt, Sha256.kt            올린 이미지와 올리기 · 담기 결과, 같은 링크 · 이미지를 가리는 해시
│   ├── ItemThumbnail.kt                   저장물에 복사해 둔 썸네일 파일(인스타그램 게시물)
│   ├── ItemScreenStates.kt, ItemCursor.kt 화면 상태 값과 정하는 규칙(목록 필터, 카드 유형, 실패 원인, 버튼 상태), 목록 커서
│   ├── SaveInput.kt, SavedLink.kt         저장 입력값(링크 뽑기, 메모), 링크 정규화 · 저장 때 정하는 값
│   ├── LinkCheck.kt                       이미 담은 링크 확인(I-6)의 판정과 결과
│   ├── ImportBatch.kt, ImportBatchRepository.kt  한 번에 담은 기록 · 요청 · 진행 상황(I-7 ~ I-9)
│   ├── AutoRetry.kt                       한 번에 담은 것이 일시적 오류로 실패했을 때 30분 뒤 한 번 더 정리할지
│   ├── OriginalUrl.kt                     원문 주소 규칙 (유튜브 시작 시점)
│   ├── ItemJobFailures.kt  저장물 작업의 실패 코드, 외부 오류(LLM · 링크 수집) → 작업 실패 변환, 다시 정리 동의 확인
│   ├── ItemSearch.kt                      채팅 검색 기준값 · 검색 결과
│   ├── ItemError.kt                       기능별 에러 코드
│   └── processing/                        정리 작업 수행. 저장물 쪽(item 바로 아래)은 이 패키지를 참조하지 않는다
│       ├── AnalyzeJobHandler.kt, EmbedJobHandler.kt  ANALYZE · EMBED 작업 수행(수집 → 분석, 벡터 저장과 정리 완료)
│       ├── ProcessingPause.kt, EmbedFinishesProcessing.kt  외부 AI 전송 철회로 건너뛴 작업의 마무리, 벡터 작업이 정리를 마무리하는지
│       ├── MemoClassifyOnFailure.kt       정리 실패로 끝내기와 그 직후 메모 자동 분류 · 메모 벡터 작업 만들기
│       ├── ThumbnailCopier.kt             인스타그램 게시물의 대표 이미지를 이미지 저장소에 복사
│       └── ItemAnalyzer.kt                경계 인터페이스 (저장물 분석기)와 분석 요청 · 결과
├── link/               링크. 저장물을 모른다
│   ├── LinkContentFetcher.kt              경계 인터페이스 (링크 수집)와 수집 결과
│   ├── RegistrableDomains.kt              경계 인터페이스 (등록 도메인, 화면 이름에 씀)
│   ├── LinkSites.kt, LinkUrl.kt           도메인 표(플랫폼, 요청하지 않는 곳, 화면 이름)와 주소 읽기. 저장과 수집기가 함께 쓴다
│   ├── Platform.kt, CollectLevel.kt       플랫폼, 수집 수준. 저장물에도 저장한다
│   └── LinkError.kt                       기능별 에러 코드
├── job/                처리 작업, 작업 큐 · 작업 수행 인터페이스, 처리 작업 서비스
├── image/              이미지 저장소 인터페이스(ImageStorage), 파일 이름(ImageKey), 저장할 이미지, 받는 기준(ImageUpload), 동시에 올리는 이미지의 메모리(ImageUploadMemory). 누구의 이미지인지 모른다
├── chat/               대화, 메시지, 관련 저장물, 하루 질문 한도, 채팅 서비스, 답변기 · 답변 실행기 인터페이스
├── auth/               로그인 · 가입 · 탈퇴, 토큰 발급 · 재발급, 리프레시 토큰, 소셜 로그인 인터페이스(OAuthClient), 탈퇴 사유
├── member/             회원, 로그인 수단, 약관 동의, 약관 · 내 정보 서비스, 회원 확인 서비스(활성 · 외부 AI 전송 동의 · 같은 계정), 가입 · 탈퇴 저장, 탈퇴 30일 뒤 삭제, 보낼 수 있게 됐을 때 · 보관 기간이 끝났을 때 할 일 인터페이스. 로그인(auth)을 모른다
├── llm/                LLM · 임베딩 호출 인터페이스, 사용량 상한
├── metric/             지표용 행동 이벤트, 방문 기록(UserActiveService), 회원과 연결하지 않는 탈퇴 사유(WithdrawalReasonService), 열람 경로(EntryPath)
└── common/             공통 에러 타입과 로그용 예외 값(error/: cause 이름, 메시지를 뺀 스택 사본), 한국 시간 하루 · 일주일 경계(KoreanDay, KoreanWeek)

infra       com.depromeet.checkout.infra
├── storage/postgresql/
│   ├── item/           SavedItemJpaEntity, Spring Data 저장소, JpaSavedItemRepository(구현), 변환 함수
│   └── auth/ chat/ job/ llm/ member/ metric/   (core 의 기능 이름과 맞춘다)
├── external/           연동마다 패키지 하나. 외부 오류를 내부 예외로 바꾸는 공통 매핑(ExternalErrors)은 바로 아래에 둔다
│   ├── llm/            LlmClient · EmbeddingClient 빈 구성, Claude 크레딧 소진 시 Gemini 로 넘기는 FallbackLlmClient,
│   │                   저장물 분석기(LlmItemAnalyzer), 채팅 답변기(LlmChatAnswerer)
│   │   ├── claude/     Claude LLM 클라이언트(기본)
│   │   └── gemini/     Gemini LLM 클라이언트(대체), Gemini 임베딩 클라이언트
│   ├── link/           링크 본문·메타데이터 수집 구현(요청 흐름 HttpLinkContentFetcher, 내부 주소 차단 PublicAddressOnly, RobotsTxt,
│   │                   HtmlExtractor, 인스타그램 게시물 읽기 InstagramPostPage, 주소 다루기 LinkUrls), 등록 도메인 계산(GuavaRegistrableDomains)
│   ├── queue/          SQS 작업 큐 구현
│   ├── image/          S3 이미지 저장소 구현(S3ImageStorage), 볼 주소 서명(S3ImageUrlSigner)
│   ├── kakao/          카카오 로그인 구현(OAuthClient)
│   ├── apple/          애플 로그인 구현(AppleLoginClient): 애플 토큰 검증, 클라이언트 시크릿 서명
│   └── tester/         개발용 테스트 회원의 제공자(운영에는 없음). 끊을 연결이 없어 탈퇴 때 아무것도 하지 않는다
├── security/
│   ├── jwt/            액세스 토큰 발급 구현(AccessTokenIssuer), JWT 서명 키, 검증용 JwtDecoder 빈
│   └── crypto/         DB 에 두는 로그인 제공자 토큰 암호화(AES-256-GCM)
└── resources/db/migration/   Flyway 스크립트

api         com.depromeet.checkout.api    (실행 클래스 ApiApplication 만 com.depromeet.checkout 에 둔다)
├── web/auth/           로그인 · 토큰 컨트롤러, 요청·응답 DTO
├── web/member/         내 정보 · 약관 · 탈퇴 컨트롤러, 요청·응답 DTO
├── web/chat/           채팅 컨트롤러, 요청·응답 DTO
├── web/item/           가져오기 · 컬렉션 컨트롤러, 요청·응답 DTO
├── web/dev/            개발용 토큰 발급 · 애플 · 카카오 로그인 · 하루 한도 초기화와 그 보안 · Swagger 설정(운영에는 없음)
├── web/common/         응답 포맷, 예외 변환, API 실패 로그, 인증 실패 응답, 활성 회원 확인 필터, 현재 사용자 해석, 요청 본문 문자열의 NUL 거절
└── config/             보안, Swagger, LLM · 저장물 · 인증 설정값, 트레이싱, 시계 등 설정

worker      com.depromeet.checkout.worker
├── job/                작업 큐 수신, 작업 실행, 작업 수행 구현 빈 구성(JobHandlerConfig)
├── chat/               채팅 답변 실행기. 작업 큐를 거치지 않고 질문을 받은 프로세스에서 답변을 만든다
└── schedule/           정해진 시각에 도는 작업
```

**작업 규칙**

패키지 배치, 호출, 도메인 모델, 서비스와 조회(저장소 경계 포함), 트랜잭션 규칙은 [.claude/rules/architecture.md](../.claude/rules/architecture.md)에 둔다. 에이전트가 매 작업에서 읽는 원본이다. 정한 이유는 10장에 있다.

모듈 간 의존은 컴파일러가 강제한다. 모듈 안의 규칙은 아키텍처 테스트(`api/src/test/kotlin/com/depromeet/checkout/architecture/ArchitectureTest.kt`)가 `./gradlew build`에서 검사한다.

| 규칙 | 검사 |
| --- | --- |
| `core`에서 서비스가 아닌 클래스(도메인 모델, 경계 인터페이스)는 Spring에 의존하지 않는다 | 아키텍처 테스트 |
| `core`의 서비스는 `@Service`로 등록한다 | 아키텍처 테스트 |
| JPA 엔티티는 `infra`의 `storage` 패키지에 두고 이름을 `JpaEntity`로 끝낸다 | 아키텍처 테스트 |
| 컨트롤러는 `api`의 `web` 패키지에 두고 이름을 `Controller`로 끝낸다 | 아키텍처 테스트 |
| 예약 작업(`@Scheduled`)은 `worker`에 둔다 | 아키텍처 테스트 |
| `core`의 기능은 허용한 방향으로만 서로를 참조하고, 허용한 방향은 서로 돌지 않는다. 테스트가 못 보는 참조는 규칙 파일에 있다 | 아키텍처 테스트 |
| 정리 작업을 수행하는 `core/item/processing`은 `core`의 다른 곳에서 참조하지 않는다 | 아키텍처 테스트 |
| `infra`의 저장소 구현과 외부 연동 구현은 서로를 부르지 않는다 | 아키텍처 테스트 |
| 기능 간에는 상대 서비스를 호출하고 ID로 연결한다 | 코드 리뷰 |
| 외부 호출을 하는 서비스 메서드에 `@Transactional`을 붙이지 않는다 | 코드 리뷰 |
| 다른 기능의 데이터는 그 기능의 서비스에 묻고, 저장소는 자기 애그리거트의 테이블만 읽고 쓴다 | 코드 리뷰 |
| 같은 판정 · 변환은 한 곳에 둔다(동의 확인, 회원 없음 401, 외부 연동 오류 변환, 내 저장물 찾기, 처리 작업 실패 코드, 처리 작업의 상태 · 사유 분류, 다시 정리의 동의 확인, 채팅의 메시지 찾기 · 하루 질문 한도) | 코드 리뷰 |
| 저장소 조건이 다시 적는 도메인 판정 값은 `core`의 도메인 모델에 한 번 둔다 | 코드 리뷰 |
| 파일 · 서비스를 나누는 PR 은 본문에 나누기 전 · 뒤 파일 트리를 넣는다 | 코드 리뷰 |
| 잠그지 않는 조회 여러 번으로 만드는 판정은 앞 단계부터 읽고, 그 순서를 KDoc 에 적는다 | 코드 리뷰 |

## 7. 도메인 모델

테이블 15개와 처리 작업 규칙이다. 범위는 `docs/plan/scope.md`를 따른다.

### 공통 규칙

- PostgreSQL 16. 테이블 간 FK 제약은 걸지 않고 ID 값으로만 참조한다.
- 테이블·컬럼은 snake_case 단수 명사형. 시각은 `_at`, 참조는 `단수형_id`. 채팅 테이블은 `chat_`으로 시작한다.
- 시각 이름은 이미 일어난 일이면 과거형(`created_at`, `revoked_at`), 앞으로 올 시각이면 현재형(`expires_at`)으로 쓴다.
- 해시 값을 넣는 컬럼은 `_hash`로 끝낸다(`token_hash`, `normalized_url_hash`).
- 시각은 모두 `timestamptz`, UTC 저장.
- 코드값은 DB `ENUM`이 아니라 `varchar` + 앱 enum.
- PK는 `bigint` identity. 복합 PK인 `chat_message_reference`, 저장물 PK를 쓰는 `saved_item_embedding`, 회원 ID를 PK로 쓰는 `analytics.excluded_member`, 순번이 탈퇴 순서를 드러내지 않게 무작위 `uuid`를 쓰는 `analytics.withdrawal_reason`, API로 나가는 번호라 짐작할 수 없게 `uuid`를 쓰는 `item_image`는 예외.
- 삭제는 소프트 딜리트(`deleted_at`). 이미지 저장물의 S3 파일 · `item_image` 행과 인스타그램 게시물의 썸네일 파일은 바로 지운다. 탈퇴한 회원의 데이터는 30일 보관한 뒤 예약 작업이 행을 지운다(소프트 딜리트한 것 포함, PRD COMMON-04, 8장 "예약 작업").

### 애그리거트와 테이블

| 애그리거트 | 테이블 | 역할 |
| --- | --- | --- |
| 회원 | member | 공통 회원 정보와 약관 동의·철회 이력(`terms_agreements` json) |
| 회원 | member_credential | 로그인 수단. 회원 1 : N |
| 인증 | refresh_token | 리프레시 토큰의 해시. 원문은 저장하지 않음. 한 번의 로그인에서 시작된 토큰은 같은 묶음(`family_id`). 앱 공유 시트의 토큰은 다른 묶음이고 어느 웹 로그인에서 나왔는지(`web_family_id`)를 남긴다 |
| 저장물 | saved_item | 링크나 이미지 한 건과 수집·분석 결과 |
| 한 번에 담은 기록 | import_batch | 여러 개 한 번에 담은 요청 한 건. 담은 저장물은 `saved_item.import_batch_id`로 가리킨다 |
| 저장물 | item_image | 올린 이미지 한 장. 담기 전에는 저장물이 없다. 파일은 S3에 있다 |
| 저장물 | saved_item_keyword | 저장물별 주제어 3~5개 |
| 저장물 | saved_item_embedding | 저장물별 검색 벡터. 1 : 1 |
| 처리 작업 | processing_job | 수집·분석·임베딩 작업 한 건. SQS 메시지는 이 ID만 나른다 |
| 대화 | chat | 꺼내 쓰기 대화. 지운 대화는 남기고, 살아 있는 대화는 회원당 하나 |
| 메시지 | chat_message | 질문과 답변. 만드는 중인 답변은 대화당 하나 |
| 메시지 | chat_message_reference | 답변의 관련 저장물. 답변에 쓴 것(`cited`)과 찾았지만 쓰지 않은 것을 함께 둔다. 메시지 1 : N |
| LLM 사용량 | llm_usage | LLM 호출 한 건의 토큰 |
| 행동 이벤트 | analytics.behavior_event | `docs/metrics.md`의 이벤트. 도메인 코드가 읽지 않는다 |
| 탈퇴 사유 | analytics.withdrawal_reason | 회원과 연결하지 않은 탈퇴 사유와 날짜(`docs/metrics.md` 3절). 도메인 코드가 읽지 않는다 |
| 집계 제외 회원 | analytics.excluded_member | 지표 집계에서 뺄 팀원·테스트 계정(`docs/metrics.md` 4절). 운영에서 사람이 넣고, 앱 코드는 읽지도 쓰지도 않는다 |

### 카테고리와 상세 정보

- 카테고리는 테이블이 없다. `saved_item.category`에 코드 문자열을 넣고, 이름·분류 기준·카테고리별 속성 정의는 `core`의 enum에 둔다.
- 저장물당 카테고리는 1개다. 여러 관점은 주제어(`saved_item_keyword`)가 맡는다.
- 카테고리별 상세 정보(장소명, 유효기간 등)는 `saved_item.category_data` jsonb에 둔다. 키 정의와 검증은 코드가 한다.
- 카테고리 8개의 구성과 이름은 PRD PROCESS-02에서 정한다. 바뀌어도 테이블은 그대로이고 enum과 키 정의만 바뀐다.

### ERD

```mermaid
erDiagram
    member ||--o{ member_credential : "로그인 수단"
    member ||--o{ refresh_token : "리프레시 토큰"
    member ||--o{ saved_item : "저장"
    saved_item ||--o{ saved_item_keyword : "주제어"
    saved_item ||--o| saved_item_embedding : "검색 벡터"
    item_image |o--o| saved_item : "담은 이미지"
    member ||--o{ item_image : "올림"
    saved_item ||--o{ processing_job : "처리 작업"
    member ||--o{ chat : "대화"
    chat ||--o{ chat_message : "메시지"
    chat_message ||--o{ chat_message_reference : "관련 저장물"
    saved_item ||--o{ chat_message_reference : "참조됨"
    member ||--o{ llm_usage : "LLM 호출"

    member {
        bigint id PK
        varchar nickname
        varchar email "NULL"
        varchar acquisition_channel "NULL"
        varchar status
        timestamptz withdrawn_at "NULL"
        jsonb terms_agreements
    }
    member_credential {
        bigint id PK
        bigint member_id
        varchar provider
        varchar provider_user_id "UK WHERE revoked_at IS NULL"
        timestamptz revoked_at "NULL"
    }
    refresh_token {
        bigint id PK
        bigint member_id
        varchar token_hash "UK"
        timestamptz expires_at
        uuid family_id
        timestamptz revoked_at "NULL"
        uuid web_family_id "NULL"
    }
    saved_item {
        bigint id PK
        bigint member_id
        text original_url "NULL"
        text normalized_url "NULL"
        varchar normalized_url_hash "NULL, UK(member_id) WHERE deleted_at IS NULL"
        uuid image_id "NULL, UK"
        varchar save_route
        varchar import_source "NULL"
        bigint import_batch_id "NULL"
        varchar platform
        varchar collect_level
        varchar memo "NULL"
        timestamptz memo_written_at "NULL"
        varchar title "NULL"
        varchar og_image_url "NULL"
        varchar thumbnail_key "NULL"
        varchar process_status
        varchar fail_code "NULL"
        varchar category "NULL, 코드 enum"
        varchar category_source "NULL"
        text summary "NULL"
        jsonb category_data "NULL"
        varchar prompt_version "NULL"
        timestamptz confirmed_at "NULL"
        timestamptz bookmarked_at "NULL"
        int view_count
        timestamptz last_viewed_at "NULL"
        int video_start_seconds "NULL"
        bigint version
        timestamptz deleted_at "NULL"
    }
    import_batch {
        bigint id PK
        bigint member_id "UK WHERE finished_at IS NULL"
        uuid request_id "UK(member_id)"
        varchar item_type
        int total_count
        int duplicate_count
        timestamptz created_at
        timestamptz finished_at "NULL"
        timestamptz confirmed_at "NULL"
    }
    item_image {
        uuid id PK
        bigint member_id
        varchar image_key
        varchar content_hash
        timestamptz created_at
    }
    saved_item_keyword {
        bigint id PK
        bigint saved_item_id
        varchar keyword "UK(saved_item_id)"
        smallint sort_order
    }
    saved_item_embedding {
        bigint saved_item_id PK
        bigint member_id
        bytea embedding
        int dimension
        varchar embedding_model
        bigint saved_item_version
    }
    processing_job {
        bigint id PK
        bigint saved_item_id
        varchar job_type
        varchar reason
        varchar status
        int attempt_count
        timestamptz status_changed_at
        timestamptz started_at "NULL"
        bigint group_id "NULL"
    }
    chat {
        bigint id PK
        bigint member_id "UK WHERE deleted_at IS NULL"
        varchar title "NULL"
        timestamptz deleted_at "NULL"
    }
    chat_message {
        bigint id PK
        bigint chat_id "UK WHERE status = GENERATING"
        varchar role
        text content
        varchar status
        varchar fail_code "NULL"
        int attempt
        timestamptz updated_at
    }
    chat_message_reference {
        bigint chat_message_id PK
        bigint saved_item_id PK
        smallint sort_order
        boolean cited
    }
    llm_usage {
        bigint id PK
        bigint member_id
        varchar purpose
        varchar model
        int input_tokens
        int output_tokens
        bigint processing_job_id "NULL"
        bigint chat_message_id "NULL"
    }
```

모든 선은 FK 없이 ID 값으로만 잇는다. `analytics.behavior_event`, `analytics.withdrawal_reason`, `analytics.excluded_member`는 어떤 테이블도 참조하지 않아 그림에서 뺐다.

| 참조하는 쪽 | 대상 | 관계 | 애그리거트 | 대상이 삭제·탈퇴되면 |
| --- | --- | --- | --- | --- |
| member_credential.member_id | member | N : 1 | 같은 애그리거트 | 탈퇴 시 `revoked_at` 기록. 30일 뒤 회원 행과 함께 지움 |
| refresh_token.member_id | member | N : 1 | 다른 애그리거트(인증) | 애플 연결 끊김 알림이 오면 끊은 시각 전에 시작한 로그인의 행을 지운다. 로그아웃하거나 탈취를 감지하면 같은 묶음(`family_id`)의 행과 거기서 나온 공유 시트 행(`web_family_id`), 탈퇴한 회원의 토큰이 오면 회원의 행을 모두 지운다. 만료되고 7일이 지난 행은 예약 작업이 지운다. 탈퇴하면 회원의 행을 모두 지운다 |
| saved_item.member_id | member | N : 1 | 다른 애그리거트(ID 참조) | 탈퇴 30일 뒤 키워드 · 벡터 · 처리 작업과 함께 지움 |
| saved_item.import_batch_id | import_batch | N : 1 | 다른 애그리거트(ID 참조) | 기록은 탈퇴 30일 뒤에만 지운다. 저장물을 지워도 기록의 `total_count`는 그대로다 |
| import_batch.member_id | member | N : 1 | 다른 애그리거트(ID 참조) | 탈퇴 30일 뒤 저장물과 함께 지움 |
| saved_item.image_id | item_image | 1 : 1 | 같은 애그리거트 | 저장물을 삭제하면 파일과 item_image 행을 지운다. 번호는 저장물에 남는다 |
| item_image.member_id | member | N : 1 | 다른 애그리거트(ID 참조) | 탈퇴 30일 뒤 파일과 함께 지움. 업로드만 하고 저장하지 않은 이미지는 예약 작업이 지운다 |
| saved_item_keyword.saved_item_id | saved_item | N : 1 | 같은 애그리거트 | 재분석 때 교체 |
| saved_item_embedding.saved_item_id | saved_item | 1 : 1 | 같은 애그리거트 | 저장물을 삭제하면 지움. EMBED가 다시 만들고, 요약도 메모도 없는 저장물이면 지움 |
| saved_item_embedding.member_id | member | N : 1 | 검색 범위용 중복 값 | |
| processing_job.saved_item_id | saved_item | N : 1 | 다른 애그리거트 | 진행 중 작업은 `ITEM_DELETED`로 FAILED |
| chat.member_id | member | N : 1 | 다른 애그리거트 | 탈퇴 30일 뒤 메시지 · 관련 저장물과 함께 지움 |
| chat_message.chat_id | chat | N : 1 | 다른 애그리거트(메시지는 별도 루트) | 대화를 지워도 메시지는 보관(하루 질문 수에 셈) |
| chat_message_reference.chat_message_id | chat_message | N : 1 | 같은 애그리거트 | 다시 묻기 때 지움 |
| chat_message_reference.saved_item_id | saved_item | N : 1 | 다른 애그리거트 | 화면에 "삭제된 저장물" |
| llm_usage.member_id / processing_job_id / chat_message_id | member / processing_job / chat_message | N : 1 | 다른 애그리거트 | 보관. 탈퇴 30일 뒤 회원을 지워도 통계로 쓰려고 남겨, 가리키는 행이 없을 수 있다 |
| analytics.behavior_event.member_id | (참조 아님) | | 분리 | 단순 값으로 보관. 90일이 지난 행은 예약 작업이 지운다 |
| analytics.excluded_member.member_id | (참조 아님) | | 분리 | 사람이 지울 때까지 보관 |

### 컬럼

`id`(bigint identity PK)가 있는 테이블은 `id`를 생략했다. Y = NULL 허용.

#### member

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| nickname | varchar(30) | N | 카카오 닉네임이나 애플이 첫 로그인 때 준 이름의 앞뒤 공백을 빼고 30자까지 자른 값. 이름이 없거나 비었으면 `회원` |
| email | varchar(320) | Y | 카카오 이메일은 선택 동의, 애플 이메일은 가린(릴레이) 주소일 수 있다. 식별에 쓰지 않고 유일 제약 없음 |
| acquisition_channel | varchar(30) | Y | 가입 경로(지인 소개, 인스타그램, 검색 등). 받는 API가 없어 늘 NULL |
| status | varchar(20) | N | `ACTIVE`, `WITHDRAWN` |
| created_at | timestamptz | N | 가입 시각 |
| updated_at | timestamptz | N | |
| withdrawn_at | timestamptz | Y | 탈퇴 시각 |
| terms_agreements | jsonb | N | 약관 동의·철회 이력. 기본값 `[]`. 원소는 `{"type": 약관 종류, "version": 버전, "action": "AGREED" 또는 "WITHDRAWN", "at": 시각(UTC)}`이고 쌓기만 한다. `version`은 숫자 문자열이고, `AGREED`에는 화면에 보여 준 버전을, `WITHDRAWN`에는 철회할 때의 지금 버전을 적는다. "지금 버전의 약관에 동의했는지"는 그 종류의 마지막 `WITHDRAWN` 뒤에 지금 버전 이상의 `AGREED`가 있는지로 본다(버전은 숫자로 비교). 철회의 버전은 보지 않는다. 화면이 지금 버전보다 옛 버전을 보여 줬으면 동의를 기록하지 않고, 버전을 보내지 않는 옛 웹 · 앱은 버전 1을 보여 준 것으로 본다. 필수 약관은 서비스 이용약관 · 개인정보 수집·이용 · 외부 AI 전송(`AI_TRANSFER`)이고, 모두 동의해야 가입이 끝난다. 외부 AI 전송 동의는 원소가 없으면 동의하지 않은 것이다. 철회했는지는 버전과 관계없이 그 종류의 마지막 원소가 `WITHDRAWN`이고 `AGREED` 원소가 있는지로 본다(예전 버전에서 철회한 뒤 다시 동의하지 않았으면 철회 상태). 철회한 회원은 가입이 끝난 회원이라 약관 동의를 다시 요구하지 않고, 외부 AI 로 보내는 일만 막는다. 동의한 적 없이 `WITHDRAWN`만 있으면 동의하지 않은 것이다. 더할 때는 회원 행을 통째로 저장하지 않고 `terms_agreements = terms_agreements \|\| 원소` UPDATE로 뒤에 붙인다(동시에 와도 하나가 사라지지 않음). 회원 행 저장은 이 컬럼을 바꾸지 않는다. 종류(`core`의 `TermsType`) · 필수 여부 · 지금 버전은 코드가 갖는다. 지금 버전을 올리면 그 버전 이상에 동의하지 않은 약관만 다시 동의받는다. 철회한 약관은 버전을 올려도 다시 묻지 않는다. 철회할 수 있는 종류는 외부 AI 전송 동의(`AI_TRANSFER`) 하나이고, 철회도 `WITHDRAWN` 원소로 뒤에 붙인다. 동의한 적이 없으면 철회를 기록하지 않는다 |

#### member_credential

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| member_id | bigint | N | 참조 member |
| provider | varchar(20) | N | `KAKAO`, `APPLE` |
| provider_user_id | varchar(100) | N | 제공자 쪽 사용자 ID |
| created_at | timestamptz | N | 연결 시각 |
| revoked_at | timestamptz | Y | 탈퇴로 연결을 끊은 시각. 값이 있으면 로그인에 쓰지 않음 |
| encrypted_refresh_token | text | Y | 암호화한 애플 리프레시 토큰. 탈퇴 때 연결을 끊는 데만 쓴다. 로그인할 때마다 덮어쓰고 탈퇴하면 비운다. 탈퇴 때 애플 연결을 끊지 못했으면 나중에 끊을 수 있게 남기고, 탈퇴 30일 뒤 로그인 수단과 함께 지운다. 카카오는 비움 |
| client_id | varchar(255) | Y | 위 토큰을 받은 앱의 client_id. 애플은 같은 client_id 로만 취소할 수 있다. 토큰과 함께 채우고 비운다 |

#### refresh_token

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| member_id | bigint | N | 참조 member |
| token_hash | varchar(64) | N | 토큰 원문의 SHA-256(16진수 64자). 원문은 저장하지 않는다 |
| expires_at | timestamptz | N | 만료될 시각 (발급 뒤 14일). 이 시각이 지난 행은 예약 작업이 하루 한 번 지운다 |
| family_id | uuid | N | 한 번의 로그인에서 시작된 토큰 묶음. 로그인하면 새 값, 재발급하면 쓰던 토큰의 값을 물려받는다. 로그아웃하거나 탈취를 감지하면 같은 묶음의 행을 지우고 다른 로그인(다른 기기)은 그대로 둔다 |
| revoked_at | timestamptz | Y | 재발급(로테이션)으로 폐기한 시각. 이 시각부터 유예 시간 안에 다시 오면 새 토큰 쌍을 주고, 지나서 오면 탈취로 본다(공유 시트 세션 발급에 오면 거절만 한다). 로그아웃·탈취 감지는 기록하지 않고 행을 지운다. 폐기된 행도 탈취 감지와 애플 알림의 로그인 판정에 쓰므로 만료되고 7일이 지나기 전에는 지우지 않는다 |
| web_family_id | uuid | Y | 앱 공유 시트의 토큰이 나온 웹 로그인의 `family_id`. 웹 토큰은 NULL 이다. 재발급하면 물려받는다. 웹 로그인을 지울 때(로그아웃 · 탈취 감지) 이 값이 같은 행도 지운다. 웹 로그인이 만료돼 지워져도 공유 시트 행은 남으므로 외래 키를 걸지 않는다 |

#### saved_item

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| member_id | bigint | N | 참조 member |
| original_url | text | Y | 사용자가 넣은 그대로. 링크를 열 때 씀. 이 줄과 아래 두 줄은 링크면 모두 있고 이미지면 모두 NULL이다(`ck_saved_item_link_or_image`) |
| normalized_url | text | Y | 외부 호출 없는 문자열 변환(추적 파라미터 제거, 네이버 블로그 주소 변환 등)만 거친 값. 저장 요청 안에서 만들고 이후 바꾸지 않음 |
| normalized_url_hash | varchar(64) | Y | normalized_url의 SHA-256. 중복 판정 인덱스용 |
| platform | varchar(30) | N | `YOUTUBE`, `BLOG`(블로그 전체), `NOTION`, `OTHER`. 저장 때 URL 문자열로 판별, 모르면 `OTHER`. 워커가 수집한 최종 주소와 페이지의 블로그 표시(JSON-LD)를 보고 고침 |
| collect_level | varchar(20) | N | `AUTO`, `PARTIAL`, `LINK_MEMO`(`scope.md` 수집 수준). `PARTIAL`은 쓰지 않는 값이다(만드는 곳이 없음). 플랫폼이 아니라 수집 경로로 정해서, 같은 platform도 주소에 따라 다름(유튜브 영상은 AUTO, 채널은 LINK_MEMO). 인스타그램 게시물은 AUTO로 저장하고, 읽지 못했거나 글이 없으면 LINK_MEMO로 바꿈. 원문에 접근할 수 없으면 워커가 LINK_MEMO로 고침. 단축 링크를 풀면 함께 고침 |
| memo | varchar(200) | Y | 모든 저장물에 선택으로 받는 사용자 메모. 분류와 채팅 검색 재료 |
| memo_written_at | timestamptz | Y | 메모를 마지막으로 쓰거나 고친 시각. 지울 때는 바꾸지 않는다. 재분류(S-9)는 마지막 분류 뒤에 메모를 쓰거나 고친 저장물만 받는다(`SavedItem.memoWrittenAfter`). 처리 작업으로는 메모를 고친 시각을 알 수 없어(대기 중인 벡터 작업이 있으면 새 작업을 만들지 않고, 지우기와 쓰기를 나누지 못함) 둔다 |
| title | varchar(500) | Y | 수집 단계에서 먼저 채움. 처리 중에도 화면에 표시. 인스타그램 게시물은 AI가 만든 제목이라 정리하기 전과 링크만 남은 것은 NULL. 이미지는 만든 제목이 없으면 NULL |
| og_image_url | varchar(2048) | Y | 원본 대표 이미지 주소. 파일을 복사한 인스타그램 게시물은 비운다 |
| thumbnail_key | varchar(100) | Y | 대표 이미지를 복사한 파일 이름(`ImageKey`). 주소가 며칠 뒤 만료되는 인스타그램 게시물만 있다. 파일을 올리기 전에 먼저 적으므로, 정리가 끝난 저장물에서만 화면에 쓴다(`SavedItem.shownThumbnailKey`). 바꿔도 `version`은 올리지 않는다 |
| process_status | varchar(20) | N | 화면용 `PENDING`, `PROCESSING`, `DONE`, `FAILED`. 최초 처리·재시도만 반영 |
| fail_code | varchar(30) | Y | 정리 실패 원인. `core`의 enum 하나(`TEMPORARY` 일시적 오류, `ACCESS_DENIED` 원문 접근 제한, `DAILY_LIMIT` 하루 한도 초과)의 이름을 저장한다. `ACCESS_DENIED`는 이제 만들지 않고 옛 앱이 남긴 저장물에만 있다. 워커의 자세한 사유는 `processing_job`의 `last_error_code` · `last_error_detail`에 둔다 |
| category | varchar(30) | Y | 기본 카테고리 코드. 분류 전 NULL. 카테고리를 정하지 못했거나 정리에 실패하면 `ETC`(기타) |
| category_source | varchar(10) | Y | `AI`, `USER`. 분류 전 NULL |
| summary | text | Y | LLM 핵심 요약. 분석 전 NULL |
| category_data | jsonb | Y | 카테고리별 상세 정보. 키 정의는 코드. 분석 전 · 카테고리를 직접 고른 뒤 · 정리 실패나 자동 분류 오류로 기타가 된 뒤 NULL |
| prompt_version | varchar(30) | Y | 분석에 쓴 프롬프트·카테고리 정의 버전 |
| confirmed_at | timestamptz | Y | 처음 확인한 시각. 비어 있으면 미확인. 링크는 원문을, 이미지는 상세를 처음 연 때다. 채팅에서 열어도 찍는다 |
| bookmarked_at | timestamptz | Y | 북마크한 시각. 비어 있으면 북마크 아님 |
| view_count | int | N | 본 횟수. 기본값 0. 세기만 하고 API 응답으로 내보내지 않는다 |
| last_viewed_at | timestamptz | Y | 본 횟수를 마지막으로 센 시각. 센 적이 없으면 비어 있다 |
| image_id | uuid | Y | 담은 이미지(item_image). 있으면 이미지 저장물, 없으면 링크 저장물이다. 종류를 나누는 컬럼은 따로 두지 않는다 |
| video_start_seconds | int | Y | 유튜브 공유 링크의 시작 시점(초). 서버는 저장만 한다 |
| save_route | varchar(20) | N | 어떻게 담았는지. `DIRECT`(웹에서 링크를 붙여 넣거나 이미지 한 장을 담음, 기본값), `SHARE_SHEET`(앱 공유 시트), `BATCH`(한 번에 가져오기). 지표에만 쓴다. 이미 담은 것을 다시 담아도 바꾸지 않는다 |
| import_source | varchar(30) | Y | 한 번에 가져올 때 고른 곳. `KAKAO_TALK`, `NOTION`, `BROWSER_BOOKMARK`. 그 밖의 방법이거나 모르면 NULL 이다 |
| import_batch_id | bigint | Y | 참조 import_batch. 하나씩 담았으면 NULL 이다 |
| version | bigint | N | 낙관적 잠금. 분석 결과 · 메모 · 카테고리가 바뀔 때만 올린다. 확인 · 북마크 · 본 횟수 · 삭제는 올리지 않는다 |
| created_at | timestamptz | N | 저장 시각 |
| updated_at | timestamptz | N | |
| deleted_at | timestamptz | Y | 소프트 딜리트 |

#### item_image

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| id | uuid | N | API의 `imageId` |
| member_id | bigint | N | 올린 회원 |
| image_key | varchar(100) | N | S3 파일 이름(`ImageKey`). 여는 주소는 기한이 있어 저장하지 않고 조회할 때마다 만든다 |
| content_hash | varchar(64) | N | 줄이기 전 원본의 SHA-256(`originalHash`). 받지 않았으면 올린 파일의 SHA-256. 같은 이미지를 가린다 |
| created_at | timestamptz | N | 올린 시각. 24시간 안에 담아야 한다 |

#### saved_item_keyword

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| saved_item_id | bigint | N | 참조 saved_item |
| keyword | varchar(50) | N | LLM이 뽑은 주제어 |
| sort_order | smallint | N | LLM이 준 순서 |
| created_at | timestamptz | N | |

#### saved_item_embedding

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| saved_item_id | bigint | N | PK, 참조 saved_item |
| member_id | bigint | N | 회원 범위 검색용 중복 보관 |
| embedding | bytea | N | float32 배열(little-endian). 유사도는 앱에서 계산 |
| dimension | int | N | 벡터 차원 |
| embedding_model | varchar(50) | N | |
| saved_item_version | bigint | N | 이 벡터를 만들 때 읽은 저장물의 `version`. 같은 저장물의 행이 있으면 이 값이 더 클 때만 덮어쓴다 |
| created_at | timestamptz | N | 마지막으로 만든 시각 |

#### import_batch

한 번에 담은 요청 한 건(I-7)이다. 정리가 얼마나 끝났는지는 저장하지 않고 저장물과 처리 작업에서 센다.

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| member_id | bigint | N | 참조 member |
| request_id | uuid | N | 웹이 만든 요청 번호. 응답을 받지 못해 다시 보내도 두 번 담지 않는다 |
| item_type | varchar(20) | N | `LINK`, `IMAGE` |
| total_count | int | N | 새로 담은 수 |
| duplicate_count | int | N | 이미 담았거나 요청 안에서 겹쳐 뺀 수. 같은 요청을 다시 받으면 이 값을 준다 |
| created_at | timestamptz | N | 담은 시각. 담은 저장물의 `created_at`과 같다 |
| finished_at | timestamptz | Y | 정리가 모두 끝난 것을 서버가 확인한 시각(진행 상황을 읽거나 또 담을 때 남긴다). 있으면 늘 끝난 것이라, 그 뒤 다시 정리해도 `DONE`이다 |
| confirmed_at | timestamptz | Y | 완료 배너에서 결과를 본 시각(I-9) |

#### processing_job

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| saved_item_id | bigint | N | 참조 saved_item |
| job_type | varchar(20) | N | `ANALYZE`(수집 + LLM 분석), `EMBED`(임베딩 생성) |
| reason | varchar(20) | N | `INITIAL`, `CATEGORY_CHANGED`(재분류), `RETRY`, `AUTO_RETRY`(한 번에 담은 것이 일시적 오류로 실패해 30분 뒤 자동으로 한 번 더 정리. 저장물마다 한 번), `MEMO_CHANGED`(메모를 바꿔 만든 EMBED 작업. 정리 실패 직후 저장된 메모로 만든 것과 벡터 재생성 예약 작업이 만든 것도 같다), `MEMO_CLASSIFY`(정리 실패 저장물의 메모 자동 분류 ANALYZE 작업. 메모를 쓰거나 고칠 때와 정리 실패 직후에 만든다), `MEMO_WRITTEN`(사용자가 메모를 써서 시작한 메모 자동 분류. 아직 만들지 않고, 있으면 정리 실패 저장물은 `MEMO_CLASSIFY`와 같게 분류한다. 정리 완료 저장물은 이 앱의 메모 자동 분류 대상이 아니라 분류하지 않는다. 정리 완료 저장물이거나 메모를 지웠거나 카테고리를 직접 골랐으면 실패(`MEMO_CLASSIFY_NO_RESULT`)로 끝낸다. 이 사유의 DONE은 다음 릴리스가 한 번 쓴 것으로 세기 때문이다. 이 사유를 만드는 릴리스에서 되돌렸을 때를 위한 것이라, 이 값을 다루는 앱이 앞선 릴리스로 운영에 나간 뒤의 릴리스에서만 만든다) |
| status | varchar(20) | N | `PENDING`, `QUEUED`, `RUNNING`, `DONE`, `FAILED` |
| attempt_count | int | N | 워커가 실행을 시작한 횟수 |
| last_error_code | varchar(30) | Y | 워커의 자세한 실패 사유. 저장물 `fail_code`보다 자세하다 |
| last_error_detail | varchar(500) | Y | 로그용. 링크 본문·LLM 응답 원문은 넣지 않음 |
| status_changed_at | timestamptz | N | 멈춘 작업을 찾는 기준 |
| created_at | timestamptz | N | 처리를 요청한 시각. `AUTO_RETRY`는 정리할 때(실패하고 30분 뒤)로 둔다 |
| started_at | timestamptz | Y | 정리 5분을 세기 시작한 시각. 아직 시작하지 않았으면 NULL. 재시도해도 바꾸지 않고, 이어지는 벡터 작업이 물려받는다. 이 컬럼을 모르는 앱이 시작한 작업은 NULL이라 `created_at`을 쓴다(`ProcessingJob.countedFrom`) |
| group_id | bigint | Y | 차례를 기다렸다가 함께 처리하는 작업들의 번호. 그 묶음에서 처음 만든 작업의 ID다. 바로 처리하는 작업은 NULL |
| completed_at | timestamptz | Y | |

#### chat

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| member_id | bigint | N | 참조 member. 지우지 않은 대화는 회원당 하나 |
| title | varchar(100) | Y | 지금은 채우는 곳이 없어 늘 NULL. 화면에는 노출하지 않음 |
| created_at | timestamptz | N | |
| deleted_at | timestamptz | Y | 새 대화를 시작하면 지금 대화를 지운다 |

#### chat_message

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| chat_id | bigint | N | 참조 chat. 순서는 id 정렬 |
| role | varchar(20) | N | `USER`, `ASSISTANT` |
| content | text | N | |
| status | varchar(20) | N | `GENERATING`, `DONE`, `FAILED`. 사용자 메시지는 항상 `DONE`. `GENERATING`은 대화당 하나 |
| fail_code | varchar(30) | Y | 답변이 `FAILED`일 때 사유. `LIMIT_EXCEEDED`(하루 한도 초과), `ERROR`(그 밖, 시간 초과 포함) |
| attempt | int | N | 답변을 만든 시도 번호. 기본값 0. 다시 묻기를 하면 1 오른다. 답변을 쓰는 쪽은 자기가 받은 번호와 같을 때만 쓴다 |
| created_at | timestamptz | N | |
| updated_at | timestamptz | N | 상태가 마지막으로 바뀐 시각. 만드는 중인 답변의 30초 판정 기준 |

#### chat_message_reference

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| chat_message_id | bigint | N | PK(chat_message_id, saved_item_id). 별도 id 없음 |
| saved_item_id | bigint | N | 참조 saved_item. 삭제된 저장물이면 화면에 "삭제된 저장물" |
| sort_order | smallint | N | 답변에 쓴 것이 먼저(답변기가 준 순서), 그다음 쓰지 않은 것(관련도순) |
| cited | boolean | N | 답변을 만드는 데 실제로 쓴 저장물이면 true. 기본값 false. false는 화면에 보여 주지 않음 |

#### llm_usage

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| member_id | bigint | N | 참조 member. 사용자별 상한의 기준 |
| purpose | varchar(20) | N | `ANALYZE`, `EMBED`, `CHAT` |
| model | varchar(50) | N | |
| input_tokens | int | N | |
| output_tokens | int | N | 임베딩은 0 |
| processing_job_id | bigint | Y | 분석·임베딩 호출이면 참조 |
| chat_message_id | bigint | Y | 채팅 호출(질문 벡터 `EMBED` 포함)이면 답변 메시지 참조 |
| created_at | timestamptz | N | |

#### analytics.behavior_event

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| event_name | varchar(50) | N | `user_active`, `item_viewed`, `item_original_opened`, `chat_question_sent`, `member_withdrawn` ([metrics.md](metrics.md) 3절) |
| member_id | bigint | N | 단순 값. 앱 코드가 도메인 테이블과 조인하지 않음 |
| properties | jsonb | Y | `entryPath`(item_viewed · item_original_opened), `messageId`(채팅에서 연 item_original_opened. 내 답변인지 확인하지 않은 값), `resultCount` · `unsupported`(chat_question_sent. `unsupported`는 개수 · 순서 질문에 정해진 문구로 답했을 때만). `reasons`가 있는 member_withdrawn 은 탈퇴 사유를 나누기 전의 행 |
| occurred_at | timestamptz | N | 서버 기록 이벤트는 서버 시각 |

#### analytics.withdrawal_reason

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| id | uuid | N | PK. 무작위 값 |
| reasons | jsonb | N | 고른 탈퇴 사유 코드 배열([metrics.md](metrics.md) 3절) |
| withdrawn_on | date | N | 탈퇴한 KST 날짜. 회원 번호와 정확한 시각은 두지 않음 |

#### analytics.excluded_member

| 컬럼 | 타입 | NULL | 설명 |
| --- | --- | --- | --- |
| member_id | bigint | N | PK. 단순 값. FK 없음 |
| note | varchar(50) | Y | `팀원`, `QA 계정` 같은 짧은 메모 |
| created_at | timestamptz | N | 기본값 `now()` |

### 인덱스와 제약

| 테이블 | 인덱스·제약 | 쓰임 |
| --- | --- | --- |
| member_credential | UNIQUE (provider, provider_user_id) WHERE revoked_at IS NULL | 로그인. 탈퇴 후 같은 카카오 · 애플 계정으로 재가입 가능 |
| refresh_token | UNIQUE (token_hash) | 재발급·로그아웃 (`uk_refresh_token_hash`) |
| saved_item | UNIQUE (member_id, normalized_url_hash) WHERE deleted_at IS NULL | 중복 저장 방지. 삭제 후 재저장은 새 행 |
| saved_item | (member_id, created_at DESC, id DESC) WHERE deleted_at IS NULL | 전체 목록, 처리 중 표시 |
| saved_item | (member_id, created_at) | 일주일 저장 한도. 지운 저장물도 세므로 조건이 없다 (`idx_saved_item_member_created_all`) |
| saved_item | UNIQUE (image_id) | 이미지 하나는 저장물 하나에만 쓴다 (`uk_saved_item_image`) |
| saved_item | CHECK 링크 주소 셋이 모두 있고 image_id 가 없거나, 셋이 모두 없고 image_id 가 있음 | 링크와 이미지가 섞인 행을 막는다 (`ck_saved_item_link_or_image`) |
| import_batch | UNIQUE (member_id, request_id) | 같은 요청을 두 번 담지 않음. 회원의 최근 기록도 이것으로 찾는다 (`uk_import_batch_member_request`) |
| import_batch | UNIQUE (member_id) WHERE finished_at IS NULL | 정리가 끝나지 않은 것은 회원마다 하나 (`uk_import_batch_member_unfinished`) |
| item_image | (member_id, content_hash) | 회원이 담은 같은 이미지 찾기 |
| saved_item_keyword | UNIQUE (saved_item_id, keyword) | 주제어 중복 방지 |
| saved_item_embedding | (member_id) | 회원 범위 유사도 계산. 벡터 인덱스 없음 |
| processing_job | (status, status_changed_at) WHERE status IN ('PENDING','QUEUED','RUNNING') | 멈춘 작업 재발행, 차례를 기다리는 작업 찾기 |
| processing_job | (saved_item_id, created_at DESC) | 저장물의 최근 작업, 진행 중 작업 확인 |
| processing_job | UNIQUE (saved_item_id) WHERE job_type = 'ANALYZE' AND status IN ('PENDING','QUEUED','RUNNING') | 저장물당 진행 중인 ANALYZE 작업은 하나. 다시 정리 · 재분류 요청이 동시에 와도 작업이 둘 생기지 않음 (`uk_processing_job_active_analyze`) |
| processing_job | UNIQUE (saved_item_id) WHERE job_type = 'EMBED' AND status IN ('PENDING','QUEUED') | 저장물당 대기 중인 EMBED 작업은 하나. 실행 중인 작업은 묶지 않는다 (`uk_processing_job_pending_embed`) |
| chat | (member_id) | 회원의 대화. 지운 대화의 메시지도 하루 질문 수에 세므로 남긴다 (`idx_chat_member`) |
| chat | UNIQUE (member_id) WHERE deleted_at IS NULL | 살아 있는 대화는 회원당 하나 (`uk_chat_member_active`) |
| chat_message | (chat_id, id) | 메시지 순서 (`idx_chat_message_chat`) |
| chat_message | UNIQUE (chat_id) WHERE status = 'GENERATING' | 만드는 중인 답변은 대화당 하나 (`uk_chat_message_generating`) |
| chat_message_reference | PK (chat_message_id, saved_item_id) | 답변의 관련 저장물 |
| llm_usage | (member_id, created_at) | 사용자별 기간 상한 |
| llm_usage | (created_at) | 전체 기간 상한 |
| analytics.behavior_event | (event_name, occurred_at) | 이벤트별 집계 |
| analytics.behavior_event | (member_id, occurred_at) | 주간 재방문율 |

- 처리 작업 삽입은 대상을 적지 않은 `ON CONFLICT DO NOTHING`이다. 두 부분 유일 인덱스(진행 중 ANALYZE, 대기 중 EMBED)를 한 대상으로 적을 수 없어서다. 이 테이블의 유일 제약은 PK와 이 둘뿐이다. ANALYZE가 삽입되지 않으면 API가 409, EMBED가 삽입되지 않으면 이미 대기 중인 작업이 있는 것이라 실패로 보지 않는다.
- 임베딩 저장은 `ON CONFLICT (saved_item_id) DO UPDATE ... WHERE saved_item_embedding.saved_item_version < excluded.saved_item_version`. 늦게 끝난 옛 버전 작업이 새 벡터를 덮지 않는다.
- 임베딩 작업이 벡터를 지울 때는 `saved_item_version <= 결과를 저장할 때 읽은 저장물 version` 조건을 건다(`SavedItemRepository.deleteEmbeddingUpTo`). 그 뒤 다시 쓴 메모로 만든 벡터는 지우지 않는다.
- 저장물에는 카테고리별 인덱스를 두지 않는다. 현황 · 인사이트의 카테고리별 개수 · 썸네일과 카테고리 목록은 회원의 저장물로 좁힌 뒤 묶거나 걸러, 회원별 인덱스로 충분하다.
- 저장물 삽입은 `ON CONFLICT (member_id, normalized_url_hash) WHERE deleted_at IS NULL DO NOTHING`. 부분 인덱스 조건까지 적어야 동작한다. 삽입된 행이 없으면 처리 작업을 만들지 않고 기존 저장물을 "이미 저장됨"으로 돌려준다.
- 목록 페이지네이션은 (created_at, id) 커서.
- 탈퇴 처리(`member_credential.member_id`, `refresh_token.member_id`), 보관 기간이 지난 탈퇴 회원 찾기(`member.withdrawn_at`)와 로그아웃 · 탈취 감지 · 공유 시트 세션 교체(`refresh_token.family_id`, `web_family_id`)처럼 드물게 쓰는 조회에는 인덱스를 두지 않는다(결정 32). 같은 계정 회원 찾기(`member_credential`의 `member_id`와, 끊은 행까지 보는 `provider` · `provider_user_id`)는 한도를 셀 때마다 쓰지만, 같은 규모라 인덱스 없이 둔다.

### 처리 작업 상태 전이

SQS는 워커가 작업을 가져오는 방법만 대신한다. 상태·시도 횟수·실패 기록은 `processing_job`에 둔다. 메시지에는 작업 ID만 싣는다.

```mermaid
stateDiagram-v2
    [*] --> PENDING: 1 저장·다시 정리·재분류·메모 변경
    PENDING --> QUEUED: 2 발행
    PENDING --> QUEUED: 8 재발행
    QUEUED --> QUEUED: 8 재발행(시각만)
    PENDING --> RUNNING: 3 수신
    QUEUED --> RUNNING: 3 수신
    RUNNING --> RUNNING: 3 가시성 제한 시간 초과 후 재수신
    RUNNING --> DONE: 4 성공
    RUNNING --> QUEUED: 5 재시도할 수 있는 실패
    RUNNING --> FAILED: 6 재시도 불가 또는 상한
    PENDING --> FAILED: 7 남은 작업 끝내기
    QUEUED --> FAILED: 7 남은 작업 끝내기
    RUNNING --> FAILED: 7 남은 작업 끝내기
    DONE --> [*]
    FAILED --> [*]
```

상태를 바꾸는 UPDATE는 모두 아래 WHERE 조건을 붙인다. 갱신 0건이면 그 동작은 하지 않는다. 워커는 메시지를 지우고, 재발행(8)은 그 작업을 발행하지 않는다.

| # | 전이 | 누가 | WHERE 조건 | 함께 바꾸는 것 |
| --- | --- | --- | --- | --- |
| 1 | 없음 → PENDING | 저장 · 한 번에 담기 · 다시 정리 · 모두 다시 정리 · 재분류 요청 API, 메모 쓰기(EMBED), 외부 AI 전송 다시 동의와 철회로 건너뛴 분석 · 임베딩 작업의 완료(정리 전 저장물 이어 가기), 처음 정리 · 다시 정리의 최종 실패 후처리와 정리 5분 마감 예약 작업(메모 자동 분류 ANALYZE · 메모 EMBED, 아래 '정리 실패 직후 메모 자동 분류'), 마감이 지난 다시 정리를 끝낸 EMBED의 완료(메모 자동 분류 ANALYZE), 정리 전에 멈춘 저장물 이어 가기 예약 작업(ANALYZE), 한 번에 담은 것의 첫 일시적 오류(`AUTO_RETRY` ANALYZE, 아래 '자동으로 한 번 더 정리'), 벡터 재생성 예약 작업(EMBED) | 같은 저장물에 PENDING·QUEUED·RUNNING인 ANALYZE 작업이 없음. 부분 유일 인덱스 + `ON CONFLICT ... DO NOTHING`으로 막고, 삽입되지 않으면 API가 409(한 번에 담기 · 모두 다시 정리는 그 저장물만 뺀다). 다시 동의 이어 가기와 건너뛴 작업 완료 때의 다시 넣기는 저장물을 바꾸지 않고 작업만 넣으며, 삽입되지 않으면 409 없이 넘어간다(진행 중인 작업이 마무리한다). EMBED는 이 인덱스 대상이 아님. 메모 쓰기는 대기 중(PENDING·QUEUED)인 EMBED 작업이 있으면 새로 만들지 않고 200이다. 그 작업이 실행될 때 최신 메모를 읽는다 | 저장물과 한 트랜잭션. 다시 동의 때의 이어 가기는 저장물을 바꾸지 않고 작업만 따로 넣는다(저장소가 작업마다 커밋). 한 번에 담은 것은 50개씩 묶어 한 트랜잭션에서 넣고 발행은 예약 작업이 한다(`ItemWriteService.resumeInGroups`). 철회로 건너뛴 작업의 완료 때는 그 작업의 완료 트랜잭션에서, 그사이 다시 동의했으면 저장물 상태는 그대로 두고 같은 일을 다시 넣고, 아니면 처음 정리 · 다시 정리 흐름의 저장물을 정리 전으로 둔다. 최종 실패 후처리는 작업을 하나씩 따로 커밋하고, 정리 실패 변경도 그 뒤 따로 커밋한다 |
| 2 | PENDING → QUEUED | 발행자(커밋 후. 차례를 기다리는 작업은 예약 작업, 아래 '차례를 기다리는 작업') | `status = 'PENDING'` | 재발행(8)은 거꾸로 QUEUED로 먼저 바꾼 뒤 발행하므로, 그 발행이 실패하면 메시지 없이 QUEUED로 남는다. N분 뒤 재발행이 다시 잡는다 |
| 3 | PENDING·QUEUED → RUNNING | 워커(메시지 수신) | `status IN ('PENDING','QUEUED')` 또는 `status = 'RUNNING' AND status_changed_at < 앱 시계의 지금 - 가시성 제한 시간` | `attempt_count + 1`, 워커는 올린 값을 자기 차례 번호로 기억. `started_at`이 비었으면 지금으로 채우고, 묶음의 작업이면 아직 시작하지 않은 같은 묶음의 작업에도 채운다. INITIAL·RETRY·AUTO_RETRY ANALYZE면 정리 전(`PENDING`) 저장물만 `process_status = PROCESSING`(따로 커밋, 조건부 UPDATE). 실행 중에 정리 5분 마감으로 정리 실패가 된 저장물은 되돌리지 않는다. 카테고리가 있는 정리 실패 저장물의 RETRY는 바꾸지 않는다(`FAILED` 그대로). 외부 AI 로 보낼 수 없는 회원이면 바꾸지 않고, 실행할 때 동의를 통과하면 그때 바꾼다 |
| 4 | RUNNING → DONE | 워커 | `status = 'RUNNING' AND attempt_count = 내 차례 번호` | 한 트랜잭션으로: ANALYZE면 분석 결과 · 주제어 저장과 EMBED 작업 생성(커밋 뒤 발행). 재분류 대상이 아니게 된 저장물의 재분류 ANALYZE는 아무것도 저장하지 않고 끝난다. EMBED면 벡터 저장과, 저장물이 `PROCESSING`이고 이 EMBED가 정리를 마무리하면 `process_status = DONE`. 카테고리가 있는 정리 실패 저장물은 `FAILED`여도 RETRY EMBED가 마무리하고, 대기 중인 메모 변경 EMBED에 막혀 RETRY EMBED가 생기지 않았을 수 있어 가장 최근 ANALYZE가 끝난(DONE) RETRY면 다른 EMBED도 마무리한다(`fail_code`도 비운다). 그래서 다시 정리의 EMBED가 실패한 뒤 메모를 고쳐 벡터가 만들어지면 정리 완료가 된다. 실패 직후나 메모를 고칠 때 메모 자동 분류가 시작됐으면 가장 최근 ANALYZE가 그 분류라 마무리하지 않고 정리 실패로 남는다. 다시 정리의 벡터 작업이 마감(아래 정리 5분 마감)이 지나 끝나면 정리 실패(`TEMPORARY`)로 끝난다. INITIAL·RETRY·AUTO_RETRY EMBED는 마무리하고, 메모 변경 · 재분류 EMBED는 같은 저장물에 진행 중인 ANALYZE가 없을 때만 마무리한다(있으면 그 작업이 정한다. 없으면 정리의 EMBED가 대기 중인 이 EMBED에 막혀 생기지 않은 것이다). 처음 정리는 벡터가 저장된 순간 완료이고, 벡터를 만들 재료(요약 · 메모)가 없으면 벡터 없이 완료다. 결과를 저장할 때 잠그고 다시 읽은 저장물에 요약도 메모도 없으면 남아 있는 벡터를 지운다. 요약이나 메모가 있는데 벡터를 만든 것과 다르면 벡터를 저장하지 않고 `process_status`도 바꾸지 않는다(그 변경이 만든 EMBED가 저장하고 마무리한다). 외부 AI 로 보낼 수 없어 건너뛴 작업이면 결과 대신 다시 넣기 또는 정리 전으로 두기를 하고, 요약도 메모도 없는 저장물의 벡터는 이때도 지운다(아래 비동기 처리 흐름) |
| 5 | RUNNING → QUEUED | 워커(재시도할 수 있는 실패, 상한 미만) | 4와 같음 | 메시지를 지우지 않고 재시도 대기(`job.retry-delay`, 기본 15초) 뒤에 다시 받도록 SQS에 알린다(`JobQueue.retryLater`). 알리지 못하면 가시성 제한 시간 뒤 재전송 |
| 6 | RUNNING → FAILED | 워커(재시도 불가 실패, 또는 attempt_count 상한) | 4와 같음 | 메시지 삭제. INITIAL·RETRY·AUTO_RETRY ANALYZE이거나, 4의 기준으로 정리를 마무리하는 EMBED면 저장물 `process_status = FAILED`, `fail_code`(따로 커밋). 카테고리가 없으면 같은 UPDATE에서 AI가 고른 기타로 두고 `version`을 올린다(`SavedItemRepository.failProcessing`, 정리 5분 마감도 같다). 그래서 이 앱이 정리 실패로 끝낸 저장물은 모두 컬렉션에 들어간다(PRD PROCESS-02). 카테고리가 있는 정리 실패 저장물의 다시 정리는 `FAILED` 그대로 `fail_code`만 새 결과로 바뀐다. 다시 정리를 요청한 뒤 철회해 끝난 작업(`RETRY_WITHDRAWN`)은 저장물을 바꾸지 않는다. 원인이 LLM 사용량 상한이면 `DAILY_LIMIT`, 그 밖은 `TEMPORARY`. 저장물이 지워졌으면(`ITEM_DELETED`) 바꾸지 않는다. 한 번에 담은 것의 첫 일시적 오류면 정리 실패 대신 정리 전으로 두고 `AUTO_RETRY` 작업을 만든다(아래 '자동으로 한 번 더 정리') |
| 7 | PENDING·QUEUED·RUNNING → FAILED | 재분류 요청 API(S-9), 메모 쓰기(S-6), 다시 정리 API(I-3), 정리 5분 마감 예약 작업 | `status NOT IN ('DONE','FAILED')` | DLQ로 간 메시지는 앱이 처리하지 않는다(사람이 콘솔에서 본다). S-9는 재분류 중이 아닌 남은 재분류 작업(철회 · 5분 초과)을 끝내고, 0건이면(그사이 워커가 끝냄) 저장물을 다시 읽어 재분류 대상(`SavedItem.canReclassify`)이 아니게 됐을 때만 409. 5분 초과로 끝냈으면 워커의 실패 처리를 거치지 않으므로 그 자리에서 같은 조건부 UPDATE로 카테고리를 기타로 둔다. S-6은 진행 중인 메모 자동 분류 작업을 `MEMO_CLASSIFY_SUPERSEDED`로 끝내고 새 메모로 다시 만든다. 0건이면 그대로 새로 만든다. I-3도 진행 중인 메모 자동 분류 작업을 같은 코드로 끝낸다. I-3은 카테고리가 있는 정리 실패 저장물에 철회로 결과 없이 끝날 다시 정리 작업(정리 · 벡터)이 남아 있으면 `RETRY_WITHDRAWN`으로, 마감이 지난 다시 정리 작업이 남아 있으면 `PROCESSING_TIME_LIMIT`으로 끝내고 받는다. 정리 5분 마감 예약 작업은 남은 처음 정리 · 다시 정리 작업(정리 · 벡터)을 `PROCESSING_TIME_LIMIT`으로 끝내고 같은 트랜잭션에서 저장물을 정리 실패(`TEMPORARY`)로 바꾼다(아래 정리 5분 마감). 한 번에 담은 것의 첫 실패면 6과 같이 정리 전으로 두고 `AUTO_RETRY` 작업을 만든다 |
| 8 | PENDING·QUEUED → QUEUED 재발행, RUNNING은 상태 그대로 재발행 | 스케줄러 | 대상: PENDING·QUEUED가 N분 넘게 그대로(차례를 기다리는 PENDING 작업은 뺀다), 또는 RUNNING이 가시성 제한 시간 넘게 그대로. 오래된 순으로 묶음 크기만큼. PENDING·QUEUED는 `status IN ('PENDING','QUEUED') AND status_changed_at < :queuedBefore`(앱 시계의 지금 − N분)로 UPDATE하고 갱신한 작업만 발행한다. RUNNING은 UPDATE 없이 발행한다 | PENDING·QUEUED는 `status_changed_at`을 앱 시계의 지금으로. 여러 스케줄러가 겹쳐도 하나만 발행하고, 다음 N분 동안 다시 대상이 되지 않아 PENDING·QUEUED끼리는 뒤의 작업이 묶음에 들어온다. 멈춘 RUNNING은 시각을 두므로, 그것이 묶음 크기만큼 쌓이면 워커가 다시 잡아 시각을 올릴 때까지 그 뒤의 작업은 밀린다. RUNNING의 시각을 올리면 3번 조건을 넘지 못해 다시 발행한 메시지로 실행을 잡지 못하므로 그대로 둔다. 메시지가 중복돼도 3번 조건이 하나만 통과시킴 |

- 받은 메시지의 작업이 DONE·FAILED면 아무것도 하지 않고 메시지를 지운다. 저장물이 삭제돼 있으면 작업을 FAILED(`ITEM_DELETED`)로 끝낸다.
- 실패 판정의 기준은 DB `attempt_count`다. 재발행된 메시지는 SQS 수신 횟수가 0부터 다시 시작한다. SQS 최대 수신 횟수는 DB 상한보다 크게 두고, DLQ는 알람용 안전망이다.
- 재시도 여부는 실패 코드가 정한다(`JobErrorCode.retryable`). LLM 사용량 상한(`LLM_LIMIT_EXCEEDED`)처럼 재시도해도 소용없는 실패는 바로 FAILED. robots.txt가 막은 주소, HTML이 아닌 응답, 넘김이 너무 많은 주소, 사설망 주소, 읽지 못했거나 글이 없는 인스타그램 게시물은 실패가 아니라 본문 없이 진행한다. 원문에 접근할 수 없는 링크(`LINK_NOT_FOUND`, `LINK_BLOCKED`, 노션 비공개)도 실패가 아니다. 수집 수준을 `LINK_MEMO`로 바꿔 링크만 저장된 자료로 끝내고, 전에 원문을 읽은 저장물이면 그때의 결과(제목 · 요약 · 주제어 · 수집 수준)를 지키고, 카테고리는 AI가 고른 기타일 때만 바꾼다.
- 가시성 제한 시간 > 링크 수집 타임아웃 × 2(인스타그램 게시물은 대표 이미지도 받는다) + LLM 타임아웃 × 2(Claude 소진 시 Gemini 재호출) + S3 올리기 + 여유. 값은 [deployment.md](deployment.md)에 있다(가시성 제한 시간 5분, DB 시도 상한 3, SQS 최대 수신 5, 재발행 10분).
- 카테고리 직접 고르기는 `process_status`가 DONE · FAILED일 때만 허용한다(정리 전 · 정리 중이면 409). 처리 작업을 만들지 않는다. UPDATE는 `category` · `category_source = USER`를 바꾸고 `category_data`를 비우고 `version`을 올린다. 재분류 중에 고르면 고른 값을 따르고 재분류 결과는 버린다(아래 `version` 규칙).
- 다시 정리 API(I-3)는 `process_status`가 FAILED이고 진행 중인 처음 정리 · 다시 정리 ANALYZE 작업이 없을 때만 허용한다(아니면 409). 메모 자동 분류(`MEMO_CLASSIFY`) 중이면 그 작업을 끝내고(`MEMO_CLASSIFY_SUPERSEDED`) 받는다. 정리 작업은 저장물마다 하나만 진행하기 때문이다(정리 작업 유일 인덱스). 끝낸 메모 자동 분류는 이어 가지 않아, 고친 메모로 다시 분류하려면 메모를 다시 고친다. 원문 접근 제한(`ACCESS_DENIED`)과 정리 한도로 실패한 날(`DAILY_LIMIT`)도 409다. 정리에 실패하면 기타라도 카테고리가 있어 아래 '카테고리가 있는 정리 실패 저장물'로 다시 정리한다. 카테고리가 없는 정리 실패는 배포하는 동안이나 앱을 되돌린 동안 옛 앱이 만든 것뿐이고, 받아들이면 한 트랜잭션에서 저장물을 정리 전(PENDING)으로 되돌리고 `fail_code`를 비운 뒤(`version` · 카테고리 · 메모는 그대로) ANALYZE · `RETRY` 작업을 넣는다. 수집부터 처음부터 다시 한다. 벡터 만들기만 실패했고 카테고리가 AI가 고른 기타가 아니면 벡터만 다시 만든다(아래).
- 카테고리가 있는 정리 실패 저장물(`SavedItem.keepsCollectionOnRetry`)은 다시 정리를 받아도 정리 전으로 되돌리지 않고 `FAILED` · `fail_code` 그대로 작업만 넣는다. 컬렉션에 남고 정리 상태 목록에는 나오지 않는다(spec `be/api-import.md` I-3). 워커는 실행할 때의 저장물로 이 경우를 알아본다. 정리 중으로 바꾸지 않고, 원문 결과(제목 · 요약 · 주제어)를 저장한다. 카테고리 · 출처 · 카테고리 정보는 AI가 고른 기타일 때만(`SavedItem.hasReclassifiableCategory`, 정리 실패로 된 기타와 메모 자동 분류의 기타) 새로 찾은 것으로 바꾸고, 기타가 아닌 카테고리와 직접 고른 카테고리는 그대로 둔다. 분류할 내용이 없으면 기타로 남는다. 벡터 만들기만 실패한 저장물(바로 앞의 처음 정리 · 다시 정리 ANALYZE 작업이 `DONE`, `findProcessingAnalyzeBefore`)은 원문 결과가 이미 있으므로 수집 · 분석을 건너뛰고 RETRY EMBED만 만든다. AI가 고른 기타는 여기서 빼고 처음부터 다시 정리한다. 새 카테고리를 찾아야 하기 때문이다. 이때도 RETRY ANALYZE 작업은 만들어, 하루 횟수 · 요청 시각 · 5분 마감이 그대로다. 성공하면 RETRY EMBED가 `DONE`으로 바꾼다. 분석이 실패하면 `fail_code`만 바뀐다. 분석이 끝난 뒤 벡터가 실패하면 앞 단계가 저장한 원문 결과와 새 카테고리는 남고 정리 실패다. 다시 정리하는 중(`RetryProgress`)은 다시 정리가 이어지는 중이고 그 요청부터 외부 AI 전송 동의를 줄곧 유지한 것이다(PRD 4-1 '정리 실패 · 카테고리 있음'의 버튼 로딩). 이어지는 중은 진행 중인 RETRY 작업(ANALYZE · EMBED, `findActiveRetry`)이 있거나, 가장 최근 정리 작업이 끝난 RETRY ANALYZE이고 진행 중인 EMBED가 있는 것이다(`existsActiveEmbed`). 뒤의 경우는 RETRY EMBED가 대기 중인 메모 벡터 작업에 막혀 생기지 않고 그 작업이 다시 정리를 마무리하는 때다(`embedFinishesProcessing`). 이렇게 마무리하는 메모 벡터 작업도 그 다시 정리를 요청한 뒤 동의를 줄곧 유지했을 때만 정리 완료 · 실패 원인을 바꾼다. 다시 정리하는 중이면 메모를 고쳐도 메모 자동 분류를 만들지 않는다(가장 최근 정리 작업이 메모 자동 분류가 되면 메모 벡터 작업이 다시 정리를 마무리하지 못한다). 상세 `retry=IN_PROGRESS`, 카드 `retryable=false`, I-3 409가 이 기준을 쓴다. 상태를 따로 저장하지 않고 처리 작업으로 정한다. 철회했으면 다시 동의했어도 다시 정리하는 중이 아니고, 워커도 실행할 때와 결과를 저장하기 전에 같은 기준으로 보고 결과 없이 끝낸다(`RETRY_WITHDRAWN`, 다시 시도하지 않음). 이어 가지 않으며 쓴 횟수는 그대로다(PRD COMMON-03). 벡터 단계에서 철회하면 앞 단계가 저장한 원문 결과와 새 카테고리는 남는다. 철회 뒤 다시 동의하고 I-3을 부르면 남은 작업을 끝내고 받는다.
- **정리 5분 마감**(spec `be/api-import.md` 2절): 처음 정리 · 다시 정리는 시작하고 5분(`item.processing-deadline`, `ProcessingDeadline`) 안에 정리 완료가 되지 않거나, 요청하고 1시간(`item.processing-start-deadline`) 안에 시작하지 못하면 정리 실패(`TEMPORARY`)다. 5분은 작업의 `started_at`부터 잰다. 묶음은 그 묶음에서 하나가 처음 시작한 때다. 재시도와 벡터 단계는 5분에 들고, 시작하기 전에 기다린 시간은 들지 않는다. 외부 AI 로 보낼 수 없는 회원(철회로 멈춤)은 마감에 걸리지 않고, 다시 동의하면 마지막 동의 시각(`Member.aiTransferAllowedSince`)부터 5분과 1시간을 다시 잰다. 자동 재시도는 시도 3번이고, 재시도 대기(`job.retry-delay`)는 15초라 시도마다 응답 제한 시간을 다 써도 3번이 5분 안에 끝난다. 인스타그램 게시물은 썸네일 복사 시간이 더 들어 넘길 수 있다([deployment.md](deployment.md) `JOB_RETRY_DELAY`). 마감은 예약 작업(`ProcessingDeadlineScheduler`, 5초)이 한다. 후보는 정리 중 저장물과, 진행 중인 정리 · 벡터 작업이 5분 전에 시작했거나 시작하지 못하고 1시간이 된 저장물이다. 처음 정리 · 다시 정리의 벡터 작업은 정리 작업의 시작 시각을 물려받는다. 끝난 처음 정리 · 다시 정리를 이어받은 메모 변경 · 재분류 벡터 작업은 그 정리 작업을 시작한 때로 잰다. 그 정리 뒤 먼저 끝난 벡터 작업이 있으면 이어받은 것으로 보지 않고 만든 때로 잰다(이유와 한계는 `findSavedItemIdsWithActiveProcessing` KDoc). 저장물마다 한 트랜잭션에서 남은 처음 정리 · 다시 정리 작업(정리 · 벡터)을 `PROCESSING_TIME_LIMIT`으로 끝내고(작업 행 → 저장물 행 순서로 잠근다) 정리 완료가 아니면 정리 실패로 바꾼다. 카테고리가 없으면 다른 정리 실패처럼 AI가 고른 기타로 두고, 메모가 있고 카테고리가 AI가 고른 기타면 메모 자동 분류를 시작한다(아래 '정리 실패 직후 메모 자동 분류'). 끝낸 작업의 늦은 결과는 차례 번호 조건(`JobCompletionService.complete`)에 걸려 저장되지 않고, 실행 중이던 정리 작업도 정리 실패가 된 저장물을 정리 중으로 되돌리지 않는다(상태 전이 표 3번). 워커는 이 밖에는 마감을 보지 않아, 5분이 지나고 예약 작업이 돌기 전(최대 5초)에 끝난 정리 중 저장물의 결과는 저장된다. 메모 변경 · 재분류 벡터 작업은 끝내지 않는다. 대신 벡터 작업은 정리 실패 저장물의 다시 정리가 마감을 지났으면 벡터만 저장하고, 성공하든 실패하든 정리 완료가 아니라 정리 실패(`TEMPORARY`)로 끝낸다(`EmbedJobHandler`). 메모 변경 · 재분류의 벡터 작업은 마감 전에 만들어진 것만 이렇게 끝낸다. 마감 뒤에 메모를 고쳐 만든 벡터 작업은 새 요청이라 정리 완료로 되살린다. 다시 정리를 넘겨받은 메모 벡터 작업이나 예약 작업과 엇갈려 새로 생긴 다시 정리 벡터 작업이 마감으로 정리 실패가 된 저장물을 나중에 정리 완료로 바꾸지 않게 하고, 예약 작업보다 먼저 끝나 예약 작업이 다시 보지 않게 된 저장물이 예전 실패 원인에 남지 않게 하려는 것이다. 정리 전 저장물은 진행 중인 정리 작업이 있을 때만(없으면 철회로 멈췄거나 이어 가기 예약 작업을 기다리는 것), 카테고리가 있는 정리 실패 저장물은 다시 정리하는 중일 때만 대상이고, 뒤의 경우는 실패 원인만 `TEMPORARY`로 바뀌고 컬렉션에 남는다. 상세 · 카드의 다시 정리하는 중(`isRetryInProgress`)도 5분이 지나면 아니다. 화면이 5초마다 정리 상태를 읽으므로 예약 작업도 5초 간격이다. 끝낸 저장물은 로그(`정리 5분 마감으로 끝낸다`)에 저장물 번호 · 플랫폼 · 단계만 남긴다.
- **차례를 기다리는 작업**: SQS에는 순서가 없어, 수백 개를 한꺼번에 발행하면 하나씩 담은 링크가 그 뒤에서 기다린다. 그래서 한 번에 담기(I-7) · 모두 다시 정리(S-14) · 다시 동의한 뒤 한 번에 담은 것의 이어 가기는 정리 작업을 50개씩 묶어(`group_id`) 만들기만 하고, 예약 작업(`WaitingJobScheduler`, 1초)이 조금씩 발행한다(`ProcessingJobService.publishWaiting`).
  - 큐와 워커에 한꺼번에 올려 두는 수는 `job.waiting-in-flight`(6)다. 이어진 벡터 작업도 센다. 끝난 만큼 다음 주기에 올린다. 하나라도 발행하지 못하면 그 주기는 거기서 멈춘다. 간격으로 도는 예약 작업은 스레드 하나를 나눠 써서, 큐 응답을 기다리는 동안 정리 마감과 멈춘 채팅 답변 정리까지 밀리기 때문이다.
  - 처리하던 묶음의 작업이 벡터까지 모두 끝나야 다음 묶음으로 넘어간다. 묶음은 회원을 나누지 않고 먼저 만든 것부터다.
  - 하나씩 요청한 작업이 아직 시작하지 못하고 기다리면 그 주기에는 올리지 않는다. 1분 넘게 기다린 것은 메시지를 잃은 것일 수 있어 보지 않는다. 이미 올린 것은 멈추지 않는다.
- **자동으로 한 번 더 정리**(PRD IMPORT-03, `core/item/AutoRetry.kt`): 한 번에 담은 저장물의 정리가 일시적 오류(5분 마감 · 1시간 안에 시작하지 못함 포함)로 끝나면, 정리 실패 대신 정리 전(`PENDING`)으로 두고 `AUTO_RETRY` 작업을 만든다. 저장물마다 한 번이고, 한도로 실패한 것과 하나씩 담은 것은 하지 않는다. 다시 정리 횟수에 세지 않는다.
  - 작업의 `created_at`을 30분 뒤로 두어, 발행할 때와 1시간을 세기 시작하는 때를 컬럼 하나로 정한다. 정리 상태 카드의 `requestedAt`에는 쓰지 않는다. 때가 되면 위 '차례를 기다리는 작업'이 묶음 뒤의 남는 자리에 올린다.
  - 실패 후처리와 정리 마감이 겹쳐도 하나만 만든다. 늦게 온 쪽도 정리 실패로 바꾸지 않는다.
- 하루 다시 정리 수는 그 회원의 저장물에 한국 시간 오늘 만든 다시 정리(ANALYZE · `RETRY`) 작업 수다. 모두 다시 정리(S-14)는 요청 하나가 만든 작업의 `created_at`이 같아, `group_id`가 있는 작업은 시각마다 한 번으로 센다. 받아들인 요청만 세고, 지운 저장물의 작업도 센다. 워커의 자동 재시도는 같은 작업을 다시 시도하고, 다시 동의 이어 가기와 정리 전에 멈춘 저장물 이어 가기(예약 작업)는 처음 정리(INITIAL)로 넣으므로 세지 않는다.
- 정리 한도로 실패한 날은 저장물의 마지막으로 LLM 사용량 상한(`last_error_code = LLM_LIMIT_EXCEEDED`)으로 실패한 작업이 끝난 시각(`completed_at`)의 한국 날짜다. 카테고리만 고르는 자동 분류 정리 작업(재분류 · 메모 자동 분류)은 처리 상태 · 실패 원인을 바꾸지 않아 빼고, 그 밖의 작업 종류 · 사유는 보지 않는다. 정리를 마무리하는 작업이면 정리 · 벡터, 처음 정리 · 메모 변경 어느 것이든 저장물을 정리 한도 실패로 만들 수 있기 때문이다. 이 실패는 재시도 없이 전이 6으로 끝난다. 컬럼을 두지 않고 `idx_processing_job_saved_item`을 탄다.
- 재분류 요청(S-9)은 `process_status`가 DONE이고 AI가 고른 기타인 저장물('링크만' 포함)이면서, 마지막 분류 뒤에 메모를 쓰거나 고친 저장물만 받는다(`SavedItem.canRequestReclassify`, 아니면 409). 마지막 분류 시각은 저장물의 가장 최근 정리(ANALYZE) 작업(가장 나중에 만든 작업. 생성 시각은 요청을 받은 시각이라 동시에 온 요청에서는 순서가 뒤집힐 수 있어 ID로 고른다)이 끝난 시각이고, 진행 중이면 제한 시각이다(`ReclassifyTimeLimit.lastClassifiedAt`). 제한 시각(`ReclassifyTimeLimit.endsAt`)은 재분류면 요청하고 5분, 메모 자동 분류면 시작하고 5분(아직 시작하지 않았으면 요청하고 1시간)이다. 자동 분류(재분류 · 메모 자동 분류)는 제한 시각이 되면 끝난 것이라, 워커가 그 뒤에 실패로 끝내도 그 시각을 넘기지 않는다. 늦게 끝난 작업이 그사이 고친 메모를 "고치지 않음"으로 만들지 않게 하려는 것이다. 동의 철회로 결과 없이 끝난 자동 분류와 대상이 아니게 되어 끝난 메모 자동 분류(`MEMO_CLASSIFY_NO_RESULT`)는 분류로 세지 않는다. 그 요청을 받을 때 이미 앞 분류 뒤에 쓴 메모가 있었기 때문이다. 메모를 지운 것은 고친 것이 아니다(`memo_written_at`을 바꾸지 않음). 재분류 작업은 ANALYZE · `CATEGORY_CHANGED`이고, 이 사유의 작업은 재분류 요청만 만든다. INITIAL · RETRY가 아니라 화면 상태를 바꾸지 않아, 재분류 중에도 `process_status`는 DONE이다. 분석이 끝나면 다른 ANALYZE처럼 EMBED 작업이 이어진다. 분류할 재료가 없으면(분석기를 부르지 않음) 지금 카테고리를 그대로 둔다. 재분류 작업은 실행할 때 저장물이 아직 재분류 대상인지 다시 보고, 그사이 카테고리를 직접 골랐으면 수집 · 분석 없이 아무것도 저장하지 않고 끝낸다(재분류 결과를 버림). 결과 저장 때 `version`이 어긋나 다시 실행되는 때도 같다.
- 재분류 중인지는 저장물에 진행 중(PENDING · QUEUED · RUNNING)인 재분류 작업이 있고 저장물이 아직 재분류 대상인지로 본다. 카테고리를 직접 골랐으면 작업이 남아 있어도 재분류 중이 아니다. 요청부터 끝날 때까지 외부 AI 전송 동의를 유지하지 않은 회원의 작업(`ReclassifyTimeLimit.endsByWithdrawal`, `Member.keptAiTransferConsent`)과, 요청하고 5분(`ReclassifyTimeLimit`)이 지난 작업도 재분류 중이 아니다. 앞의 것은 결과 없이 끝날 작업이고(다시 동의해도 이어 가지 않음), 뒤의 것은 끝난 재분류(분류 중 오류)다. 철회를 먼저 본다. 끝날 때는 5분이 지났으면 5분이 되는 시각, 아니면 지금이다. 5분이 지난 뒤의 철회는 이미 끝난 재분류를 바꾸지 않는다. 상세(S-3)와 정리 상태 카드가 같은 기준(`ReclassifyProgress`)을 쓴다. 컬럼을 두지 않는다. 진행 중인 자동 분류 작업 조회(재분류 · 메모 자동 분류)는 `uk_processing_job_active_analyze`를, 상세의 가장 최근 정리 작업 조회(끝난 작업 포함)는 `idx_processing_job_saved_item`을 탄다. 하루 재분류 수는 그 회원의 저장물에 한국 시간 오늘 만든 재분류 작업(`CATEGORY_CHANGED`) 수다. 받아들인 요청을 세므로 카테고리를 찾았는지, 저장물을 지웠는지와 관계없다. 메모 자동 분류(`MEMO_CLASSIFY`)는 세지 않는다.
- 상세(S-3)의 마지막 재분류 결과(`reclassifyResult`)는 자동 분류 대상(정리 완료면 AI 기타, 정리 실패면 직접 고르지 않은 것, `SavedItem.isAutoClassifyTarget`)일 때만 가장 최근 정리 작업으로 정한다(`ReclassifyProgress`). 그 작업이 자동 분류 작업(재분류 · 메모 자동 분류)이 아니면 결과가 없다. 끝난 작업(DONE)이면 기타를 찾았어도 결과가 없다. 못 찾음(`NOT_FOUND`)은 카테고리가 없을 때만 주는 값이라, 옛 앱이 카테고리 없이 정리를 끝낸 저장물에만 나온다. 실패한 작업이거나 제한 시각이 지나도 진행 중이면 분류 중 오류(`ERROR`)다. 철회로 결과 없이 끝났거나(`RECLASSIFY_WITHDRAWN`) 끝날 작업이면 결과가 없다. 대상이 아니게 되어 끝난 메모 자동 분류(`MEMO_CLASSIFY_NO_RESULT`)도 카테고리가 있으면 결과가 없고, 없으면 못 찾음이다. 대상이 아니면(직접 고른 카테고리, 정리 완료 저장물의 기타가 아닌 AI 카테고리) 읽지 않고 결과가 없다. 결과가 `ERROR`면 상세의 카테고리는 기타다.
- 자동 분류(재분류 · 메모 자동 분류)가 오류로 끝나면(시도 3번 뒤 실패, 제한 시각 지남) 워커의 실패 처리(`AnalyzeJobHandler.onFailed`)가 카테고리를 AI가 고른 기타로 둔다(PRD PROCESS-02 '자동 분류 오류'). 조건부 UPDATE로 직접 고른 카테고리는 덮지 않고, 철회로 결과 없이 끝났거나, 대상이 아니게 되어 끝났거나(`MEMO_CLASSIFY_NO_RESULT`), 새 메모로 대신한 작업은 그대로 둔다. 요청부터 실패까지(제한 시각을 넘었으면 그 시각까지) 철회한 적이 있으면 다른 오류로 실패했어도 결과 없이 끝난 것으로 보고 그대로 둔다(상세의 `ReclassifyTimeLimit.withdrewBefore`와 같은 기준). 실패를 기록한 뒤 후처리 전에 같은 저장물에 더 나중 정리 작업이 생겼으면 그 작업이 결과를 정하므로 그대로 둔다. 작업 실패와 기타 저장은 한 트랜잭션이 아니다. 작업을 실패로 커밋한 뒤 후처리(`onFailed`)에서 저장하므로, 그 저장이 실패하면 상세는 기타로 보이지만 저장물의 카테고리는 그대로 남는다. 처리 상태를 정리 실패로 바꾸는 후처리와 같은 방식이다. 예약 작업을 두지 않아, 워커가 작업을 다시 잡기 전에는 저장이 늦을 수 있다. 상세는 결과가 `ERROR`면 워커가 저장하기 전에도 기타로 보인다. 정리 실패 저장물은 정리 실패가 될 때 이미 카테고리가 있어 분류하기 전에도 컬렉션에 있다(상태 전이 표 6번). 결과를 담는 컬럼을 두지 않고 작업 행의 상태와 오류 코드로 정한다.
- 메모가 있고 카테고리가 없거나 AI가 고른 기타인 저장물이 처음 정리 · 다시 정리에 실패하면 실패 원인과 상관없이 실패 직후 그 메모로 자동 분류한다(PRD PROCESS-02, spec `be/api-import.md` 2절, `SavedItem.classifiesMemoOnFailure`). 내용 정리는 끝났고 벡터만 실패해도 같다. 워커의 실패 처리(`AnalyzeJobHandler.onFailed`, 정리를 마무리하는 벡터 작업이면 `EmbedJobHandler.onFailed`)가 메모 자동 분류 작업과 메모 벡터 작업(`MEMO_CHANGED`)을 먼저 만들고 정리 실패로 바꿔(`failAndClassifyMemo`), 상세가 처음 정리 실패로 보일 때 이미 분류 중이다. 만든 작업은 서비스가 바로 발행한다. 재발행(10분)에 맡기면 그만큼 분류가 늦기 때문이다. 그 뒤는 메모를 써서 시작한 메모 자동 분류와 같다. 두 작업은 따로 만들어 하나를 만들다 실패해도 다른 하나는 발행하고, 작업을 만들다 실패해도 정리 실패로는 바꾼다. 작업 생성과 정리 실패 변경은 한 트랜잭션이 아니다(정리 실패 변경도 후처리라 따로 커밋된다). 정리 5분 마감으로 정리 실패가 된 저장물도 메모 자동 분류를 시작한다. 마감은 워커의 실패 처리를 거치지 않아, 예약 작업(`ItemWriteService.failOverdueProcessing`)이 정리 실패로 바꾸는 트랜잭션에서 두 작업을 함께 만들고 커밋 뒤 발행한다. 마감이 지난 다시 정리를 벡터 작업이 예약 작업보다 먼저 끝내면, 메모가 든 벡터는 이미 저장했으므로 메모 자동 분류 작업만 이어서 만든다. 하루 한도나 LLM 장애로 정리에 실패하면 메모 자동 분류도 같은 이유로 실패해 기타로 남고, 그 뒤 다시 정리가 성공하거나 메모를 고치면 새로 찾은 카테고리로 바뀐다. 하루 한도는 서비스가 정한 한도라 spec(원인과 상관없이 분류)대로 둔다.
- 재분류 작업은 실행할 때와 결과를 저장하기 전에, 먼저 요청부터 끝날 때까지 외부 AI 전송 동의를 유지했는지(5분 안이면 지금 보낼 수 있는지 포함), 다음으로 요청하고 5분이 지났는지 본다. 5분이 지난 뒤의 철회는 보지 않는다. 앞의 것이면 결과 없이(`RECLASSIFY_WITHDRAWN`), 뒤의 것이면 시간 초과(`RECLASSIFY_TIME_LIMIT`)로 분석 · 저장 없이 다시 시도하지 않는 실패로 끝난다. 저장하기 전의 동의 확인은 회원 행을 잠그지 않고 읽는다. 완료 트랜잭션은 작업 행을 먼저 바꾸고 S-9는 회원 행을 잠근 뒤 작업 행을 바꿔, 잠그면 서로 기다리다 교착될 수 있기 때문이다. 그래서 결과를 저장하는 순간과 겹쳐 커밋된 철회는 놓칠 수 있고, 그때는 결과가 저장된다. 재분류는 화면 상태(처리 상태 · 실패 원인)를 바꾸지 않는다. 오류로 끝나면 카테고리만 AI가 고른 기타가 되고(위 자동 분류 오류), 철회로 결과 없이 끝나면 저장물은 그대로다.
- 결과 저장은 작업 시작 때 읽은 `version`으로 하는 조건부 UPDATE(`WHERE id = ? AND version = ? AND deleted_at IS NULL`, `version + 1`, `updated_at` 갱신). 삭제는 `version`을 올리지 않으므로 `deleted_at` 조건을 함께 건다. 저장할 때 엔티티를 새로 읽어 필드를 복사하지 않는다.
- `version`이 어긋나면 다시 읽어, 삭제됐으면 `ITEM_DELETED`로 끝내고, 아니면 다시 시도할 실패(`ITEM_VERSION_CONFLICT`)로 돌려 다음 실행이 새로 읽은 저장물로 다시 분석한다. 재분류 작업은 새로 읽은 저장물이 재분류 대상이 아니면 분석하지 않고 끝난다. 분석 결과는 사용자가 정한 값(`category_source = USER`인 `category`, `memo`)을 덮지 않는다.
- 정리가 끝난 저장물의 임베딩 실패는 화면 상태를 바꾸지 않는다. 처음 정리 중(`PROCESSING`)에 벡터를 끝내 만들지 못하면 정리 실패로 끝낸다. 그대로 두면 정리 중에서 멈추기 때문이다.
- 재분석도 링크를 다시 수집한다(본문을 저장하지 않으므로). 카테고리를 직접 고르면 다시 분석하지 않는다.
- LLM 사용량은 호출마다 별도 커밋으로 기록한다. 상한은 호출 전 합계로 검사하는 느슨한 상한이다.
- 상태가 마지막으로 바뀐 지 30초가 지난 GENERATING 메시지는 FAILED로 본다(아래 채팅 · 저장물 구현 규칙).

### 구현 규칙

- 외부에서 온 값은 저장 전에 자른다(제목 500자, 주제어 50자). 이미지 주소가 2048자를 넘으면 NULL.
- 주제어 교체: 중복 제거 → 기존 삭제 → flush → 삽입. Hibernate는 한 flush에서 INSERT를 DELETE보다 먼저 실행한다.
- 카테고리 enum 이름은 배포 후 바꾸지 않는다. 바꾸거나 빼려면 데이터 마이그레이션이 먼저다. 화면 표시 이름은 자유롭게 바꿔도 된다.
- 임베딩 엔티티 필드는 `ByteArray`. `@Lob`을 쓰지 않는다.
- 상태 전이와 결과 저장은 저장소 전용 메서드(JPQL 또는 네이티브 UPDATE)로 하고 갱신 행 수를 돌려준다. 네이티브 UPDATE는 `version + 1`, `updated_at`을 직접 넣는다.

### 채팅 · 저장물 구현 규칙

채팅, 링크 저장, 컬렉션 조회, 확인 · 북마크, 임베딩 스토리가 지킬 규칙이다.

**채팅**

- 서비스는 셋이다. 서비스는 기능당 하나로 시작한다는 규칙의 예외이고, 이유는 아래와 같다.
  - `ChatService`: C-1 ~ C-5. 진입점이 부르는 서비스다.
  - `ChatWriteService`: 대화를 잠그고 함께 바꾸는 트랜잭션(질문 · 다시 묻기 · 새 대화). 실행기 시작을 커밋 뒤로 빼려고 나눴다. 같은 빈 안에서 부르면 `@Transactional`이 걸리지 않는다(`JobCompletionService`와 같은 이유).
  - `ChatAnswerService`: 답변 만들기와 30초 실패 처리. `ChatService`가 실행기(`ChatAnswerRunner`)를 부르고 실행기가 답변 만들기를 부르므로, 한 클래스에 두면 서로를 의존한다.
- 질문과 답변 두 행은 한 트랜잭션으로 넣는다(`ChatWriteService`). 그 트랜잭션에서 회원의 살아 있는 대화 행을 `for update`로 잠근다. 대화가 없으면 `insert … on conflict do nothing`으로 만든 뒤 잠가, 동시에 와도 대화는 하나만 생긴다. 새 대화 시작과 다시 묻기도 같은 행을 잠근다.
- 답변을 만드는 동안에는 새 질문을 보내거나 새 대화를 시작할 수 없다(409). 새 대화 시작이 동시에 두 번 오면 뒤의 요청은 지울 대화가 없어 그대로 성공한다.
- 답변은 커밋 뒤 같은 프로세스에서 비동기로 만든다(`ChatAnswerRunner`, 작업 큐를 거치지 않는다). 동시에 만드는 수는 `chat.answer-concurrency`를 넘지 않고, 넘은 답변은 칸이 빌 때까지 기다린다. 실행기는 `WORKER_ENABLED`와 상관없이 켠다(4장). 웹은 답변을 폴링한다.
- 답변 만들기(`ChatAnswerService`)는 질문 벡터로 내 저장물을 찾고(`ItemSearchService.searchRelated`), 기준값(`item.search.min-similarity`)을 넘는 것이 없으면 LLM을 부르지 않고 관련 저장물 없음 문구(`ChatAnswer.NOT_FOUND_CONTENT`, PRD 4-4 확정 문구)로 답한다. 있으면 관련도순 최대 5개를 답변기(`ChatAnswerer`, `infra/external/llm`의 `LlmChatAnswerer`)에 준다. 검색과 답변기는 트랜잭션 밖에서 부른다.
- 담은 정보의 개수 · 순서를 묻는 질문("몇 개 담았어?", "가장 최근에 담은 거")은 질문 벡터와 LLM을 부르지 않고 정해진 문구(`ChatAnswer.COUNT_ORDER_CONTENT`)로 답한다. 내용이 비슷한 저장물 최대 5개만 보는 방식으로는 맞는 답을 줄 수 없어서다. 판정은 문장 규칙(`ChatCountOrderQuestion.kt`)이고, 애매하면 다른 질문처럼 찾아서 답한다. 다른 답변처럼 하루 질문 한도에 센다.
- 검색은 회원의 지우지 않은 저장물의 벡터만 읽고(`SavedItemRepository.findEmbeddings`, 저장물 행과 조인) 코사인 유사도를 앱에서 계산한다. 다른 회원의 저장물과 지운 저장물은 나오지 않는다.
- 하루 질문 한도를 넘었거나 LLM 사용량 상한(`LLM_LIMIT_EXCEEDED`)에 걸린 답변은 `LIMIT_EXCEEDED`, 그 밖의 실패는 `ERROR`로 끝낸다. 결과 저장(`complete`)이 예외를 내도 `ERROR`로 끝낸다. 실행기가 멈출 때 칸을 기다리던 답변도 30초를 기다리지 않고 `ERROR`로 끝낸다(`ChatAnswerService.abandon`). 만들던 답변을 최대 10초 기다린 뒤라, 그 전에 프로세스가 내려가면 30초 실패 처리로 끝난다.
- 질문 벡터를 받은 뒤 답변기를 부르기 전에 그 대화에 30초 실패 처리를 돌리고 답변이 아직 `GENERATING`이고 같은 시도인지 다시 본다. 아니면 답변기를 부르지 않는다.
- 답변을 저장할 때는 `chat_message`를 `status = 'GENERATING' and attempt = :받은 번호` 조건으로 먼저 갱신하고, 1건일 때만 같은 트랜잭션에서 관련 저장물을 넣는다. 0건이면 버려진 시도로 보고 결과를 버린다. 스스로 실패 처리할 때도 같은 조건을 쓴다.
- 30초 실패 처리는 조회 없이 UPDATE 한 문장으로 한다: `where status = 'GENERATING' and updated_at < now() - make_interval(secs => :staleSeconds)`. 30초는 `ChatAnswerService.STALE_AFTER` 하나에 두고 저장소 구현이 파라미터로 넘긴다. 가짜 구현도 같은 값을 쓴다. 시각은 DB 기준이다. 예약 작업(`ChatStaleAnswerScheduler`)이 모든 대화에 돌리고, 채팅 화면 불러오기(C-1) · 답변 하나(C-3)를 읽을 때와 질문(C-2) · 다시 묻기(C-4) · 새 대화(C-5) 전에도 그 대화에 돌린다. 예약 작업이 꺼져 있어도 멈춘 답변이 응답에 `GENERATING`으로 남거나 409를 계속 내지 않게 하기 위해서다.
- 답변 하나의 외부 호출 응답 타임아웃 합은 30초보다 짧게 둔다. 질문 벡터 `gemini.query-embedding-timeout`(기본 3초, `GEMINI_QUERY_EMBEDDING_TIMEOUT`) + 답변 LLM `llm.chat-timeout`(기본 12초) × 2(Claude 소진 시 Gemini 재호출) = 27초다. 연결 타임아웃(호출마다 3초)과 실행 칸 대기는 이 합에 들지 않는다. 칸 대기가 길어 30초가 지나면, 관련 저장물이 있는 답변은 답변기 호출 전 확인에서 멈춘다. 관련 저장물이 없는 답변과 개수 · 순서 질문의 답변은 확인 없이 각자의 정해진 문구로 저장한다(LLM 을 부르지 않는다). 그 전에 30초 실패 처리가 돌았으면 조건부 저장이 0건이라 결과를 버린다.
- LLM이 돌려준 저장물 번호는 검색으로 찾은 후보 안에 있는 것만 저장한다.
- 다시 묻기는 새 행을 만들지 않는다. 대화의 마지막 메시지가 `ERROR` 실패일 때만, 그 행을 `GENERATING`으로 되돌리고 `attempt`를 1 올리고 관련 저장물 행을 지운다. `LIMIT_EXCEEDED`에는 다시 묻기가 없다. 다시 물을 때 하루 한도를 넘었으면 그 답변을 `LIMIT_EXCEEDED`로 끝낸다.
- 하루 질문 수는 `role = 'ASSISTANT'`이고 `status in ('DONE', 'GENERATING')`인 행을 센다. 지운 대화의 메시지도 센다. 날짜는 답변 행을 만든 시각(`created_at`)으로 정하고, 경계는 앱에서 한국 시간 자정으로 계산해 넘긴다. 한도는 하루 30개(`ChatDailyLimit.LIMIT`)이고, 넘으면 질문은 저장하되 답변을 `LIMIT_EXCEEDED`로 끝낸다(`ChatWriteService`). 다시 묻기는 같은 행을 쓰므로, 어제 실패한 답변을 오늘 다시 물어 받으면 어제 몫으로 센다.
- 버려진 시도의 LLM 호출도 `llm_usage`에 기록한다. 질문 벡터 호출(`EMBED`)에도 `chat_message_id`를 채운다.
- 찾은 저장물 중 답변에 쓴 것이 하나도 없으면 같은 관련 저장물 없음 문구만 저장하고 관련 저장물 행은 넣지 않는다.

**저장물**

- 링크 저장(I-1)은 서비스 둘로 한다. `ItemWriteService`가 한 트랜잭션에서 회원 행을 `for update`로 잠그고, 약관 동의 → 입력값 → 같은 링크 → 일주일 한도 순으로 판정한 뒤 저장물과 첫 정리 작업(ANALYZE · INITIAL)을 넣는다. `ItemService`가 커밋 뒤에 작업을 발행한다. 같은 빈 안에서 부르면 `@Transactional`이 걸리지 않아 나눴다(`ChatWriteService`와 같은 이유). 발행이 실패해도 저장은 성공이고, 멈춘 작업 재발행이 다시 보낸다.
- 회원 행을 잠그는 것은 같은 회원의 저장이 동시에 와도 일주일 한도를 넘기지 않기 위해서다. 같은 링크가 동시에 오는 경우는 유일 인덱스(`ON CONFLICT`)로도 막힌다.
- 이번 주 저장 수는 그 회원이 한국 시간 월요일 00:00부터 만든 링크 저장물 수다. 이미지는 같은 기준으로 따로 센다. 지운 저장물도 센다. 저장할 때의 한도 판정과 남은 한도(I-4)는 `ItemWriteService`의 같은 함수(`linksSavedThisWeek`, `imagesSavedThisWeek`)로 센다. 한도 값은 `item.limit.*`(application.yml)이다.
- 이미 담은 링크 확인(I-6)은 링크 저장(I-1)과 같은 `SaveInput.extractUrl` · `SavedLink.of`로 링크마다 URL 해시를 만들고, 저장한 링크를 쿼리 한 번(`SavedItemRepository.findActiveUrlHashes`)으로 찾는다. `linkKey`는 이 해시다. 받은 주소는 저장하지 않고 로그에도 남기지 않는다. 링크 수는 본문을 읽으면서 세고, 1,000개를 넘으면 나머지를 읽지 않고 거절한다(`CappedListDeserializer`, I-7도 같다). 다 읽고 나서 세면 짧은 글자로 채운 본문에 앱 메모리가 바닥난다. 본문 크기는 앱이 막지 않는다. spec의 상한(3MB, 넘으면 413)은 아직 적용하지 않았다.
- 한 번에 담기(I-7)는 `ItemWriteService.saveBatch`가 한 트랜잭션에서 회원 행을 잠그고, 약관 동의 → 형식 → 같은 요청 번호 → 링크 · 이미지 → 모두 겹침 → 앞서 담은 것을 정리하는 중 → 일주일 한도 순으로 판정한 뒤 기록(`import_batch`)과 저장물, 정리 작업을 모두 넣거나 하나도 넣지 않는다. 저장 시각이 모두 같고 목록은 ID 내림차순이라, 저장물은 보낸 순서의 반대로 넣는다. 정리 작업은 보낸 순서로 만든다. 시각은 회원 행을 잠근 뒤 읽어, 앞선 요청을 기다리는 사이 주가 바뀌었으면 바뀐 주로 센다.
  - 진행 상황(I-8)의 끝난 개수는 담은 수에서 아직 정리 전 · 정리 중인 것을 뺀 수다. 지운 것과 자동으로 한 번 더 정리하는 것은 끝난 것으로 본다. 0개가 남은 것을 처음 본 요청(I-7 · I-8 · I-9)이 `finished_at`을 남긴다.
  - 이미지(`IMAGE`)는 올린 이미지(I-10)의 `imageId`를 받는다. 같은 이미지로 보는 기준과 담을 수 없는 이미지는 한 장 담기(I-11)와 같다. 메모가 없어 정리할 것이 없으므로 작업을 만들지 않고, 담자마자 끝난 것(`DONE`)이 된다.
  - 한 번에 담을 수 있는 이미지 수는 `item.limit.image-batch`(20)이고 남은 한도(I-4)가 `imageBatchMax`로 준다. 이미지 API를 꺼 두면(`item.image.enabled`) 0이 되어 `IMAGE`는 400이다. 링크 한 번에 담기는 그대로 된다.
  - 확인이 필요한 정보(S-13)는 `batchId`를 받으면 그때 담은 것만 보고 센다.
- 모두 다시 정리(S-14)는 확인이 필요한 정보의 RETRY 묶음에서 다시 정리(I-3)와 같은 판정으로 할 수 있는 것만 골라 한 트랜잭션에서 작업을 만든다. 할 수 없는 것은 거절하지 않고 뺀다. 고를 것이 없으면 횟수를 세지 않고 받는다(`acceptedCount` 0). 진행 중인 작업을 정리 실패 목록보다 먼저 읽는다. 목록을 먼저 읽으면 그사이 정리가 끝난 것을 또 정리한다. 시각은 한 번에 담기처럼 회원 행을 잠근 뒤 읽는다.
- 카드 목록 · 정리 상태 확인의 다시 정리하는 중은 저장물이 몇 개든 처리 작업 조회 세 번으로 정한다(`findRetriesInProgress`). 모두 다시 정리하면 한 번에 수백 개가 다시 정리하는 중이 되고, 화면은 5초마다 읽기 때문이다.
- 이미지 저장물(I-10 · I-11)은 올리기와 담기를 나눈다. 올리기는 파일만 S3에 두고 `item_image` 행을 만들며, 담기가 저장물을 만든다.
  - 올리기는 행을 먼저 넣고 파일을 올린다. 올리다 실패해도 행이 남아 예약 작업이 치운다. 거꾸로 하면 아무도 모르는 파일이 S3에 남는다.
  - 동시에 올리는 이미지가 쓰는 메모리는 `ImageUploadMemory`가 정해 둔 몫(`item.image.upload-memory`, 160MB) 안에 둔다. 파일을 읽기 전에 크기의 두 배(읽은 내용 + AWS SDK 사본)만큼 자리를 얻고, 없으면 온 순서대로 10초까지 기다린 뒤 503 `IMAGE_RATE_LIMITED`로 답한다. 제한이 없으면 큰 이미지가 몰릴 때 app 힙이 바닥나 로그인 · 채팅까지 실패한다. 장수가 아니라 크기로 나눠 작은 이미지는 많이 함께 올라간다. 기다리는 파일은 임시 폴더에 있어 메모리를 쓰지 않는다.
  - 담기는 `ItemWriteService.saveImage`가 회원 행을 잠그고 약관 동의 → 메모 → 이미지 → 이미 담은 이미지 → 일주일 한도 순으로 판정한다. 이미지에는 같은 이미지를 막는 유일 인덱스가 없어 이 잠금이 중복을 막는다. 한도는 한국 시간 월요일 00:00에 새로 세고 지운 것도 센다.
  - 같은 이미지인지는 화면이 보낸 원본의 SHA-256(`originalHash`)으로 가린다. 줄인 파일은 같은 사진도 기기마다 달라 두 번 담길 수 있다. `originalHash`가 없으면 거절하지 않고 올린 파일의 SHA-256으로 가린다. 형식 · 크기는 `originalHash`와 관계없이 올린 파일로 검사한다.
  - 받는 기준(형식 · 크기)은 `ImageUpload` 한 곳에 있다. 화면이 줄여서 올리고 서버는 거절만 한다. 화소를 펼치지 않고 파일 머리만 읽는다.
  - 이미지 내용은 아직 AI로 정리하지 않는다. 만든 제목이 없어, 화면에는 메모 첫 줄을, 메모도 없으면 "이미지"를 제목으로 준다(`SavedItem.displayTitle`). 메모를 고치면 따라 바뀌게 저장하지 않고 조회할 때 정한다.
  - 메모와 함께 담으면 링크처럼 정리 전으로 시작해 첫 정리 작업(ANALYZE · INITIAL)을 만든다. 원문을 받지 않고 메모로만 카테고리를 고른 뒤 벡터를 만든다. 내용을 받지 못한 링크와 같다. 정리 완료로 만들면 카테고리를 고르는 정리를 거치지 않고, 벡터를 못 만들어도 화면에 드러나지 않아 사용자가 다시 정리할 수 없다. 벡터 재생성 예약 작업은 횟수가 정해져 있어 이를 대신하지 못한다.
  - 메모 없이 담으면 할 일이 없어 작업 없이 정리 완료 · 기타(AI)다. 재분류(S-9)도 메모로만 고른다.
  - 이미지를 여는 주소는 `ItemService`가 조회할 때마다 만들어 카드에 채운다. 저장소는 `imageId`만 준다.
  - 저장물을 지우면 파일도 바로 지운다. S3가 답하지 않으면 3초까지만 기다린다. 실패해도 삭제는 성공이고, 예약 작업(`ItemImageCleanupScheduler`)이 지운 저장물의 이미지와 업로드만 하고 저장하지 않은 이미지를 다시 지운다. 업로드만 하고 저장하지 않은 이미지는 25시간 뒤에 지운다. 24시간 직전에 저장하는 요청과 겹치지 않게 1시간을 더 둔다. 예약 작업은 매일 새벽 4시(한국 시간)에 돌아, 파일은 올린 뒤 25~49시간 사이에 지워진다. 3번 실패하면 S3가 멈춘 것으로 보고 그만하고 다음 날 다시 한다.
- 같은 링크는 정규화한 주소의 해시로 가린다(`SavedLink`). 정규화는 문자열 변환만 하고 원문에 접속하지 않는다(결정 15).
- 도메인 표(플랫폼, 요청하지 않는 곳, 화면 이름)는 `core/link/LinkSites.kt` 하나에 두고 저장과 수집기(`external/link`)가 같이 쓴다. 표의 도메인은 그 도메인과 하위 도메인에만 맞는다. 표에 없는 도메인의 화면 이름(`platformName`)은 등록 도메인의 이름 부분(`blog.example.co.kr` → `example`)이다. 이름 부분이 표의 사이트와 같은데 표에 없는 도메인(`coupang.shop`)은 진짜처럼 보이지 않게 접미사까지 준다. 퓨니코드는 풀지 않는다. 등록 도메인을 정할 수 없으면 `www.`만 뗀 호스트다. IP 주소나 `localhost`처럼 점이 없는 주소는 이름이 없다(`null`).
- 등록 도메인은 공용 접미사 목록(Public Suffix List)이 있어야 정할 수 있다. 목록을 담은 라이브러리(Guava)를 core에 들이지 않으려고 경계 인터페이스(`RegistrableDomains`)로 빼고 infra(`external/link`)에서 구현한다. 연동 대상이 없는 경계 구현이라 core의 기능 이름 패키지에 둔다. 그래서 컬렉션 카드(`ItemCard`)의 화면 이름은 저장소가 아니라 `ItemService`가 채운다.
- 지원하지 않는 링크는 저장할 때 사이트 이름을 제목으로 넣는다. 게시물이 아닌 인스타그램 주소(프로필 · 스토리 등)와 유튜브 채널 · 재생목록은 제목 없이 링크만 저장한다. 단축 주소처럼 저장할 때는 사이트를 알 수 없는 링크는 수집기가 넘어간 곳을 보고 사이트 이름을 제목으로 돌려준다.
- 인스타그램 게시물 · 릴스는 로그인 없이 한 번 열어 미리보기 값(og)에서 글을 읽고 정리한다(`InstagramPostPage`).
  - 게시물 주소(`/p/` · `/reel/` · `/reels/` 뒤의 코드)는 `LinkSites.instagramPostCode`가 가린다. 같은 링크는 `/p/{코드}`로 비교한다. 받을 때와 외부 AI로 보낼 때는(메모 자동 분류 포함) 아이디와 `?` 뒤 값을 뺀 주소를 쓴다.
  - 제목은 AI가 만든다(`analyze-instagram-v1`). 계정 이름은 미리보기 제목("OO on Instagram")으로 알려 주고, 아이디 · 좋아요 수가 든 미리보기 설명은 글만 뽑고 버린다. 40자를 넘는 제목은 "…"까지 40자로 줄인다.
  - 읽지 못했거나(4xx, 로그인 화면으로 넘김, 미리보기 값이 없는 200) 글이 없는 게시물은 정리 실패가 아니라 링크만 남는다(`LINK_MEMO`). 글이 이모지 · 해시태그 · @태그뿐이어도 같다. 5xx · 시간 초과는 다른 링크처럼 재시도한다. 전에 글로 정리한 게시물을 다시 정리하거나 재분류하다 읽지 못하거나 글이 없어졌으면 있던 제목 · 요약 · 주제어 · 썸네일을 지키고 링크만으로 바꾸지 않는다.
  - 대표 이미지는 주소가 며칠 뒤 만료돼 정리할 때 파일을 복사한다(`ThumbnailCopier`). 파일 이름을 저장물에 먼저 적고 올린다. 반대로 하면 올린 뒤 멈췄을 때 아무도 모르는 파일이 남는다. 다시 실행하면 적어 둔 이름에 덮어쓴다.
  - 썸네일을 복사하지 못하면 파일을 지우고 이름을 비워 썸네일 없이 정리를 끝낸다. 이때 파일도 지우지 못하면, 지운 저장물은 이름을 남겨 예약 작업이 다시 지우고, 살아 있는 저장물은 열리지 않는 썸네일이 보이지 않게 이름을 비워 S3에 파일이 남을 수 있다. 다시 정리하기 전부터 보이던 썸네일은 그대로 둔다.
  - 썸네일은 처음 정리 · 다시 정리에서만 복사하고 재분류에서는 복사하지 않는다. 화면에는 글 정리 결과(제목)가 저장된 뒤부터 보인다(`SavedItem.shownThumbnailKey`). 여는 주소는 조회할 때마다 만들고 기한이 있다(8장 `ImageStorage`).
- 저장물을 삭제하면 `saved_item_embedding` 행도 지운다. 임베딩 작업은 쓰기 전에 저장물이 살아 있는지 확인한다.
- 임베딩 작업은 만든 시점이 아니라 실행하는 시점의 저장물을 읽는다.
- 확인 · 북마크 · 본 횟수 · 삭제는 그 컬럼만 바꾸는 UPDATE로 하고 `version`을 건드리지 않는다. `version`은 분석 결과 · 메모 · 카테고리가 바뀔 때만 올린다.
- 본 횟수(`view_count`)는 상세를 연 것(S-11)과 채팅에서 원문을 바로 연 것(S-4의 `CHAT`)을 각각 1회로 센다(PRD INSIGHT-07). 상세 안에서 원문을 연 것은 상세로 이미 세어 빼고, S-11은 들어온 곳이 모르는 값이어도 센다. 마지막으로 센 지 3초(`SavedItem.VIEW_COUNT_INTERVAL`)가 지나지 않았으면 연속 클릭이나 재전송으로 보고 세지 않는다. 조건을 UPDATE 한 번에 넣어 따로 잠그지 않는다. 지표 이벤트는 이와 상관없이 부를 때마다 남긴다.
- 원문 열기(S-4) · 조회 기록(S-11)의 행동 이벤트는 `BehaviorEventService`로 남긴다. 기록이 실패하면 로그만 남기고 응답은 그대로 성공한다. 트랜잭션 밖에서 불러, 기록 실패가 확인을 되돌리지 않는다.
- 방문(`user_active`)은 `UserActiveService`가 가입을 마친 회원의 한국 시간 날짜별 첫 인증 요청에 남긴다. 앱 공유 시트의 요청은 남기지 않는다. 요청마다 DB를 읽지 않도록 오늘 남긴 회원을 프로세스 메모리에 기억하고, 날짜가 바뀌면 버린다. 하루 한 번은 저장소가 지킨다(`BehaviorEventRepository.saveIfAbsentSince`): 회원 · 이벤트별 트랜잭션 잠금(`pg_advisory_xact_lock`)을 잡고 오늘 것이 없을 때만 넣는다. 유일 제약은 두지 않았다. 서버가 다시 뜨거나 여러 대여도 하루 한 번이고, 남기지 못하면 기억하지 않아 다음 요청에서 다시 남긴다.
- 채팅 질문(`chat_question_sent`)은 `ChatAnswerService`가 답변을 완료(DONE)로 저장한 뒤에 남긴다. 답변 하나는 완료가 한 번뿐이라(시도 번호 조건부 UPDATE) 다시 묻기로 완료돼도 질문 하나에 한 번이다.
- 메모가 바뀌면 메모와 같은 트랜잭션에서 임베딩 작업을 등록하고(`MEMO_CHANGED`), 커밋 뒤 발행한다. 대기 중인 임베딩 작업이 있으면 새로 만들지 않는다.
- 정리 실패 저장물에 메모를 쓰거나 고치면(`SavedItem.startsMemoClassify`) 실패 원인과 관계없이 같은 트랜잭션에서 메모 자동 분류 작업(ANALYZE · `MEMO_CLASSIFY`)도 만든다(PRD PROCESS-02). 메모를 지우거나 직접 고른 카테고리가 있으면 만들지 않는다. AI가 고른 카테고리(기타가 아니어도)는 새 메모로 다시 고른다. 진행 중인 메모 자동 분류가 있으면 메모를 바꾸기 전에 끝내고(`MEMO_CLASSIFY_SUPERSEDED`) 메모를 바꾼 뒤 새 메모로 다시 만든다. 작업 행 → 저장물 행 순서로 잠가, 같은 순서로 잠그는 작업 완료 트랜잭션(작업 행을 DONE으로 바꾼 뒤 결과 저장)과 교착되지 않게 한다. 같은 메모를 먼저 저장한 요청의 분류를 끝냈으면 다시 만든다. 처음 정리 · 다시 정리 작업이 아직 진행 중이면 그 작업이 결과를 덮을 수 있어 만들지 않는다. 정리 5분 마감은 저장물을 정리 실패로 바꿀 때 작업도 함께 끝내므로, 마감으로 정리 실패가 된 저장물에는 바로 만든다. 카테고리가 있는 정리 실패 저장물의 다시 정리가 이어지는 벡터(RETRY EMBED)를 진행 중일 때도 만들지 않는다. 메모 자동 분류가 가장 최근 정리 작업이 되면 메모 벡터 작업이 다시 정리를 마무리하지 못해, 성공한 다시 정리가 정리 실패에 남기 때문이다. 메모 쓰기는 저장물 행을 갱신하므로 같은 저장물의 메모 쓰기는 차례대로 처리되고, 진행 중인 정리 작업은 하나다. 작업은 링크를 다시 받지 않고 메모로만 카테고리를 골라 카테고리만 저장한다(제목 · 요약 · 주제어 · 처리 상태 · 실패 원인은 그대로). 철회는 재분류와 같고, 5분은 시작한 때부터 센다(요청하고 1시간 안에 시작하지 못해도 오류다). 실행할 때 직접 골랐거나 메모를 지웠으면 결과 없이 끝난다. 메모를 지웠으면 제한 시각이 지났어도 시간 초과 · 철회보다 먼저 결과 없이 끝나고, 다른 이유로 실패했어도 기타로 두지 않는다. AI가 고른 카테고리를 그대로 두어 결과가 없다. 상세와 카드도 상태보다 이 판정을 먼저 본다(`ReclassifyProgress`, 워커와 같은 `SavedItem.startsMemoClassify`). 그래서 메모를 지운 작업은 분류 중으로 보이지 않는다. 새 메모나 다시 정리로 대신해 끝낸 작업(`MEMO_CLASSIFY_SUPERSEDED`)은 오류가 아니라 상세에서 결과가 없다. 하루 재분류 횟수에 세지 않는다. 화면에서는 재분류와 같이 분류 중(S-3 `reclassify=IN_PROGRESS`, 카드 `reclassifying`)과 결과로 보이고, 카드 칩은 `FAILED` 그대로다.
- 컬렉션 조회(S-1 · S-2)는 지우지 않은 그 회원의 저장물 중 정리가 끝났거나(`DONE`) 카테고리가 있는 정리 실패(`FAILED`) 저장물을 본다(`SavedItem.isInCollection`). 현황 개수 · 최근 저장물 · 미확인 썸네일과 목록 세 개가 같은 조건을 쓴다(`SavedItemRepository`의 컬렉션 조회 메서드). 요청의 `includeUnfinished`가 참이면 정리 전 · 정리 중 · 카테고리 없는 정리 실패도 함께 본다.
- 저장물 카드의 `classifying` · `retrying`과 현황의 정리 중인 개수는 회원의 저장물에 걸린 처리 작업(`ProcessingJobRepository.findUnsettledByMember`)을 읽어 상세(S-3)와 같은 판정(`ReclassifyProgress`, `RetryProgress`)으로 정한다. 정리 중인 개수는 처리 상태가 정리 전 · 정리 중인 저장물 수에 분류 중 · 다시 정리 중인 저장물 수를 더한 것이고, `includeUnfinished`와 상관없다.
- 자동 분류가 오류로 끝났으면(5분을 넘긴 것 포함) 워커가 저장하기 전에도 카드의 카테고리가 상세처럼 기타다. 현황의 카테고리 개수 · 썸네일에서는 저장된 카테고리에서 빼고, 그 저장물이 이번 조회에서 컬렉션에 들어갈 때만 기타에 넣는다. 카테고리가 없는 정리 실패는 `includeUnfinished`가 참일 때만 들어간다. 카테고리로 거른 목록과 그 개수도 같은 기준이다.
- 현황의 카테고리별 개수(`categories`)는 `Category` 순서로 0개인 것까지 준다. 처리 상태가 정리 전 · 정리 중이거나 카테고리가 없는 저장물은 세지 않는다. 분석이 끝나면 벡터를 만드는 동안에도 카테고리가 있지만 정리 중이라 세지 않는다. 카테고리가 있는 정리 실패는 다시 정리 중 · 분류 중이어도 세어 정리 중인 개수와 겹칠 수 있다. 썸네일은 카테고리마다 썸네일이 있는 가장 최근 저장물의 것이다.
- 현황(S-1)과 목록(S-2)은 `ItemService`의 조회 메서드가 REPEATABLE READ 읽기 전용 트랜잭션에서 읽는다. 저장물과 처리 작업을 나눠 읽어도 같은 스냅샷이라 개수 · 카드 · 카테고리별 개수 · 정리 중인 개수가 서로 어긋나지 않는다. 미확인 썸네일은 이미지이거나 썸네일(주소나 복사한 파일)이 있는 미확인 저장물 중 가장 최근 것 1개이고, 미확인 저장 시각과 따로 읽는다.
- 인사이트(S-15)는 부른 때부터 30일 전까지(정확히 30일 전 포함) 저장한 것을 `includeUnfinished`를 보내지 않은 현황의 카테고리별 개수와 같은 기준으로 세어, 가장 많은 카테고리와 그 썸네일을 준다. 기타는 빼고, 동률이면 `Category` 순서에서 앞의 것이고, 3개보다 적으면 없다(`ItemInsight.topCategory`). 현황이 기타로 옮겨 세는 저장물은 여기서도 저장된 카테고리에서 뺀다. 개수와 썸네일은 현황처럼 REPEATABLE READ 읽기 전용 트랜잭션에서 읽는다. 정리 중인 저장물이 있으면 웹이 5초마다 다시 받는 현황을 가볍게 두려고 따로 둔다.
- 목록(S-2)은 (`created_at`, `id`) 내림차순 키셋으로 이어 받는다. 커서는 마지막 카드의 두 값과 고른 조건(`ItemListCondition`: `includeUnfinished` · `category` · `itemType` · `confirmed`)을 서버가 문자열로 만든 것이라, 다른 조건으로 이어 받으면 400이다. 고르지 않은 조건은 커서에 넣지 않아, 그 조건이 생기기 전에 준 커서와 모양이 같다. 오프셋을 쓰지 않아, 스크롤하는 사이 저장 · 삭제 · 확인 · 북마크 해제가 있어도 카드가 겹치거나 빠지지 않는다. `idx_saved_item_member_created`를 탄다.
- 목록(S-2)은 `filter`에 카테고리 · 링크/이미지(`itemType`) · 확인 여부(`confirmed`) 조건을 더해 거를 수 있고, 모두 만족하는 것만 준다. 다른 조건 없이 카테고리로만 거르면, 같은 `includeUnfinished`로 부른 현황의 그 카테고리 개수가 센 저장물과 같다. 그래서 분석이 끝나 카테고리가 있어도 정리 중인 저장물은 `includeUnfinished`가 참이어도 카테고리 목록에 없다. 오류로 끝난 자동 분류를 기타로 볼 저장물은 처리 작업을 읽어야 알 수 있어, 서비스가 먼저 정해 저장소에 넘긴다(`fallenToEtc`).
- 목록의 첫 페이지는 개수를 함께 준다. `count`는 고른 조건을 모두 만족하는 개수다. `counts`의 링크 · 이미지는 `itemType`과 `confirmed`를, 미확인은 `confirmed`를 빼고 센다. 탭이나 "미확인만 보기"를 바꿔도 그 화면 요소의 개수가 그대로이게 하려는 것이다.
- 확인이 필요한 정보(S-13)는 정리하지 못한 것(`RETRY`, 일시적 오류 · 하루 한도 초과로 실패)과 메모가 필요한 것(`MEMO`, 링크만 저장)의 두 묶음이다. 메모가 있거나 카테고리를 직접 고른 저장물과 원문 접근 제한으로 실패한 저장물은 어느 묶음에도 없다. 다만 자동으로 기타가 된 저장물에 기타를 고르면(S-7) 지금 값과 같아 직접 고른 것으로 기억하지 않으므로 그대로 남는다. 어느 묶음에 드는지는 `SavedItem.attentionGroup` 한 곳이 정하고, 목록 · 묶음마다의 개수(`counts`) · 배너 개수(S-1 · S-12의 `attentionCount`)의 저장소 조건이 같은 기준을 쓴다. 그래서 두 개수의 합이 배너 개수다. 다시 정리하는 저장물은 정리하는 동안에도 정리 실패라 목록과 개수에 남고 `retry`가 `IN_PROGRESS`다. `failReason`과 `retry`는 상세(S-3)와 같은 판정으로 정한다. 순서와 인덱스는 S-2와 같고, 커서에는 묶음을 넣지 않는다.
- 카드의 정리 상태 확인(S-12)은 요청한 ID 중 지우지 않은 내 저장물을 정리가 끝난 것까지 목록(S-2)과 같은 카드로 준다. S-12와 S-13도 S-1 · S-2처럼 REPEATABLE READ 읽기 전용 트랜잭션에서 읽어 카드와 개수가 같은 시점의 값이다.
- 카드 유형, '링크만', 버튼 상태(`retry` · `reclassify`)를 정하는 규칙은 `core/item`에 둔다(`ItemScreenStates.kt`).
- 정리 상태 목록(I-2)에 들어가는 기준은 `SavedItem.isInImportList`다. 전체는 컬렉션에 들어간 것 중 카테고리가 있는 것을 뺀 나머지, 미분류는 정리가 끝났고 카테고리가 없는 것이다. 카테고리를 정하지 못했거나 정리에 실패한 저장물도 기타로 두므로(PRD PROCESS-02), 정리가 끝나거나 실패하면 두 목록에서 빠지고 컬렉션에 들어간다. 그래서 전체에는 정리 전 · 정리 중만 남고, 미분류에는 옛 앱이 카테고리 없이 정리를 끝낸 저장물만 들어간다. I-2 첫 페이지와 I-5는 두 목록의 개수(`counts`, `SavedItemRepository.countImportItems`)를 함께 준다. 재분류 중인 저장물도 카테고리가 있어 두 목록에 없다. 순서와 커서는 S-2와 같고 같은 인덱스를 탄다.
- 정리 상태 확인(I-5)은 요청한 ID 중 지우지 않은 내 저장물을 한 번에 읽어, 전체 목록 기준에 들면 카드로, 아니면 완료로 나눈다. 지운 · 다른 회원의 · 없는 ID는 응답에서 뺀다.
- 정리 상태 카드(I-1 · I-2 · I-5)의 재분류 중 표시(칩 `PROCESSING`, `reclassifying`. 정리 실패 저장물의 메모 자동 분류는 칩 `FAILED`에 `reclassifying`)와 `requestedAt`은 서비스가 카드들의 처리 작업을 한 번에 읽어 `ImportCard.of`에 넘긴다. 재분류 중은 상세(S-3)와 같은 기준(`ReclassifyProgress`)이다. 진행 중인 자동 분류 작업이 있고 저장물이 아직 자동 분류 대상이어야 하고, 요청한 뒤 외부 AI 전송 동의를 철회한 적이 없고 제한 시각(`ReclassifyTimeLimit.endsAt`)이 지나지 않아야 한다. 재분류 중에 카테고리를 직접 고르면 작업이 남아 있어도 재분류 중이 아니다(S-3 `reclassify`가 `HIDDEN`인 것과 같다). 외부 AI 로 보낼 수 없는 회원(동의 철회 등, `Member.isAiTransferAllowed`)이면 정리 중을 칩 `PENDING`으로 보인다. 워커가 정리를 멈추기 때문이다. 서비스가 회원을 한 번 읽어 재분류 중 판정과 칩에 함께 쓴다. `requestedAt`은 저장물의 가장 최근 정리(ANALYZE) 작업을 만든 시각이다. 저장 · 다시 정리 · 재분류와, 정리 전(PENDING)으로 멈춘 저장물의 다시 동의 이어 가기 · 정리 전에 멈춘 저장물 이어 가기(예약 작업)가 정리 작업을 만들므로 spec의 "그중 가장 최근"이 된다. 끝난 작업도 보고, 임베딩(EMBED) 작업과 메모 자동 분류(`MEMO_CLASSIFY`) · 자동으로 한 번 더 정리(`AUTO_RETRY`) 작업은 보지 않는다. 둘은 spec이 꼽는 요청이 아니기 때문이다. 다만 벡터 단계에서 철회로 건너뛰고 다시 동의해 벡터 작업만 다시 넣었으면(`pauseForAiTransferWithdrawal`) 그 벡터 작업을 만든 시각이다. 처음 정리 · 다시 정리 벡터 작업의 바로 앞 처음 정리 · 다시 정리 작업이 벡터 작업인 것으로 알아본다. 처음 정리 · 다시 정리의 벡터 작업만 이렇게 센다. 정리를 이어받은 메모 변경 · 재분류 벡터 작업이 철회 뒤 다시 들어가면 카드 시각은 바뀌지 않는다. 정리 작업이 없으면 저장한 시각이다. I-1에서 이미 저장한 링크의 카드도 같은 기준이다. 상세(S-3)의 재분류 버튼(`IN_PROGRESS` · `MEMO_NOT_CHANGED` · `LIMIT_REACHED`)도 같은 작업, 마지막 분류 시각, 하루 재분류 수로 정한다. 분류 중은 자동 분류 대상일 때, 마지막 분류 시각과 하루 재분류 수는 재분류 대상일 때만 읽는다.
- 재분류 요청(S-9)은 저장(I-1)과 같이 서비스 둘로 한다. `ItemWriteService`가 회원 행을 잠그고 약관 동의(403) → 내 저장물(404) → 재분류 대상이고 마지막 분류 뒤 메모를 고침(409) → 이미 재분류 중(409, 상세의 재분류 중과 같은 기준) → 하루 한도(429) 순으로 판정한 뒤 재분류 작업을 넣고, `ItemService`가 커밋 뒤에 발행한다. 회원 행을 잠가 동시에 와도 하루 한도를 넘지 않는다. 진행 중인 재분류 작업이 상세에서 재분류 중이 아니면(`ReclassifyProgress`와 같은 기준) 그 작업을 끝내고 새 작업을 넣는다. 요청부터 끝날 때까지 철회했으면 결과 없음(`RECLASSIFY_WITHDRAWN`), 요청하고 5분이 지났으면 시간 초과(`RECLASSIFY_TIME_LIMIT`)로 끝낸다. 끝내지 못했으면(0건) 그사이 워커가 끝낸 것이라 저장물을 다시 읽어, 재분류 대상이 아니게 됐으면(기타가 아닌 카테고리를 찾음 등) 409로 거절하고, AI가 고른 기타면 그대로 받는다. 상세가 누를 수 있다고 보여 준 버튼을 409로 거절하지 않게 하려는 것이다. 진행 중인 정리 작업 유일 인덱스에 막히지 않게 하려는 것이다.
- 다시 정리(I-3)도 같이 서비스 둘로 한다. `ItemWriteService`가 회원 행을 잠그고 약관 동의(403) → 내 저장물(404) → 다시 정리할 수 없는 저장물(409) → 하루 한도(429) 순으로 판정한 뒤 저장물을 되돌리고(카테고리가 있는 정리 실패 저장물은 되돌리지 않는다) 작업을 넣고, `ItemService`가 커밋 뒤에 응답 카드를 만들고 발행한다(발행 뒤에 읽으면 워커가 이미 정리 중으로 바꿨을 수 있다). 409와 429에 함께 걸리면 409다(S-3 `retry`의 `IN_PROGRESS` · `WAIT_NEXT_DAY`가 `LIMIT_REACHED`보다 먼저인 것과 같다). 회원 행 잠금으로 같은 저장물에 동시에 와도 하나만 받고, 하루 한도를 넘지 않는다.
- 정리 상태 카드의 `retryable`과 상세(S-3)의 다시 정리 버튼(`IN_PROGRESS` · `WAIT_NEXT_DAY` · `LIMIT_REACHED`)은 다시 정리하는 중인지, 정리 한도로 실패한 날과 하루 다시 정리 수로 정한다. 다시 정리하는 중은 카테고리가 있는 정리 실패 저장물만, 실패한 날은 정리 한도로 실패한 저장물만, 하루 다시 정리 수는 정리 실패 저장물이 있을 때만 읽는다.
- 정리 상태 카드의 `inCollection`은 `includeUnfinished`를 보내지 않은 컬렉션 조회(S-1 · S-2)와 같은 기준(`SavedItem.isInCollection`)이다. 이미 저장한 링크(I-1)의 [보러 가기]가 상세와 가져오기 탭 정리 상태 목록 중 갈 곳을 이 값으로 고른다. 칩으로는 가릴 수 없어서 따로 둔다. 카테고리가 있는 정리 실패는 칩이 `FAILED`이고, 재분류 중인 저장물은 칩이 `PROCESSING`인데 둘 다 컬렉션에 있기 때문이다.
- I-2 · I-5의 저장소 메서드는 조회 모델이 아니라 `SavedItem`을 돌려주고, 서비스가 링크 저장(I-1)과 같은 `ImportCard.of`로 카드를 만든다. 칩 · 실패 원인 · `retryable` · `memoNeeded`를 정하는 규칙이 이 변환에 있어서, 저장소 변환 함수로 옮기거나 두 곳에 두지 않으려는 것이다.

### 회원 구현 규칙

- 서비스는 로그인(`core/auth`)에 셋(`AuthService`, `TokenService`, `MemberWithdrawalService`), 회원(`core/member`)에 다섯이다. 서비스는 기능당 하나로 시작한다는 규칙의 예외이고, 이유는 아래와 같다. 진입점이 부르는 `AuthService` · `TokenService` · `MemberTermsService`를 나눈 이유는 10장에 있다.
  - `AuthService`: 로그인 · 가입 · 탈퇴 · 애플 서버 알림. 로그인 제공자(`OAuthClient`)를 아는 곳은 여기뿐이다. 토큰 발급은 `TokenService`에 맡긴다.
  - `TokenService`: 토큰 발급(앱 공유 시트용 포함) · 재발급 · 로그아웃 · 만료 정리. 만료 정리 예약 작업은 이 서비스만 의존한다.
  - `MemberTermsService`: 약관 동의 · 철회 · 동의 상태, 내 정보. `AiTransferConsentListener`를 부르는 곳은 여기뿐이다.
  - `MemberConsentService`: 외부 AI 로 보내도 되는지 확인한다. `MemberTermsService`는 다시 동의할 때 `AiTransferConsentListener`(구현 `ItemService`)를 부르고, 저장물 서비스와 분석 · 임베딩 작업은 동의 확인을 부르므로, 한 클래스에 두면 서로를 의존한다. 회원 저장소 말고는 의존하지 않는다.
  - `MemberStatusService`: 활성 회원인지 확인하고, 가입을 마쳤는지(남은 필수 약관 동의가 없는지)를 함께 돌려준다(`ActiveMember`). api 의 인증 필터가 인증된 요청마다 부른다. `AuthService`나 `MemberTermsService`를 받으면 api 의 모든 요청 처리가 로그인 제공자나 저장물 서비스까지 의존하게 되므로, 회원 저장소만 의존하게 나눴다.
  - `MemberAccountService`: 가입(회원 + 첫 로그인 수단)과 탈퇴(회원 상태 + 로그인 수단 끊기), 연결을 끊을 때 쓸 제공자 토큰을 저장하고, 같은 제공자 계정으로 가입했던 회원 ID(탈퇴한 회원 포함, 자신 포함)를 찾는다. 모두 제공자 계정과 회원을 잇는 일이라 한 서비스에 둔다. 탈퇴하고 같은 카카오 계정으로 다시 가입하면 새 회원 ID 를 받으므로, 하루 한도(다시 정리 · 재분류 · 질문 · LLM 사용자별 토큰)와 일주일 한도(링크 · 이미지 저장)를 회원 ID 하나로 세면 다시 찬다. 그래서 한도를 세는 곳(`ItemWriteService` · `ItemService` · `ChatWriteService` · `ChatService` · `LlmUsageGuard`)은 이 서비스가 준 회원 ID 모두의 기록을 센다. 회원의 로그인 수단과 `provider` · `provider_user_id`가 같은 로그인 수단을, 연결을 끊은 행(`revoked_at`이 있는 행)까지 포함해 찾는다. 이 조회는 인덱스 없이 표를 훑는다(결정 32). 카카오 회원번호는 연결을 끊었다가 다시 연결해도 같은 앱에서 바뀌지 않는다는 카카오 FAQ 에 기댄다(2018-09-19 전에 만든 앱은 콘솔의 "사용자 아이디 고정"이 켜져 있어야 한다). 로그인 · 저장물 · 채팅 · LLM 이 부르므로 회원 저장소 말고는 의존하지 않는다.
  - `MemberWithdrawalService`: 탈퇴 저장(`MemberAccountService`의 회원 상태 · 로그인 수단 끊기)과 리프레시 토큰 삭제를 한 트랜잭션으로 커밋한다. `AuthService.withdraw`는 카카오 · 애플 연결 끊기(외부 호출)를 트랜잭션 밖에서 먼저 부르고 이 서비스를 부른다. 같은 빈 안에서 부르면 `@Transactional`이 걸리지 않는다(`ItemWriteService`와 같은 이유).
  - `WithdrawnMemberCleanupService`: 탈퇴한 지 30일이 지난 회원의 데이터를 지운다. 예약 작업만 부른다. `MemberRetentionExpiredListener`(구현 `ItemService`, `ChatService`)를 부르는데, 두 서비스가 회원 확인 서비스에 의존해 그쪽에 두면 서로를 의존한다. 지우는 순서와 실패했을 때의 동작은 8장 "예약 작업"에 있다.
- 회원 확인 서비스 셋의 규칙은 `.claude/rules/architecture.md` "호출" · "서비스와 조회"에 있다.

### 처리 작업 · 지표 구현 규칙

- 처리 작업 서비스는 둘이다. 서비스는 기능당 하나로 시작한다는 규칙의 예외이고, 이유는 아래와 같다.
  - `ProcessingJobService`: 발행 · 실행 잡기 · 실패 기록 · 재발행. 워커와 스케줄러가 부르고, 발행은 저장물 서비스(`ItemService`)도 커밋 뒤에 부른다.
  - `JobCompletionService`: 작업 완료와 결과 저장을 한 트랜잭션으로 묶는다. 같은 빈 안에서 부르면 `@Transactional`이 걸리지 않아 나눴다.
- 지표 서비스는 셋이다.
  - `BehaviorEventService`: 행동 이벤트를 남기고, 90일이 지난 것을 지운다. 기록 실패는 경고 로그만 남기고 삼킨다.
  - `WithdrawalReasonService`: 탈퇴 사유를 회원과 연결하지 않고 남긴다. `auth`가 따로 부르고, 계정과 연결하지 않는다는 PRD COMMON-04 로만 바뀌어 행동 이벤트와 나눴다. 회원 번호를 받지 않는다. 기록 실패는 원인 종류만 경고 로그로 남기고 삼킨다.
  - `UserActiveService`: 방문 이벤트(`user_active`)를 남긴다. api 의 인증 필터가 요청마다 부르므로, 오늘 남긴 회원을 메모리에 기억해 요청마다 DB 를 읽지 않는다. 하루 한 번은 저장소 조건(`BehaviorEventRepository.saveIfAbsentSince`)이 지킨다. 요청마다 부르는 쪽과 이벤트를 남기는 쪽의 책임이 달라 나눴다.

### 결정

| # | 결정 | 근거 |
| --- | --- | --- |
| 1 | SQS + DB 작업 테이블 | 상태·실패를 DB에 둬야 재발행·화면 상태·재분석 실패 처리를 한 곳에서 푼다 |
| 2 | 회원 테이블 이름 `member` | `user`는 PostgreSQL 예약어 |
| 3 | 로그인 수단 `revoked_at` + 부분 유일 | 탈퇴 데이터 보관과 재가입이 충돌하지 않음 |
| 4 | 카테고리 테이블 없음, 코드 enum | 분류 기준·속성 정의가 코드에 있으니 테이블은 중복. enum 이름은 고정 |
| 5 | 저장물당 카테고리 1개 | 여러 관점은 주제어가 맡음 |
| 6 | `category_data` jsonb | 필드가 실험·디자인으로 바뀜. 키 정의는 코드에서 검증 |
| 7 | 주제어 별도 테이블 | 채팅 검색의 임베딩 대상에 쓴다 |
| 9 | URL 해시 부분 유일 + ON CONFLICT | 앱 검사로는 경합을 못 막음 |
| 10 | 처음 읽은 version으로 조건부 UPDATE | 새로 읽어 복사하면 잠금이 무력해짐 |
| 11 | 화면 상태는 최초 처리·재시도만 | 재분석 실패가 멀쩡한 저장물을 실패로 만들지 않게 |
| 12 | `fail_code`는 `core` enum 세 값(`TEMPORARY`, `ACCESS_DENIED`, `DAILY_LIMIT`), 자세한 사유는 `processing_job` | 화면은 실패 원인 셋으로 문구와 다시 정리 가능 여부를 정한다. 워커의 사유는 더 자세해서 따로 남긴다 |
| 13 | 플랫폼·수집 수준·메모 | `scope.md` 수집 수준 표. 플랫폼은 워커가 고칠 수 있음 |
| 14 | 썸네일은 대표 이미지 주소(`og_image_url`)만 모으고, 인스타그램 게시물만 파일을 복사(`thumbnail_key`) | 남의 이미지를 되도록 쌓지 않는다. 인스타그램 이미지 주소는 며칠 뒤 만료돼 주소만 두면 썸네일이 사라진다. 없거나 불러오지 못하면 화면이 대체 이미지를 보여 준다(PRD IMPORT-05) |
| 15 | 저장 시점 정규화는 문자열 변환만 | 응답 시간과 유일 인덱스. 단축·긴 주소 중복은 감수 |
| 16 | 임베딩 bytea, 앱 계산 | 회원당 수백 건. pgvector는 필요할 때 |
| 17 | `prompt_version` | 옛 기준 행만 골라 재분석 |
| 18 | `llm_usage` 별도 커밋, 느슨한 상한 | 롤백돼도 쓴 토큰이 남아야 함 |
| 19 | 답변의 관련 저장물은 테이블(`chat_message_reference`) | 읽을 때 지금 제목 · 저장일 · 원문 주소를 준다. 지운 저장물은 지운 것으로 보인다. 답변에 쓴 것과 쓰지 않은 것을 `cited`로 나눔 |
| 20 | 메시지 `seq` 없음 | id 정렬로 충분 |
| 21 | 지운 대화는 남기고 살아 있는 대화는 회원당 하나(부분 유일 인덱스) | 새 대화를 시작하면 지금 대화를 지운다. 지난 대화 목록이 생겨도 테이블은 그대로. 제목은 컬럼만 둔다 |
| 22 | `analytics` 스키마, 이벤트는 [metrics.md](metrics.md) 3절 | 앱 코드가 도메인 테이블과 조인하지 않는다는 규칙을 구조로. 사람이 쓰는 집계 SQL은 analytics와 도메인 테이블을 함께 읽을 수 있다([metrics.md](metrics.md) 4절) |
| 23 | `acquisition_channel` | 가입 경로 컬럼만 둔다. 받는 API가 없어 늘 NULL |
| 24 | `created_at`·`status` 통일 | 시각·상태 컬럼 이름을 하나로 |
| 25 | 소프트 딜리트 | `scope.md` 탈퇴·삭제 데이터 보관 |
| 26 | 모든 상태 전이에 WHERE 조건 | 늦은 갱신·중복 메시지가 상태를 덮지 않게 |
| 27 | 실패 판정은 attempt_count | SQS 수신 횟수는 재발행 때 초기화 |
| 28 | 카테고리 직접 고르기는 정리 완료 · 실패에서만, 다시 분석하지 않음 | 사용자 값만 바꾸면 된다. 정리 전 · 정리 중에는 받지 않고(409), 재분류 중에 고른 값은 `version` 규칙으로 재분류 결과에 덮이지 않는다 |
| 29 | 정리 완료 저장물의 임베딩 실패는 예약 작업이 재생성(실패하고 1시간 뒤 1번) | 완료로 보이는데 검색 안 되는 저장물 방지. 횟수를 두는 이유는 계속 실패하는 저장물에 임베딩 비용을 끝없이 쓰지 않기 위해서다 |
| 30 | saved_item 컬럼 최소화 | item_type, resolved_url, description, site_name, categorized_at, analysis_model, analyzed_at은 두지 않음. 필요하면 컬럼 추가 |
| 31 | 약관 동의는 테이블 대신 `member.terms_agreements` json | 약관 셋, 회원 100명 규모라 테이블로 나눌 이유가 없고, 로그인 때 회원 조회 한 번으로 동의 여부를 판단해 조회가 하나 준다. 동의·철회를 쌓기만 하고 이력으로 지금 상태를 판정한다(7장 `terms_agreements`). SQL로 뒤에 붙여 동시 요청에도 기록이 사라지지 않는다 |
| 32 | 드물게 쓰는 조회와 작은 표의 조회에는 인덱스를 두지 않음 | 탈퇴 때 쓰는 회원별 조회, 로그아웃 · 탈취 감지 · 공유 시트 세션 교체 때 쓰는 묶음별(`family_id`, `web_family_id`) 조회와, 한도를 셀 때마다 쓰지만 회원 수만큼만 행이 있는 `member_credential`의 같은 계정 회원 찾기는 설계 기준 규모(회원 100명)에서 인덱스 없이 충분하다 |
| 33 | 채팅 테이블은 `chat_` 접두 | 대화·메시지·관련 저장물이 한 기능임을 이름으로 묶는다. PK·인덱스·시퀀스 이름도 테이블 이름에 맞춘다 |
| 34 | 다시 묻기는 같은 답변 행의 `attempt`를 올림 | 새 행을 만들지 않아 대화 순서와 하루 질문 수가 흔들리지 않는다. 늦게 끝난 옛 시도는 `attempt` 조건에 걸려 결과를 버린다 |
| 35 | 임베딩은 저장물 `version` 조건부로 덮어씀, 대기 중 EMBED 작업은 하나 | 분석이 연달아 끝나도 작업이 쌓이지 않고, 늦게 끝난 옛 작업이 새 벡터를 덮지 않는다. 실행 중 작업은 묶지 않아 그 뒤 바뀐 저장물도 다시 임베딩된다 |

### 이번에 넣지 않은 것

| 항목 | 들어올 때 |
| --- | --- |
| 알림 발송·수신 설정·기기 | 범위 밖(PRD 5절). 다시 넣을 때 설계 |
| 화면 이벤트 수집 | 클라이언트 이벤트 ID, 수신 시각 |
| 외부용 ID | 공유가 생기면 공유 테이블 |
| 회원별 동시 처리 제한 | `processing_job.member_id` |

## 8. 확장 지점

### 경계 인터페이스

| 인터페이스 (`core`) | 역할 | 구현 (`infra`) |
| --- | --- | --- |
| `XxxRepository` | 도메인 모델 저장·조회 | PostgreSQL 구현. 필요하면 다른 DB 구현을 더한다 |
| `OAuthClient` | 제공자 로그인 화면에서 받아 온 값(`OAuthAuthorization`. 지금은 웹의 인가 코드 + 콜백 주소, 제공자가 콜백으로만 주면 이름) → 제공자 사용자 정보와 연결 끊기용 토큰(애플만, 암호화한 값), 탈퇴 때 로그인 수단으로 연결 끊기(`unlink`) | 제공자별 구현(`KakaoOAuthClient`, `AppleOAuthClient`) |
| `AppleLoginClient` | `OAuthClient`에 애플 서버 알림 읽기(`readNotification`)를 더한 것 | `AppleOAuthClient` |
| `AiTransferConsentListener` | 회원이 약관에 동의해 외부 AI 로 보낼 수 있을 때 이어서 할 일. 회원이 저장물을 참조하지 않게 하려는 것이라 구현도 `core`에 둔다 | `infra`가 아니라 `core/item`의 `ItemService`. 정리 전에 멈춘 저장물을 이어서 정리한다 |
| `MemberRetentionExpiredListener` | 탈퇴한 회원의 보관 기간이 끝났을 때 각 기능이 자기 데이터를 지운다. 회원이 저장물 · 채팅을 참조하지 않게 하려는 것이라 구현도 `core`에 둔다 | `infra`가 아니라 `core/item`의 `ItemService`, `core/chat`의 `ChatService` |
| `AccessTokenIssuer` | 액세스 토큰 발급 | HS256 JWT. 앱 공유 시트용이면 표시(`share_session`)를 넣는다. 검증은 같은 키의 `JwtDecoder` 빈으로 api 의 Resource Server 가 한다 |
| `ItemAnalyzer` | 수집한 내용 · 메모 → 카테고리 · 요약 · 주제어 · 상세 정보. 수집한 텍스트가 없으면 메모로만 분석하고 요약은 비운다. 텍스트도 메모도 없으면 부르지 않는다. 카테고리가 없던 저장물은 AI가 고른 기타로 정리 완료가 되고, 있던 카테고리는 그대로 둔다(`AnalyzeJobHandler`) | `external/llm`의 `LlmItemAnalyzer`. 프롬프트는 실험(`scripts/llm-eval/eval.py`)을 옮긴 것이고 JSON으로 받는다. `LlmService`를 거친다 |
| `LlmClient` | LLM 텍스트 생성 | 기본 Claude(`external/llm/claude`), Claude 크레딧이 소진되면 Gemini(`external/llm/gemini`)로 넘어간다. 넘기는 처리는 두 클라이언트를 감싼 `FallbackLlmClient`(`external/llm`)가 한다. 빈은 키로 정해 하나만 띄운다(`LlmClientConfiguration`). 둘 다 있으면 `FallbackLlmClient`, 하나만 있으면 그 벤더만 쓰고(Claude만이면 소진돼도 넘기지 않고 `LLM_UNAVAILABLE`) 비어 있는 키 이름을 경고로 남긴다. 둘 다 없으면 `dev`·`prod`는 기동하지 않는다 |
| `EmbeddingClient` | 문장 → 검색 벡터. 저장물(`DOCUMENT`)과 질문(`QUERY`)을 나눠 모델에 맞는 형식으로 보낸다. `LlmService.embed`를 거쳐 상한 검사와 사용량 기록(EMBED)을 한다 | `external/llm/gemini`의 `GeminiEmbeddingClient`(`gemini-embedding-2`, 768차원). 받은 벡터 차원이 다르면 실패다. 응답에 토큰 수가 없으면 0으로 기록한다 |
| `JobQueue` | 작업 발행·받기·메시지 삭제·재시도 대기 뒤 다시 받기(`retryLater`) | SQS |
| `ImageStorage` | 이미지 올리기 · 볼 주소 받기(`viewUrl`) · 지우기. 파일 이름(`ImageKey`)은 폴더(`photos` · `thumbnails`)와 무작위 UUID다. 누구의 이미지인지 모르므로 주소를 주거나 지우기 전에 부르는 쪽이 소유를 확인한다. `photos`는 올린 이미지(`ItemService`), `thumbnails`는 인스타그램 게시물의 대표 이미지(`ThumbnailCopier`)다 | `external/image`의 `S3ImageStorage`. 버킷은 비공개이고 서명한 주소(presigned URL)로만 열린다. 서명 시각을 정각으로 내림하고 기한을 2시간으로 두어, 같은 이미지는 한 시간 동안 같은 주소이고 받은 주소는 1시간 넘게, 최대 2시간 열린다. 기한이 지나면 화면이 목록 · 상세를 다시 불러 새 주소를 받는다 |
| `JobHandler` | 작업 종류(ANALYZE, EMBED)별 수행. 외부 호출만 하고 저장할 것은 결과로 돌려준다. 작업 완료와 결과 저장은 서비스가 한 트랜잭션으로 묶는다. 결과 저장이 만든 다음 작업은 서비스가 커밋 뒤 발행한다. 시작(`onStart`) · 최종 실패(`onFailed`) 때 저장물 화면 상태를 바꾼다. 최종 실패 후처리(`onFailed`)가 만든 작업은 그 ID 를 돌려받아 서비스가 바로 발행한다 | `core/item/processing`의 `AnalyzeJobHandler`(ANALYZE), `EmbedJobHandler`(EMBED). 외부 연동은 경계 인터페이스로만 하므로 core에 둔다. 서비스가 아니라 Spring 애너테이션을 붙이지 않고, 빈은 `worker/job/JobHandlerConfig`가 만든다 |
| `LinkContentFetcher` | 링크 → 제목·유튜브 채널 이름·설명·본문·대표 이미지와 플랫폼·수집 수준. 유튜브가 아닌 링크의 글쓴이 이름(페이지의 작성자, 블로그 주소의 아이디)은 외부 AI로 보내지 않으려고 뽑지 않는다. 인스타그램 게시물은 카드 제목에 쓰려고 계정 이름이 든 미리보기 제목을 주고, 아이디는 주지 않는다. 외부 오류(시간 초과, 오류 응답, 호출 한도 초과, 원문 페이지의 도메인이 없음)는 `LinkError` 예외로 던지고, 받지 않기로 한 경우(요청 안 함, 비공개 노션, robots.txt 금지, 위험한 주소, HTML 아님, 리다이렉트 초과)와 읽지 못했거나 글이 없는 인스타그램 게시물은 수집 누락으로 돌려준다. 인스타그램 게시물의 대표 이미지 파일도 받는다(`fetchPostImage`). robots.txt만 없는 도메인으로 넘어가면 robots.txt가 없는 것으로 보고 계속 받는다. 카테고리는 정하지 않는다 | `external/link`의 HTTP 수집기. 유튜브는 oEmbed, 그 외는 웹 페이지 HTML |
| `RegistrableDomains` | 호스트 → 등록 도메인(`blog.example.co.kr` → `example.co.kr`). 화면 이름(`platformName`)에 쓴다. 공용 접미사 자체이거나 모르는 접미사면 null | `external/link`의 Guava 구현(Public Suffix List). 목록은 Guava 버전에 묶인다 |
| `ChatAnswerer` | 질문 + 찾은 저장물 → 답변 글 + 답변에 쓴 저장물 번호. 후보 밖의 번호는 버린다. 검색 · 찾지 못함 · 최대 5개는 `ChatAnswerService`가 정한다 | `external/llm`의 `LlmChatAnswerer`. `LlmService`를 거치고 응답 타임아웃은 `llm.chat-timeout` |
| `ChatAnswerRunner` | 커밋된 답변을 같은 프로세스에서 비동기로 만든다 | `worker/chat/ExecutorChatAnswerRunner`(가상 스레드, 동시 실행 수 상한) |

- **LLM 사용량 상한**(`core`의 `LlmUsageGuard`): LLM 호출은 `LlmService`를 거친다. 상한 검사 → 호출 → 사용량 기록 순서다. 저장물(정리 · 분류 · 벡터)과 채팅(답변 · 질문 벡터)을 따로 세어 한쪽이 상한에 닿아도 다른 쪽은 막히지 않는다. 벡터 호출은 둘이 함께 써서 `llm_usage.chat_message_id`가 있으면 채팅으로 본다. 각각 사용자별 상한과 전체 상한을 두고, 단위는 하루(한국 시간 자정 기준)의 입력·출력 토큰 합이다. 넘으면 호출하지 않고 `LLM_LIMIT_EXCEEDED`를 던진다. 상한은 Claude와 Gemini의 토큰을 합쳐 센다. 벤더 호출 한도 초과(429)는 `LLM_RATE_LIMITED`, 그 밖의 호출 실패는 `LLM_UNAVAILABLE`로 구분하고, 이런 일시 오류는 Gemini로 넘기지 않는다. Claude 크레딧 소진은 Anthropic 오류 문서 기준으로 HTTP 402(오류 유형과 상관없이), 429 중 `error.details.error_code`가 `enforced_spend_limit_reached`인 것(월 지출 한도), 400 `invalid_request_error` 중 Console에서 정한 지출 한도에 닿았다는 메시지이거나 선불 잔액이 부족하다는 메시지("credit balance is too low", 공식 문서에는 없다)인 것으로 판정하고 Gemini로 다시 호출한다. 사용량 기록의 모델은 실제로 응답한 모델이다. 응답에 텍스트가 없어도 사용량이 왔으면 쓴 토큰을 기록한 뒤 `LLM_UNAVAILABLE`로 끝낸다. 상한에 걸린 처리 작업은 재시도하지 않고 실패로 끝낸다(아래 비동기 처리 흐름).
- **현재 사용자**: 컨트롤러는 `@CurrentMemberId memberId: Long`으로 "현재 사용자 ID"만 받는다. 해석은 `api`의 `web/common/CurrentMemberIdArgumentResolver` 한 곳에서 액세스 토큰의 회원 번호(sub)로 한다. 해석기는 회원 상태를 보지 않는다. 활성 회원 확인과 방문 기록은 아래 "인증"의 필터가 이미 했다. 프로필별 헤더 방식은 두지 않는다. `local`도 카카오나 애플 로그인으로 토큰을 받는다.
- **공유 시트 구분**: 앱 공유 시트용 액세스 토큰에만 표시(`share_session`)를 넣는다. 첫 발급과 재발급 모두 저장한 리프레시 토큰(`RefreshToken.isShareSession`)을 보고 넣는다. 표시가 없으면 웹이다. 담은 경로(`saved_item.save_route`)와 방문 기록을 웹과 나누는 데만 쓰고 권한 판단에는 쓰지 않는다. 컨트롤러는 `@FromShareSheet`로 받는다.
- **카카오 로그인**: 웹은 인가 코드와 그 코드를 받은 콜백 주소(`redirectUri`)를 함께 보낸다. 서버는 그 주소가 환경별 허용 목록(`KAKAO_ALLOWED_REDIRECT_URIS`)의 값과 글자 그대로 같을 때만 그 주소로 카카오와 교환한다. 앞부분 일치나 패턴 일치는 쓰지 않는다. 목록에 없으면 카카오를 부르지 않고 400 `AUTH_REDIRECT_URI_NOT_ALLOWED`다. 로컬 웹이 개발 서버로 로그인할 수 있게 하려는 것이다. 카카오 호출 실패는 응답 상태로 가른다. 429(호출 한도 초과)는 토큰 발급 · 사용자 조회 · 연결 끊기 어느 호출이든 503 `AUTH_OAUTH_RATE_LIMITED`이고 WARN으로 남긴다. 토큰 발급의 5xx · 응답 시간 초과 · 연결 실패 · 빈 응답, 그리고 앱 정보 오류인 401은 503 `AUTH_OAUTH_UNAVAILABLE`이다. 그 밖의 4xx(만료 · 재사용 · 주소 불일치 등 인가 코드를 쓸 수 없음)는 400 `AUTH_INVALID_OAUTH_CODE`다. 로그에는 카카오 응답의 상태와 오류 종류(`error`) · 오류 코드(`error_code`, KOE…)만 남기고, 인가 코드 · 토큰 · 응답 본문은 남기지 않는다.
- **애플 로그인**: 웹이 카카오와 같은 방식으로 인가 코드와 콜백 주소(`redirectUri`)를 보낸다(`POST /api/v1/auth/apple/login`). 애플이 첫 로그인 때만 주는 이름이 있으면 함께 보낸다. 콜백 주소가 허용 목록(`APPLE_ALLOWED_REDIRECT_URIS`)에 글자 그대로 없으면 애플을 부르지 않고 400 `AUTH_REDIRECT_URI_NOT_ALLOWED`다. 애플에는 사용자 정보 조회 API가 없어, 코드를 교환해 받은 신원 토큰(JWT)을 애플 공개 키(JWKS)로 검증해 사용자를 알아낸다. 서명 · 발급자 · 받는 쪽(웹 Services ID, `APPLE_WEB_CLIENT_ID`) · 만료를 보고, 하나라도 어긋나면 400 `AUTH_INVALID_OAUTH_CODE`다. 우리가 시작한 로그인인지는 카카오처럼 웹이 `state`로 확인한다. 받은 애플 리프레시 토큰을 암호화해 로그인할 때마다 덮어쓴다. 교환이나 저장이 실패하면 로그인도 실패한다. 토큰이 없으면 탈퇴할 때 애플 연결을 끊을 수 없기 때문이다. 공개 키는 캐시하고 모르는 키로 서명된 토큰이 오면 다시 받되 횟수를 제한한다. 공개 키를 받지 못해 확인하지 못한 토큰은 횟수 제한에 걸린 동안에도 400 이 아니라 503 `AUTH_OAUTH_UNAVAILABLE`이다. 호출 실패는 카카오와 같게 가르고, 코드 교환의 400만 오류 종류로 가른다: `invalid_grant`는 400 `AUTH_INVALID_OAUTH_CODE`, 앱 정보 오류나 콜백 주소 불일치(`invalid_client` 등)는 503 `AUTH_OAUTH_UNAVAILABLE`이다. 애플 값이 비어 있거나 읽을 수 없으면 카카오처럼 `dev` · `prod`는 기동을 멈추고, `local`은 경고를 남기고 뜨며 애플 호출만 503이다. 카카오와 애플로 따로 가입하면 다른 회원이다.
- **애플 서버 알림**: 애플이 `POST /api/v1/auth/apple/notifications`로 보낸다. 애플 서명 · 발급자 · 받는 앱을 확인한다(알림에는 만료가 없다). 받는 앱은 로그인과 달리 Services ID가 아니라 그것이 묶인 앱의 App ID(`APPLE_APP_ID`)다. 사용자가 연결만 끊었으면(`consent-revoked`) 끊은 시각(`event_time`) 전에 시작한 로그인의 리프레시 토큰을 모두 지워 로그아웃시킨다. 알림이 늦게 오거나 다시 와도 끊은 뒤에 새로 한 로그인은 남는다. 끊기 전에 받은 토큰의 행이 있어야 그 로그인을 알아보므로, 만료된 행을 7일 더 둔다(`TokenService.EXPIRED_RETENTION`). 알림이 그보다 늦으면 끊기 전 로그인이 남을 수 있다. 끊은 시각이 없거나 읽을 수 없으면 모두 지운다. 다시 로그인해 이어 쓸 수 있어 탈퇴시키지 않는다. 애플 계정을 지웠으면(`account-deleted`) 다시 로그인할 방법이 없어 탈퇴시킨다. 끊을 연결이 없으므로 애플을 부르지 않고 저장한 애플 토큰을 지우며, 탈퇴 이벤트는 남기고 탈퇴 사유는 남기지 않는다. 이메일 전달 변경, 모르는 종류, 모르거나 탈퇴한 사용자는 기록만 한다. 받은 알림에는 200으로 답한다. 애플은 200이 아니면 같은 알림을 다시 보낸다. 우리가 탈퇴 때 연결을 끊어도 알림이 오고 같은 알림이 여러 번 올 수 있어, 몇 번 와도 결과가 같다.
- **인증**: 웹은 `Authorization: Bearer <액세스 토큰>`으로 요청한다. 검증은 Spring Security Resource Server(`api/config/SecurityConfig`)가 infra 의 `JwtDecoder` 빈으로 한다. `/actuator/health`, `/actuator/prometheus`(운영에서만 열고 Caddy 가 바깥을 막음), Swagger, `POST /api/v1/auth/**`(로그인·애플 서버 알림·재발급·공유 시트 세션 발급·로그아웃)만 토큰 없이 부르고, 인증 API 에서는 Authorization 헤더를 읽지 않는다. 인증 실패는 401 이고, 만료는 `AUTH_TOKEN_EXPIRED`, 없음·위조는 `AUTH_UNAUTHORIZED`다(`web/common/AuthenticationErrorEntryPoint`). 웹은 만료 코드를 받으면 재발급하고, 재발급이 `AUTH_INVALID_REFRESH_TOKEN`이면 재로그인을 안내한다. 리프레시 토큰은 해시로 찾고(`RefreshTokenRepository.findByTokenHash`), 재발급한 토큰은 쓰던 토큰의 묶음(`familyId`)을 물려받는다. 로그인하면 새 묶음을 시작한다. 재발급으로 폐기된 리프레시 토큰이 다시 오면, 폐기된 지 유예 시간(기본 30초, `AUTH_REFRESH_TOKEN_REUSE_GRACE`) 안이면 동시 재발급으로 보고 새 토큰 쌍을 주고, 지났으면 탈취로 보고 그 토큰과 같은 묶음의 리프레시 토큰을 모두 지운 뒤 401 이다. 이때 로그에 폐기된 뒤 몇 초 지나 다시 왔는지를 남겨, 동시 재발급이 유예를 조금 넘긴 것인지 오래된 토큰이 다시 온 것인지 가른다. 다른 묶음(다른 기기의 로그인)은 그대로 둔다. 로그아웃하면 그 토큰의 묶음을 지우고(방금 재발급으로 폐기된 토큰으로 유예 시간 안에 다시 발급받지 못하게 하려는 것이다), 지워진 토큰은 모르는 토큰과 같게 401 이다. 탈퇴한 회원의 리프레시 토큰이 오면 그 회원의 토큰을 모두 지우고 401 이다. 앱 공유 시트는 웹뷰 밖에서 서버를 불러 웹 로그인을 쓸 수 없어, 웹의 리프레시 토큰을 보내면 새 묶음의 토큰을 따로 준다(`POST /api/v1/auth/share-session`, `TokenService.issueShareSession`). 웹 토큰은 폐기하지 않고, 같은 웹 로그인의 이전 공유 시트 세션은 지운다. 공유 시트의 문제로 웹까지 로그아웃되지 않게 묶음을 나누고, 어느 웹 로그인에서 나왔는지(`webFamilyId`)로 잇는다. 웹 로그인을 지우면(로그아웃 · 탈취 감지) 공유 시트 세션도 지우고, 공유 시트 세션을 지워도 웹 로그인은 둔다. 폐기된 지 유예 시간이 지난 웹 토큰과 공유 시트 토큰으로는 발급하지 않고 401 만 준다. 웹 로그인이 만료돼도 공유 시트 세션은 계속 쓴다. 웹 토큰이 새면 웹 쪽에 드러나지 않고 공유 시트 세션을 발급받을 수 있다. 웹 토큰을 폐기하지 않는 데서 오는 위험으로 받아들인다. 로그아웃이 발급 · 재발급과 정확히 겹치면 서버에 토큰이 남을 수 있는데, 잠그지 않고 앱이 늦게 온 응답을 버린다. 발급끼리 겹치면 공유 시트 세션이 둘 남을 수 있고, 다음 발급이나 웹 로그아웃 때 함께 지워진다. 토큰 검증 뒤의 필터(`web/common/ActiveMemberFilter`)가 토큰으로 인증된 모든 요청에서 `MemberStatusService.requireActive`로 활성 회원인지 확인하고, 탈퇴했거나 없는 회원이면 유효한 액세스 토큰이어도 401 `AUTH_UNAUTHORIZED`다. 컨트롤러가 현재 사용자를 받는지와 상관없이 돌고, 확인을 지난 요청은 방문 기록(`UserActiveService`)에 넘긴다. 인증 API 와 토큰 없이 여는 경로는 건너뛰어, 헬스 체크에 토큰이 붙어 와도 회원을 읽지 않는다. 필터에서 난 예외는 `HandlerExceptionResolver`로 넘겨 컨트롤러의 예외와 같이 `GlobalExceptionHandler`가 응답과 로그를 만든다(DB 오류는 500 `INTERNAL_ERROR`). 필터는 빈으로 두지 않는다. 빈이면 서블릿 필터로도 등록돼 두 번 돈다. 탈퇴(`DELETE /api/v1/members/me`)는 사유 코드(`WithdrawalReason`)를 하나 이상 받아, 로그인 제공자 연결을 끊고(`OAuthClient.unlink`, 카카오는 어드민 키) 회원 상태 · 로그인 수단 끊기 · 리프레시 토큰 삭제를 한 트랜잭션으로 저장한 뒤(`MemberWithdrawalService`) 탈퇴 이벤트(`member_withdrawn`)와 탈퇴 사유를 따로 남긴다. 사유는 회원 번호 없이 탈퇴 날짜와 함께 `analytics.withdrawal_reason`에 둔다(PRD COMMON-04). 연결 끊기는 트랜잭션 밖에서 먼저 부른다. 카카오가 실패하면 아무것도 바꾸지 않고 503 `AUTH_OAUTH_UNAVAILABLE`(호출 한도 초과는 503 `AUTH_OAUTH_RATE_LIMITED`)이라 그대로 다시 요청할 수 있다. 애플은 실패해도 탈퇴시키고 204다. 애플 문제로 탈퇴를 못 하게 두지 않으려는 것이다. 이때 ERROR 로그를 남기고, 나중에 끊을 수 있게 저장한 애플 토큰을 지우지 않는다. 다시 끊는 작업은 아직 없다. 회원 상태는 활성일 때만 바꾸는 조건부 갱신이라, 같은 회원의 탈퇴가 동시에 오면 하나만 저장하고 늦은 쪽은 이벤트와 사유 없이 204 로 끝난다. 이벤트나 사유를 남기지 못해도 탈퇴는 성공이다. 앱과 연결되지 않은 카카오 계정(카카오 오류 코드 -101)은 이미 끊긴 것으로 보고 성공으로 끝낸다. 어드민 키(`KAKAO_ADMIN_KEY`)가 비어 있으면 연결 끊기를 건너뛰고 경고를 남긴다. 끊은 로그인 수단의 카카오 · 애플 계정으로 다시 로그인하면 새 회원으로 가입된다. 하루 한도와 일주일 저장 한도는 예전 회원의 기록까지 이어 센다(7장 회원 구현 규칙의 `MemberAccountService`). 약관 동의·철회 이력은 회원 모델(`Member.termsAgreements`)이 갖고, 로그인 응답의 약관 동의 필요 여부는 회원을 읽어 필수 약관마다 마지막 철회 뒤에 지금 버전 이상으로 동의한 기록이 있는지로 정한다. 동의했다가 철회한 외부 AI 전송 동의는 여기서 빼, 철회한 회원에게는 약관 동의를 다시 요구하지 않는다(`Member.missingRequiredTerms`). 동의 기록은 `MemberRepository.appendTermsAgreements`로 뒤에 붙인다. 외부 AI 전송 동의(`AI_TRANSFER`)는 철회(`DELETE /api/v1/members/me/terms-agreements/{type}`)할 수 있고, 다시 동의는 약관 동의 API로 받는다. 가입 필수 약관이라 동의 기록이 없으면 가입이 끝나지 않은 것이고 외부 AI 로 보내지 않는다. 동의한 적 없는 회원의 철회는 기록하지 않는다. 외부 AI로 보내도 되는지는 `Member.isAiTransferAllowed`(활성 회원, 가입에 필요한 필수 약관 모두 동의, 외부 AI 전송에 동의한 상태) 하나로 판단한다. 외부 AI로 보내는 API(저장, 다시 정리, 메모, 카테고리 고르기, 재분류, 채팅 질문·다시 묻기)는 이 기준이 거짓이면 403 `AUTH_TERMS_AGREEMENT_REQUIRED`이고, 철회 전용 코드는 두지 않는다. 거절은 `Member.requireAiTransferAllowed` 한 곳에서 만들고, 로그에 거절 이유(`AiTransferRefusalReason`: 비활성 회원 · 필수 약관 남음 · 외부 AI 전송 동의 철회)와 남은 필수 약관을 남긴다. 철회한 회원은 남은 필수 약관이 비어 있어 이유로 가른다. 보기 API(목록·상세·원문 열기·북마크·삭제·조회 기록·채팅 불러오기·새 대화)는 검사하지 않는다. 외부 AI 를 부르기 전에 분석 · 임베딩 작업은 `MemberConsentService.isAiTransferAllowed`로, 채팅 답변은 `requireAiTransferAllowed`로 같은 기준을 쓴다(아래 비동기 처리 흐름). 채팅 응답의 `hasProcessingItems`(C-1 · C-2 · C-3 · C-4)는 이 기준이 거짓이면 정리가 멈춰 있으므로 정리 전 · 정리 중 저장물이 있어도 거짓이다. 약관 동의를 받은 뒤 이 기준이 참이면(외부 AI 전송 다시 동의 등) 새 동의 기록이 없어도 정리 전 저장물을 이어서 정리한다(아래 비동기 처리 흐름). 동의 확인은 `MemberConsentService`가 맡는다(서비스를 나눈 이유는 7장 회원 구현 규칙). 내 정보(`GET /api/v1/members/me`)는 `termsAgreementRequired`(로그인과 같은 기준)와 `aiTransferAgreed`(외부 AI 전송 동의를 마지막으로 철회한 뒤 지금 버전 이상으로 동의한 기록이 있을 때만 참. 기록이 없거나 철회했으면 거짓. 약관 동의 상태의 `AI_TRANSFER`와 같은 기준)를 따로 준다. `termsAgreementRequired`가 거짓인데 `aiTransferAgreed`가 거짓이면 철회한 회원이다. 이메일은 `@` 앞 두 글자만 남겨 가린다. 약관 동의 상태(`GET /api/v1/members/me/terms-agreements`)는 종류마다 지금 버전의 동의 여부와 마지막 동의 시각을 준다. 외부 AI 전송 동의(`AI_TRANSFER`)도 같은 기준이라, 기록이 없거나 철회했으면 `agreed`가 거짓이다.
- **꺼내기**: 인사이트(대시보드 · 컬렉션)와 채팅 검색이다. 둘 다 저장물 조회와 열람 로그 기록을 공통으로 쓴다. 채팅 검색의 임베딩은 PostgreSQL에 `bytea`로 저장하고 유사도는 앱에서 계산한다. 질문 벡터(`task: search result | query: …`)와 회원의 지우지 않은 저장물 벡터의 코사인 유사도가 기준값(`item.search.min-similarity`, 기본 0.62)을 넘는 것을 관련도순으로 쓴다. 질문 벡터 호출도 `LlmService`를 거쳐 사용량(EMBED, `chat_message_id`)을 남긴다.

### 비동기 처리 흐름

```mermaid
sequenceDiagram
    participant C as 웹
    participant A as api (컨트롤러)
    participant DB as PostgreSQL
    participant Q as SQS 작업 큐
    participant W as worker
    participant L as ItemAnalyzer · 임베딩

    C->>A: 저장 요청
    A->>DB: 저장물 + 처리 작업(PENDING) — 한 트랜잭션
    A->>Q: 커밋 뒤 발행 (작업 ID)
    A->>DB: 처리 작업 QUEUED
    A-->>C: 즉시 응답
    loop 롱 폴링
        W->>Q: 받기
        W->>DB: 실행 잡기 (조건부 UPDATE → RUNNING, 시도 횟수 + 1)
        alt 잡지 못함 (이미 실행 중·완료·실패)
            W->>Q: 메시지 삭제
        else 잡음
            W->>L: 분석 (상한 검사 후 호출)
            alt 성공
                W->>DB: 분석 결과 저장 (저장물 낙관적 잠금) + 작업 DONE + 임베딩 작업 — 한 트랜잭션
                W->>Q: 커밋 뒤 임베딩 작업 발행
                W->>Q: 메시지 삭제
            else 재시도할 수 있는 실패, 시도 횟수 상한 미만
                W->>DB: QUEUED
                Note over W,Q: 메시지를 지우지 않고 재시도 대기(15초) 뒤 다시 받게 한다(retryLater). 알리지 못하면 가시성 제한 시간 뒤 SQS가 다시 보낸다
            else 재시도해도 소용없는 실패, 또는 시도 횟수 상한
                W->>DB: FAILED
                W->>Q: 메시지 삭제
            end
        end
    end
    loop 스케줄러 (수 분 간격)
        W->>DB: 오래 PENDING·QUEUED이거나 가시성 제한 시간 넘게 RUNNING인 작업 조회 (오래된 순, 묶음 크기만큼)
        W->>DB: PENDING·QUEUED는 QUEUED로 두고 시각을 지금으로 (조건부 UPDATE, 갱신 0건이면 건너뜀)
        W->>Q: 다시 발행
    end
    C->>A: 처리 상태 조회 (폴링)
```

상태와 전이 조건은 7장의 처리 작업에 있다. 아래는 흐름에서 지키는 것이다.

- **기준은 DB**: SQS는 워커가 작업을 가져오는 방법만 대신한다. 상태, 시도 횟수, 실패 기록은 DB의 처리 작업에 둔다. 메시지에는 작업 ID만 싣고 URL 같은 사용자 데이터는 싣지 않는다.
- **커밋 뒤 발행**: 저장물과 처리 작업을 한 트랜잭션에 저장하므로 "저장됐는데 작업이 없는" 상태가 생기지 않는다. 발행은 커밋 뒤에 한다. 커밋 전에 보내면 워커가 아직 없는 작업을 받는다.
- **모든 전이는 조건부 UPDATE**: 상태를 바꾸는 UPDATE에는 지금 상태를 확인하는 조건을 붙이고, 갱신된 행이 없으면 그 동작을 하지 않는다. SQS 표준 큐는 같은 메시지를 두 번 줄 수 있는데, 실행을 잡는 조건이 하나만 통과시킨다. 실행을 잡은 워커는 올린 시도 횟수를 자기 차례 번호로 기억하고, 이후 전이는 그 번호가 맞을 때만 한다. 늦게 끝난 워커가 다음 차례의 결과를 덮지 않는다.
- **재시도는 SQS 재전송**: 재시도할 수 있는 실패면 메시지를 지우지 않고, 재시도 대기(`job.retry-delay`, 기본 15초) 뒤에 다시 받도록 메시지의 가시성 제한 시간을 줄인다(`JobQueue.retryLater`). 시도 하나가 최대 약 83초(링크 수집 20초 + LLM 63초)라 15초면 시도 3번이 정리 5분 안에 모두 끝난다(인스타그램 게시물은 썸네일 복사 시간이 더 들어 넘길 수 있다). 줄이지 못하면 가시성 제한 시간이 지나 SQS가 다시 보낸다. 실행 중에 인스턴스가 죽어도 같은 길로 다시 온다. 그래서 가시성 제한 시간은 링크 수집 타임아웃 × 2(인스타그램 게시물은 대표 이미지도 받는다) + LLM 타임아웃 × 2(Claude 소진 시 Gemini 재호출) + S3 올리기보다 길게 둔다.
- **바로 실패**: LLM 사용량 상한 초과처럼 다시 해도 소용없는 실패는 재시도하지 않고 실패로 끝낸다. robots.txt가 막은 주소, HTML이 아닌 응답, 넘김이 너무 많은 주소, 사설망 주소, 읽지 못했거나 글이 없는 인스타그램 게시물, 원문에 접근할 수 없는 링크는 실패가 아니라 본문 없이 진행한다.
- **실패 판정은 DB의 시도 횟수**: 다시 발행한 메시지는 SQS 수신 횟수가 0부터 시작하므로 기준으로 쓰지 않는다. SQS 최대 수신 횟수는 DB 재시도 상한보다 크게 두고, DLQ는 경보용 안전망으로 쓴다. DLQ로 간 메시지는 앱이 읽지 않고 사람이 콘솔에서 본다.
- **재발행**: 커밋 뒤 발행이 빠졌거나(발행 실패, 재시작) 메시지를 잃은 작업은 스케줄러가 DB 상태를 보고 다시 발행한다. 메시지가 겹쳐도 실행을 잡는 조건이 하나만 통과시킨다. PENDING·QUEUED 작업은 시각을 지금으로 올린 스케줄러만 발행하므로, 여러 인스턴스가 겹쳐도 한 번만 보내고 N분이 다시 지나기 전에는 또 보내지 않는다. 발행이 실패한 작업은 시각이 이미 올라가 N분 뒤에 다시 잡힌다. 가시성 제한 시간을 넘긴 RUNNING 작업은 시각을 두고 주기마다 다시 발행한다. 그래서 멈춘 RUNNING이 묶음 크기(기본 100)만큼 쌓이면, 워커가 다시 잡아 시각을 올릴 때까지 매 주기 그 작업들이 묶음을 채워 뒤의 대기 작업은 밀린다.
- **결과 저장**: 작업을 시작할 때 읽은 저장물의 버전으로 조건부 UPDATE를 한다. 버전이 어긋나면 다시 읽어, 삭제됐으면 버리고, 아니면 다시 시도해 새로 읽은 저장물로 분석한다. 재분류는 새로 읽은 저장물이 재분류 대상이 아니면 분석하지 않고 끝낸다. 분석 결과는 사용자가 정한 값(직접 고른 카테고리, 메모)을 덮지 않는다. 정리 전 · 정리 중 저장물의 카테고리 고르기와 정리 실패가 아닌 저장물의 다시 정리 요청은 거절한다(409). 카테고리 고르기는 처리 작업을 만들지 않는다.
- **메모**: 메모가 바뀌면 `ItemWriteService.changeMemo`가 메모와 임베딩 작업을 함께 저장한다. 정리 실패 저장물이면 메모 자동 분류 작업도 만든다(위 메모 규칙).
- **삭제**: 저장물 삭제 API는 행을 소프트 딜리트하고 `version`을 올리지 않는다. 이미지 저장물의 S3 파일 · `item_image` 행과 인스타그램 게시물의 썸네일 파일은 바로 지운다(7장 "이미지 저장물"). 진행 중인 처리 작업은 워커가 작업을 수행하거나 결과를 저장할 때 삭제를 보고 `ITEM_DELETED`로 끝낸다.
- **임베딩**: 분석이 끝나면 같은 트랜잭션에서 임베딩 작업을 만들고 커밋 뒤 발행한다. 메모 자동 분류는 카테고리만 저장하고 임베딩 작업을 만들지 않는다(메모를 바꿀 때 이미 등록한다). 벡터는 제목 + 요약 + 주제어 + 메모로 만들고(Gemini `gemini-embedding-2`, 768차원), 요약도 메모도 없으면 만들지 않는다. 메모를 지워 요약도 메모도 없게 된 저장물은 그 메모 변경의 임베딩 작업이 결과를 저장하는 트랜잭션에서 예전 벡터를 지워 채팅 검색에서 빠진다(PRD 4-4). 벡터를 저장하는 작업은 저장할지 지울지를 그때 저장물 행을 잠그고(`SavedItemRepository.findByIdLocked`) 다시 읽어 정한다. 다시 읽은 저장물에 요약이나 메모가 있는데 벡터를 만든 것과 다르면 저장하지 않고 정리 완료로도 바꾸지 않으며, 그 변경이 만든 임베딩 작업에 맡긴다. 요약도 메모도 없어진 경우는 여기에 들지 않아, 이 작업이 벡터를 지우고 정리를 마무리할 작업이면 벡터 없이 완료로 바꾼다. 잠금 때문에 메모 지우기는 이 트랜잭션이 끝난 뒤에 커밋되고 그 임베딩 작업이 뒤따라 지운다. 그래서 예전 메모를 읽고 늦게 끝난 작업이 지운 메모의 벡터를 되살리지 않는다. 외부 AI 로 보낼 수 없어 건너뛰는 작업도 외부 호출 없이 이 지우기만은 한다. 이 작업은 벡터를 저장하지 않으므로 잠그지 않고 읽어, 읽은 버전 이하의 벡터만 지운다. 임베딩 작업이 돌기 전까지는(보통 곧바로, 발행에 실패하면 다시 발행될 때까지) 예전 벡터로 검색 후보에 들어올 수 있다. 처음 정리는 벡터를 저장하는 트랜잭션에서 정리 완료가 된다. 처음 정리 중에 벡터를 끝내 만들지 못하면 정리 실패다. 정리가 끝난 저장물의 임베딩 실패는 화면 상태를 바꾸지 않는다.
- **벡터 재생성**: 정리 완료 저장물의 벡터가 없거나 지금 내용과 다르면 예약 작업(`ItemRecoveryScheduler`)이 임베딩 작업을 다시 만든다(`ItemWriteService.recreateEmbedding`). 만들지는 `EmbeddingRecreation`이 벡터와 임베딩 작업 기록으로 정하고, 따로 저장하는 값은 없다.
  - 대상: 요약이나 메모가 있는데 벡터가 없는 저장물, 벡터의 `saved_item_version`이 저장물의 `version`보다 낮은 저장물. 메모를 지워 내용이 없는데 벡터가 남은 저장물도 들며, 이때는 외부 호출 없이 벡터만 지운다.
  - 카테고리만 바뀌어 `version`이 오른 저장물은 뺀다. 벡터 재료가 같아 외부 AI 로 다시 보낼 이유가 없다. 재료를 바꾸는 일은 늘 임베딩 작업을 만들거나 대기 중인 작업에 맡기므로, 마지막 임베딩 작업이 벡터를 저장했으면(`DONE`이고 벡터의 `created_at`이 그 작업을 만든 뒤) 재료가 그대로다. 임베딩 작업이 겹쳐 돌아 어느 작업이 저장했는지 모르면 다시 만든다.
  - 외부 AI 로 보낼 수 없는 회원의 저장물과 진행 중인 정리 · 임베딩 작업이 있는 저장물은 뺀다. 정리 실패 저장물도 뺀다. 실패가 화면에 보여 사용자가 다시 정리할 수 있고, 벡터만 만들면 정리 실패를 완료로 바꿀지 따로 정해야 하기 때문이다.
  - 마지막 임베딩 작업이 실패했으면 1시간이 지난 뒤 1번만 다시 만든다. 짧은 장애에 횟수를 다 쓰지 않기 위해서다. 횟수는 저장물이 마지막으로 바뀐 뒤(`updated_at`) 실패한 작업으로 세어, 메모를 쓰거나 고치거나 지우면 새로 센다. 카테고리를 바꿔도 새로 세고, 이때는 한 번 더 만들 수 있다.
  - 마지막 임베딩 작업이 하루 한도 초과로 실패했으면 한도가 풀려도 만들지 않는다. 메모를 바꾸거나 재분류해 새 임베딩 작업이 생겨야 벡터가 생긴다.
  - 사유를 `MEMO_CHANGED`로 두어 화면 상태와 정리 상태 카드의 `requestedAt`이 바뀌지 않는다. 저장물 행을 잠그고 진행 중인 작업을 확인한 뒤 넣으므로 여러 인스턴스가 겹쳐 돌아도 하나만 생긴다.
- **정리 전에 멈춘 저장물**: 외부 AI 로 보낼 수 있는 회원의 정리 전 저장물인데 진행 중인 정리 작업이 없으면, 예약 작업(`ItemRecoveryScheduler`)이 처음 정리 작업을 다시 넣는다(`ItemWriteService.resumeStalled`). 다시 동의한 기록을 커밋한 뒤 작업 넣기가 실패한 저장물을 챙긴다. 처음 정리로 넣어 다시 정리 횟수에 세지 않는다. 잠그는 방식은 벡터 재생성과 같다.
- **외부 AI 전송 동의**: 분석 · 임베딩 작업은 링크 수집 · LLM · 임베딩을 부르기 전에 회원이 외부 AI 로 보낼 수 있는지(`MemberConsentService.isAiTransferAllowed`) 확인한다. 필수 약관 동의가 남았거나(외부 AI 전송 동의 기록이 없는 회원 포함) 철회한 회원은 보낼 수 없다. 보낼 수 없으면 아무것도 부르지 않고 결과를 저장하지 않은 채 작업을 끝낸다. 분석 작업은 시작할 때도 확인해, 처음 정리면 저장물을 정리 중으로 바꾸지 않는다. 시작할 때 철회 상태였다가 실행 전에 다시 동의했으면 실행할 때 정리 중으로 바꾼다. 이어지는 벡터 작업은 정리 중인 저장물만 정리 완료로 바꾸고, 다시 동의할 때의 이어 가기는 이 작업이 실행 중이라 넣지 못하기 때문이다. 건너뛴 작업을 끝내는 완료 트랜잭션(DONE으로 바꾼 뒤)에서는 회원 행을 잠그고(`MemberConsentService.isAiTransferAllowedLocked`) 동의를 다시 확인한다(`core/item/processing/ProcessingPause.kt`의 `pauseForAiTransferWithdrawal`). 할 일은 저장물 상태가 아니라 건너뛴 작업의 종류와 사유로 정한다. 같은 저장물에 다른 작업(메모 벡터와 다시 정리 등)이 함께 진행 중일 수 있기 때문이다. 그사이 다시 동의했으면 저장물 상태는 그대로 두고 같은 일을 다시 넣는다. 정리 작업은 처음 정리(INITIAL)로 넣고 시작할 때 정리 중이 되며, 벡터 작업은 같은 사유로 넣는다. 진행 중인 같은 종류의 작업이 있어 넣지 못하면 그 작업이 마무리한다. 철회가 이어지면 정리를 마무리할 작업일 때만 저장물을 정리 전으로 두고, 정리 실패로는 바꾸지 않는다. 정리 작업은 처음 정리 · 다시 정리(INITIAL · RETRY · AUTO_RETRY)면 정리 중이던 저장물을 정리 전으로 둔다. 카테고리가 없는 정리 실패의 다시 정리는 요청(I-3) 때 이미 정리 전으로 되돌리므로 따로 볼 상태가 없다. 벡터 작업은 완료 · 실패 때와 같은 기준(`core/item/processing/EmbedFinishesProcessing.kt`의 `embedFinishesProcessing`, 상태 전이 표 4번)으로 정리를 마무리하면 정리 중인 저장물을 정리 전으로 둔다. 철회 때 정리 중이던 저장물은 정리 전으로 보이고(PRD COMMON-03), 다시 동의하면 이어 간다. 카테고리가 있는 정리 실패 저장물의 다시 정리는 건너뛰지 않고 `RETRY_WITHDRAWN`으로 끝나 정리 전으로 두지도, 다시 넣지도 않는다(위 다시 정리 API 절). 이 저장물의 메모 벡터 작업도 정리 중이 아니므로 정리 전으로 두지 않는다. 메모 수정으로 만든 정리 작업과, 정리를 마무리하지 않는 메모 수정 · 재분류 벡터 작업은 화면 상태를 바꾸지 않는다. 재분류 정리 작업은 건너뛰지 않고 다시 시도하지 않는 실패(`RECLASSIFY_WITHDRAWN`)로 끝나, 다시 넣지 않고 상세에 결과가 없다(재분류 하루 한도를 재분류 작업 수로 센다). 재분류 정리 작업은 지금 보낼 수 있는지 대신 요청부터 끝날 때까지 동의를 유지했는지(`MemberConsentService.keptAiTransferConsent`)를 봐, 철회했다가 다시 동의했어도 결과 없이 끝낸다. 실행 중에 철회한 뒤 다른 오류로 실패한 작업도 상세에서는 결과가 없다(`ReclassifyTimeLimit.withdrewBefore`). 약관 동의(A-4)를 받은 뒤 회원이 외부 AI 로 보낼 수 있으면, 새 동의 기록이 없어도 `MemberTermsService.agreeToTerms`가 `AiTransferConsentListener`를 부르고, 구현인 `ItemService`가 `resumePendingItems`로 지우지 않은 정리 전 저장물마다 처음 정리 작업(ANALYZE · INITIAL)을 넣고 발행한다. 동의 기록을 커밋한 뒤 작업 넣기가 실패해도 다시 동의하면 이어 가게 하려는 것이다. 다시 동의로 정리 작업을 넣는 경로는 둘이다. 하나는 이어 가기로, `ItemService.enqueueAnalyze`가 작업을 넣고(저장소가 커밋) 바로 발행한다. 한 번에 담은 것은 50개씩 묶어 넣기만 하고 차례가 되면 예약 작업이 발행한다(7장 '차례를 기다리는 작업'). 다른 하나는 위의 건너뛴 작업의 완료로, 넣은 작업은 처리 작업 서비스가 커밋 뒤 이어지는 작업으로 발행한다. 동의 기록(회원 행 UPDATE)은 완료 트랜잭션의 잠금을 기다리므로, 다시 동의가 먼저 커밋되면 완료 트랜잭션이 넣고, 늦으면 이어 가기가 정리 전이 된 저장물을 찾아 넣는다. 두 경로가 모두 넣지 못한 저장물은 예약 작업이 넣는다(위 정리 전에 멈춘 저장물). 정리 작업은 세 경로 모두 다시 정리 횟수에 세지 않도록 처음 정리로 넣고, 같은 저장물에 진행 중인 정리 작업이 있으면 넣지 않는다(정리 작업 유일 인덱스). 완료 트랜잭션은 작업 행(DONE으로 UPDATE) 뒤에 회원 행을 잠그고, 재분류 요청은 회원 행을 잠근 뒤 같은 저장물의 정리 작업을 넣다가 커밋 전의 작업 행을 기다릴 수 있어 둘이 교착될 수 있다. 같은 저장물에 다시 정리가 실행 중일 때 다시 동의와 재분류 요청이 겹쳐야 하는 드문 경우이고, PostgreSQL 이 한쪽을 롤백한다. 작업 완료가 롤백되면 다시 시도할 수 있는 실패(`JOB_UNEXPECTED_ERROR`)로 다시 실행되고, 재분류 요청이 롤백되면 그 요청은 500이다. 잠금 순서를 맞추지 않고 이렇게 둔다. 채팅 답변은 질문 벡터를 만들기 전에 같은 기준으로 확인하고, 보낼 수 없으면 `ERROR`로 끝낸다.
- **동시 처리 수**: 워커의 동시 처리 수에 상한(`WORKER_CONCURRENCY`)을 두고, 한 번에 받는 메시지 수를 비어 있는 처리 칸 수로 제한한다. 처리마다 링크 본문 · LLM 응답을 메모리에 두고 단계마다 DB 커넥션을 쓰므로, worker 컨테이너의 메모리 상한과 DB 풀(6개) 안에 두기 위해서다.
- 분석(LLM 호출)은 트랜잭션 밖에서 한다. 실행 잡기와 결과 저장이 각각 따로 커밋된다. ([.claude/rules/architecture.md](../.claude/rules/architecture.md)의 트랜잭션)
- **처리 상태 전달**: 웹이 처리 상태를 폴링한다. 서버가 화면으로 밀어 주지 않는다.
- **큐 교체 경계**: 큐 서비스를 바꾸면 `JobQueue` 구현만 바꾼다. 실행 잡기와 작업을 수행하는 서비스는 그대로 쓴다.

### 예약 작업

스케줄러는 `worker`에 두는 진입점이다. 시각이 되면 `core`의 서비스를 호출할 뿐, 로직을 갖지 않는다. 간격(`fixedDelay`)으로 도는 작업은 스레드 하나를 나눠 쓰므로(가상 스레드를 켠 Spring 스케줄러), 저장물을 끝까지 훑는 것처럼 오래 걸릴 수 있는 작업은 cron으로 둔다. cron 작업은 저마다 다른 스레드에서 돈다.

| 작업 | 시점 |
| --- | --- |
| 발행이 빠졌거나 메시지를 잃은 처리 작업, 멈춘 처리 작업 재발행 (`JobRepublishScheduler`) | `job.republish-interval` |
| 차례를 기다리는 정리 작업(한 번에 담기 · 모두 다시 정리 · 자동으로 한 번 더 정리)을 발행 (`WaitingJobScheduler`, 7장 '차례를 기다리는 작업') | 1초 간격 (`job.waiting-publish-interval`) |
| 처음 정리 · 다시 정리를 시작하고 5분이 지나거나 1시간 안에 시작하지 못한 저장물을 정리 실패로 끝냄 (`ProcessingDeadlineScheduler`, 위 정리 5분 마감) | 5초 간격 (`item.processing-deadline-check-interval`) |
| 진행 중인 정리 작업 없이 정리 전에 멈춘 저장물에 처음 정리 작업을 다시 넣음 (`ItemRecoveryScheduler`, 위 정리 전에 멈춘 저장물). 한 번에 100개까지 만들고 나머지는 다음에 만든다 | 10분마다 (`item.stalled-item-resume-cron`) |
| 벡터가 없거나 낡은 정리 완료 저장물의 임베딩 작업을 다시 만듦 (`ItemRecoveryScheduler`, 위 벡터 재생성). 한 번에 100개까지 만들고 나머지는 다음에 만든다 | 1시간마다 (`item.embedding-recreate-cron`) |
| 30초 넘게 만드는 중인 채팅 답변을 `ERROR`로 끝냄 (`ChatStaleAnswerScheduler`). UPDATE 한 문장이다(위 채팅 규칙) | 10초 간격 (`chat.stale-answer-check-interval`) |
| 만료된 리프레시 토큰 삭제 (`RefreshTokenCleanupScheduler`). `expires_at`에서 7일이 지난 행을 조회 없이 DELETE 한 문장으로 지운다. 폐기된 행도 그 전에는 남긴다. 7일을 더 두는 이유는 "애플 서버 알림"에 있다 | 하루 한 번 (`auth.expired-refresh-token-cleanup-interval`) |
| 일어난 지 90일이 지난 행동 이벤트 삭제 (`BehaviorEventCleanupScheduler`). 90일은 `BehaviorEventService.RETENTION` 하나에 둔다. 이벤트 이름을 가리지 않고 `occurred_at`만 보고 DELETE 한 문장으로 지운다. 이름별로 지우면 코드에서 뺀 이름의 행이 남는다 | 하루 한 번 (`metric.expired-behavior-event-cleanup-interval`) |
| 탈퇴한 지 30일이 지난 회원의 데이터 삭제 (`WithdrawnMemberCleanupScheduler`, 아래 탈퇴 회원 삭제) | 매일 02:30 KST (`member.withdrawn-member-cleanup-cron`) |
| 지운 저장물의 이미지 · 썸네일과, 업로드만 하고 25시간 넘게 저장하지 않은 이미지 삭제 (`ItemImageCleanupScheduler`, 7장 "이미지 저장물"). 100개씩 읽어 다 지울 때까지 한다 | 매일 04:00 한국 시간 (`item.image.cleanup-cron`) |

탈퇴 회원 삭제(`WithdrawnMemberCleanupService`)는 아래를 지킨다.

- 30일은 날짜가 아니라 탈퇴 시각(`withdrawn_at`)부터 잰다. 30일이 지난 뒤 처음 오는 02:30에 지운다. 서버 스냅샷(03:00)과 DB 백업(03:30)보다 먼저 돌아 그날 백업부터 빠진다. 이미 만든 백업에는 백업 보관 기간만큼 남는다.
- 회원마다 저장물(이미지 파일 · `item_image`, 썸네일 파일 → 처리 작업 → 키워드 · 벡터 → 저장물 → 한 번에 담은 기록)과 대화(관련 저장물 → 메시지 → 대화)를 지우고, **회원 행과 로그인 수단은 마지막에** 지운다. 저장물, 대화, 회원은 각각 한 트랜잭션이고, 이미지는 그 전에 한 장씩 지운다.
- 중간에 실패하면 회원 행이 남아 다음 날 다시 대상이 된다. 그래서 재시도할 일을 따로 저장하지 않는다. 한 회원이 실패해도 다음 회원을 이어서 지운다. 서버가 그 시각에 떠 있지 않았어도 다음 날 함께 지운다.
- 탈퇴한 지 33일이 지나도 지우지 못하거나, 지울 회원 목록을 읽지 못하면 경보가 울린다([deployment.md](deployment.md) 7절 "운영 서버 관측").
- 남기는 것: LLM 사용량(`llm_usage`, 통계), 행동 이벤트(90일 뒤 따로 지움), 탈퇴 사유(회원과 연결하지 않음), 집계 제외 회원(사람이 관리). 회원 데이터를 담는 테이블을 새로 만들면 여기에 넣어 지운다. 빠뜨리면 `WithdrawnMemberCleanupStorageTest`가 실패한다.
- 이미지 파일처럼 DB 밖에 둔 데이터는 이 테스트가 잡지 못한다. 이미지는 `ItemService`가 파일을 먼저 지우고 `item_image` 행을 나중에 지운다. 파일 이름이 무작위라 행을 먼저 지우면 어떤 파일인지 찾을 수 없다. 파일 삭제는 외부 호출이라 트랜잭션 밖에서 한다. 파일을 지우지 못하면 그 회원은 저장물도 남기고 다음 날 다시 지운다. 썸네일 파일(`thumbnail_key`)도 이렇게 하고, 저장물에 다른 파일을 붙일 때도 이렇게 한다.

집계는 설계 기준 규모(회원 100명, 회원당 저장물 수백 건)라 쿼리로 처리한다. 배치 프레임워크는 쓰지 않는다.

## 9. 공통 규약

- **API 경로**: `/api/v1/...`
- **응답 포맷**: HTTP 상태 코드를 그대로 쓰고, 본문은 아래 형태로 통일한다. 형식은 `api`의 `web/common`(`ApiResponse`, `ErrorResponse`)에 있다.
  - 성공: `{ "data": { ... } }`
  - 실패: `{ "code": "ITEM_NOT_FOUND", "message": "..." }`
- **에러 처리**
  - 도메인은 HTTP를 모른다. 에러 코드는 분류(`ErrorCategory`: `BAD_REQUEST`, `UNAUTHORIZED`, `FORBIDDEN`, `NOT_FOUND`, `CONFLICT`, `TOO_MANY_REQUESTS`, `UPSTREAM_RATE_LIMITED`, `SERVICE_UNAVAILABLE`, `INTERNAL`)만 가지고, HTTP 상태는 `api`가 분류를 보고 정한다. 요청 본문이 상한을 넘은 이미지 올리기만 예외로, 분류가 400인 `IMAGE_TOO_LARGE`를 413으로 답한다. `UPSTREAM_RATE_LIMITED`(외부 서비스의 호출 한도 초과)와 `SERVICE_UNAVAILABLE`(외부 서비스에 닿지 못함·외부 서비스 실패)은 둘 다 503이고, 외부 연동(카카오 · 애플 · LLM · 링크 수집 · 이미지 저장소)의 `*_RATE_LIMITED`와 `*_UNAVAILABLE`이 쓴다. `IMAGE_RATE_LIMITED`는 올리기 메모리 자리가 10초 안에 나지 않을 때도 쓴다. LLM · 링크 수집 오류는 처리 작업과 채팅 답변 안에서 끝나 지금은 API 응답으로 나가지 않는다. 분류는 쓸 곳이 생길 때 추가한다.
  - 에러 코드는 `ErrorCode`를 구현한 기능별 enum으로 `core`의 해당 기능 패키지에 둔다(`AuthError`만 예외로 `member`에 둔다. 10장). 응답의 `code`는 enum 이름이고, 기능 간 겹치지 않게 기능 이름으로 시작한다 (예: `ITEM_NOT_FOUND`). 공통 코드는 `core/common/error/CommonError`.
  - 서비스는 `AppException(에러 코드, 상세)`를 던진다.
  - 응답 메시지는 에러 코드에 정의된 문구만 쓴다. 상세 사유는 로그에만 남긴다.
  - 변환은 `api`의 `GlobalExceptionHandler` 한 곳에서 한다. 실패를 남기는 로그 수준은 `.claude/rules/logging.md`를 따른다. `UPSTREAM_RATE_LIMITED`는 503이어도 ERROR로 남기지 않는다. 호출이 몰려 외부 서비스가 거절한 것이고 우리 장애가 아니라 장애 경보(ERROR 로그 수)에 넣지 않는다. ERROR 건수는 경보 `app-error-spike`가 센다([.claude/rules/logging.md](../.claude/rules/logging.md)).
- **API 문서**: API 규격의 원본은 spec 레포(`depromeet/checkout-spec`)의 `be/` 폴더다. springdoc이 `/swagger-ui.html`에 만드는 문서는 참고용이고, `prod` 프로필에서는 꺼 둔다. 개발 서버 전용 API(`api/web/dev`)는 `develop`에만 있고 `main`에는 없다. `@Profile("!prod")`라 운영에서는 경로가 생기지 않고, Swagger "개발용" 태그에 보인다. 개발용 토큰 발급(`web/dev/DevAuthController`)도 `@Profile("!prod")`이고, "개발용" 태그를 Swagger 맨 위에 둔다. develop에만 두는 규칙은 [conventions.md](conventions.md)에 있다. `POST /api/v1/dev/tokens?tester=1`은 테스트 회원(1~5, 비우면 공용)의 토큰을 준다. 회원이 없으면 약관에 모두 동의한 상태로 만든다. `GET /api/v1/dev/apple/login`은 애플 화면을 거쳐 `/api/v1/dev/apple/callback`에서 실제 애플 로그인을 하고 토큰을 보여 준다. 카카오도 같은 방식이다(`GET /api/v1/dev/kakao/login`, `/api/v1/dev/kakao/callback`). 여기까지는 토큰 없이 부른다(`DevConfig`). 한도 초기화 `POST /api/v1/dev/members/me/daily-limits/reset`은 토큰이 필요하고 토큰 주인의 이번 주 저장 한도와 오늘 하루 한도만 되돌린다. 개발 서버는 누구나 부를 수 있어 실제 회원을 골라 토큰을 받는 방법은 두지 않는다. develop에만 두는 규칙은 [conventions.md](conventions.md)에 있다.
- **상태 확인**: actuator의 `/actuator/health`만 바깥에 연다. 배포 후 확인과 외부 상태 점검에 쓴다. 운영은 앱 지표(`/actuator/prometheus`)도 열지만 서버 안 Alloy만 읽는다([deployment.md](deployment.md) 7절 "앱 지표"). 힙 덤프·환경변수 같은 엔드포인트는 비밀값이 드러날 수 있어 열지 않는다.
- **로그**: 수준, 문구 형식, 키, 남기면 안 되는 것, 경보가 읽는 문구는 `.claude/rules/logging.md`에 둔다.
- **테스트**: 계층별 방식과 규칙은 [docs/testing.md](testing.md)에 둔다.
- **스키마 관리**: Flyway. 애플리케이션은 스키마를 만들지 않는다(`ddl-auto: validate`).
- **시간**: UTC 저장, 응답은 ISO-8601
- **프로필과 환경변수**: `local` / `dev` / `prod`. 목록과 주입 방법은 [docs/deployment.md](deployment.md)에 둔다. 값은 코드·설정·문서에 넣지 않는다.

## 10. 결정 기록

| 결정 | 이유 |
| --- | --- |
| API와 워커·스케줄러를 같은 이미지의 두 컨테이너로 | 한 프로세스면 가져오기 작업이 몰리거나 워커 쪽이 메모리를 넘길 때 API까지 느려지거나 죽는다. 서버 비용이 메모리 크기로 정해지므로 서버를 늘리지 않고 같은 서버 안에서 메모리 상한을 나눈다. 같은 이미지를 역할 플래그로 띄워 빌드 · 이미지 · 배포 절차를 늘리지 않는다 |
| 배포 중 끊김 허용 | 무중단 배포의 복잡도를 감수할 규모가 아니다. 중단된 처리 작업은 SQS 재전송과 스케줄러 재발행으로 다시 처리된다 |
| 환경은 local / dev / prod | 개발 서버에서 확인한 구성을 운영에 그대로 쓴다. 운영은 별도 AWS 계정의 Lightsail 한 대이고 Terraform으로 관리한다 |
| 멀티모듈 4개 (`core`, `infra`, `api`, `worker`) | 지키려는 규칙을 컴파일러가 강제하게 한다. 코드 대부분을 에이전트가 쓰므로, 문서로만 둔 규칙보다 컴파일 오류가 확실하다 |
| 화살표가 `core`를 향하는 의존 방향 | `core`가 DB 모듈을 알면 DB 기술을 더하거나 바꿀 때 `core`를 고쳐야 한다 |
| DB와 외부 연동 구현을 `infra` 한 모듈에 패키지로 구분 | 둘 다 "`core`의 경계 인터페이스를 구현한다"는 같은 역할이다. 모듈을 나눠 얻는 것은 둘이 서로를 부르지 못하게 하는 것뿐인데, 그것은 아키텍처 테스트로 막는다 |
| 워커·스케줄러를 `worker` 모듈로 분리, 실행 모듈은 `api` 하나 | 컨트롤러와 워커가 서로의 코드를 부르지 못하게 하고, 따로 띄울 때 옮길 코드가 없게 한다. `worker` 전용 실행 모듈을 두지 않는 이유는 이미지 · 빌드가 두 벌이 되기 때문이다. 컨테이너는 역할 플래그로 나눈다 |
| 로그인 · 토큰 · 탈퇴를 `core/member`에서 `core/auth`로 뗌. 참조는 `auth` → `member` 한 방향 | 로그인은 제공자(카카오 · 애플)와 토큰 규칙으로 바뀌고, 회원 · 약관 · 동의는 저장물 · 채팅 · LLM 이 함께 쓴다. 탈퇴는 제공자 연결 끊기와 리프레시 토큰 삭제를 함께 하고 탈퇴 이벤트와 탈퇴 사유를 지표로 남기므로 `auth`에 둔다. 그래서 회원이 지표를 참조하지 않는다. 로그인 수단(`MemberCredential`)은 내 정보와 같은 계정 찾기도 쓰고 회원 저장소가 함께 저장하므로 `member`에 둔다. `AuthError`는 둘이 함께 써서 `member`에 둔다 |
| 데이터를 바꾸는 것은 그 데이터를 가진 기능만 함. 인증(`auth`)은 `refresh_token`에, 회원(`member`)은 `member` · `member_credential`에 씀. 가입 · 탈퇴 저장은 `auth`가 `MemberAccountService`에 맡김 | 인증은 "누구인지 확인됐는지", 회원은 "우리 회원인지와 어떤 상태인지"에 답한다. 두 기능이 같은 행을 바꾸면 회원 상태 규칙을 고칠 때 양쪽을 확인해야 한다. 읽기는 상태를 바꾸지 않아 저장소를 직접 읽게 둔다. 처리 작업은 여러 기능이 함께 쓰는 기반이라 예외다 |
| `core`의 기능 사이 참조 방향을 표로 정하고 아키텍처 테스트로 강제 | 한 모듈 안이라 컴파일러가 막지 못한다. 기능이 서로 돌아서 참조하면 하나를 고칠 때 나머지도 확인해야 하고 따로 떼어 낼 수 없다. 코드 대부분을 에이전트가 쓰므로 리뷰보다 빌드 실패가 확실하다. |
| 회원이 다시 동의했을 때 저장물이 정리를 이어 가는 일은 회원 쪽 인터페이스(`AiTransferConsentListener`)를 `ItemService`가 구현 | 회원이 저장물 서비스를 직접 부르면 저장물 → 회원 참조와 맞물려 서로 돈다. Spring 이벤트로 알리면 누가 이어받는지 코드에서 잘 보이지 않고 `core`가 쓰는 Spring 범위도 넓어진다. 컨트롤러가 두 서비스를 차례로 부르면 진입점에 로직이 생기고, 다른 진입점이 생기면 빠뜨릴 수 있다. 인터페이스는 부르는 순서와 실패했을 때의 동작이 직접 부를 때와 같다 |
| 탈퇴 30일 뒤 삭제는 회원 쪽 인터페이스(`MemberRetentionExpiredListener`)를 `ItemService` · `ChatService`가 구현 | 스케줄러가 기능별 서비스를 차례로 부르면 지우는 순서와 실패 처리가 진입점에 들어간다. DB의 연쇄 삭제(FK cascade)는 지금 없는 FK를 모두 더해야 하고, DB 밖에 둔 데이터(이미지 파일)를 지울 수 없다 |
| 링크(주소 읽기, 사이트 표, 수집 경계)를 `core/item`에서 `core/link`로 뗌 | 링크가 저장물에서 쓰던 것은 플랫폼 · 수집 수준 값뿐이라, 그 값을 링크로 옮기면 저장물 → 링크 한 방향이 된다. 저장할 링크를 정규화하는 `SavedLink`와 원문 보기 주소 `OriginalUrl`은 저장물 규칙이라 `item`에 둔다. 앞으로 묶음을 뗄 때도 파일 수가 아니라 참조가 한 방향인지로 정한다. 서로 참조하는 채로 나누면 파일만 흩어지고 여전히 함께 고쳐야 한다. 옮기기와 로직 변경은 PR 을 나눈다. 섞이면 옮긴 줄 사이에서 바뀐 동작을 찾기 어렵다 |
| 정리 작업을 수행하는 파일을 `core/item/processing`으로 묶고, 정리 5분 마감 · 진행 상태 계산 · 실패 코드는 `core/item`에 둠 | 작업 수행은 저장물의 모델 · 저장소를 쓰지만 저장물 쪽은 작업 수행을 부르지 않아 한 방향으로 떼어진다. 마감 · 진행 상태 · 실패 코드는 서비스와 화면 상태 계산도 써서, 함께 옮기면 두 패키지가 서로 참조한다. 링크와 달리 저장물 없이 설 수 없어 기능 패키지가 아니라 하위 패키지로 둔다 |
| 헥사고날 구조를 전부 따르지 않음 | 의존 방향을 안쪽으로 모으는 것과 바깥 경계의 인터페이스는 가져온다. 서비스마다 두는 입력 인터페이스, 유스케이스별 클래스, 계층마다의 모델 변환은 가져오지 않는다. 구현이 하나뿐인 인터페이스와 변환 코드는 2명 규모에서 비용만 든다 |
| Spring MVC + 가상 스레드, WebFlux 미사용 | JPA가 블로킹이라 WebFlux의 이점을 얻기 어렵고, 오래 걸리는 LLM 호출은 워커가 요청 밖에서 처리한다. 응답을 기다리는 동안 스레드를 잡는 문제는 가상 스레드로 푼다 |
| 트랜잭션은 서비스의 `@Transactional`, 외부 호출이 낀 흐름은 저장소 메서드 단위 커밋 | 함께 저장할 일이 많은 요청 처리에서는 묶는 쪽이 기본이어야 실수가 적다. 외부 호출을 기다리는 동안 DB 커넥션을 잡지 않으려고 그 흐름만 끊는다 |
| 컬렉션 현황 · 목록 · 인사이트 · 정리 상태 확인(S-12) · 확인이 필요한 정보(S-13)는 서비스의 조회 메서드에 REPEATABLE READ 읽기 전용 트랜잭션을 둠 | 정리 중인 개수는 저장물과 처리 작업을 함께 읽어야 정해지고, 카테고리별 개수와 같은 시점이어야 한다. 정리가 끝나는 순간에 나눠 읽으면 정리 중인 개수는 0인데 카테고리 개수는 정리 전 값인 응답이 나온다. 두 값은 저장소가 다르고 저장소 구현은 서로 부르지 않으므로, 둘을 함께 부르는 서비스에서 묶는 방법뿐이다. 인사이트도 처리 작업으로 뺄 저장물을 정한 뒤 개수와 썸네일을 나눠 읽어 같다 |
| 서비스 테스트는 직접 만든 가짜 구현으로, 쿼리는 실제 PostgreSQL로 | 목은 구현을 그대로 따라 적기 쉬워 틀린 코드도 통과시킨다. 쿼리는 실행해 봐야 검증된다. 상세는 [testing.md](testing.md) |
| 상태 변경 규칙은 도메인 모델의 메서드에, 조회 전용 화면은 조회 모델로 | 전이 규칙이 서비스에 흩어지면 검사가 빠지기 쉽다. 반대로 보여 주기만 하는 조회까지 도메인 모델을 만들었다가 바꾸는 것은 비용만 든다 |
| 서비스는 기능당 하나로 시작 | 조회용·변경용 분리의 이점(읽기 전용 DB 분리, 큰 파일 나누기)이 지금은 없다. 트랜잭션 경계 · 순환 호출, 다른 기능이 부르는 진입점이면서 바뀌는 이유가 다른 묶음, 요청마다 부르는 작은 회원 확인일 때만 나누고, 의존 수나 파일 길이만으로는 나누지 않는다(아래 두 행) |
| 채팅 검색(`searchRelated`)만 `ItemSearchService`로 뗀다(의존: 저장물 저장소, `LlmService`, 검색 기준값). 가져오기 · 컬렉션은 `ItemService`에 함께 둠 | 채팅 검색은 채팅 답변이 부르는 진입점이고, 검색 기준값 · 벡터 방식(pgvector 등)처럼 가져오기 · 컬렉션과 다른 이유로 바뀐다. 검색만 쓰는 의존(`LlmService`, 검색 기준값)은 `ItemSearchService`만 갖는다. 가져오기와 컬렉션은 같은 저장물 상태(정리 상태, 카테고리, 컬렉션 기준)를 다뤄 함께 바뀌므로 나누지 않는다 |
| 컨트롤러가 부르는 로그인 · 회원 서비스는 셋으로 나눈다(예약 작업만 부르는 `WithdrawnMemberCleanupService`는 7장): `AuthService`(로그인 · 가입 · 탈퇴 · 애플 서버 알림), `TokenService`(토큰 발급 · 재발급 · 로그아웃 · 만료 정리), `MemberTermsService`(약관 · 내 정보. `agreeToTerms`, `termsAgreementStatuses`, `withdrawTerms`, `myInfo`) | 셋은 바뀌는 이유가 다르다. 로그인 · 탈퇴는 로그인 제공자(카카오 · 애플의 로그인과 연결 끊기, 애플 서버 알림)를 알아야 하고 제공자가 늘거나 바뀌면 바뀐다. 토큰은 발급 · 회전 · 재사용 판정 규칙으로 바뀌고, 만료 토큰 정리 예약 작업이 토큰만 의존한다. 약관 · 내 정보는 약관 버전과 동의 규칙으로 바뀌고, 다시 동의할 때 정리를 이어 가느라 `AiTransferConsentListener`에 의존하는 것은 이쪽뿐이다 |
| 소셜 로그인은 제공자(`AuthProvider`)와 로그인한 곳(`OAuthAuthorization`의 경우)을 나눠 받고, 연결 끊기는 로그인 수단을 통째로 받음 | 같은 제공자라도 웹과 앱 SDK 는 받는 값이 다르다. SDK 에는 리다이렉트 URI 가 없고 client_id 도 다를 수 있다. 제공자마다 클래스를 플랫폼 수만큼 두면 사용자 조회 · 연결 끊기가 겹친다. 경우를 `sealed`로 두면 로그인하는 곳을 더할 때 제공자마다 받을지를 정해야 컴파일된다. 어떤 client_id 를 쓸지와 그 설정값은 제공자 구현만 안다. 연결을 끊을 때 필요한 값은 제공자마다 다르다. 카카오는 회원번호로 끊고, 애플은 로그인할 때 받은 토큰과 그때의 client_id 가 필요하다. 그런 값은 제공자 구현이 돌려준 것을 로그인 수단에 보관만 한다. 앱은 웹뷰로 웹 로그인을 그대로 쓰므로 지금은 웹 경우만 둔다. 앱 SDK 로그인을 더할 때(적용 전)는 요청에 로그인한 곳을 받되 없으면 웹으로 보고, 그곳에 맞지 않는 값이 오거나 필요한 값이 빠지면 요청을 받는 곳에서 400 으로 거절한 뒤 해당 경우로 바꾼다 |
| 링크 수집기(`HttpLinkContentFetcher`)는 같은 패키지 안에서 파일로 나눈다: 요청 흐름(진입점), 내부 주소 판정(`PublicAddressOnly`), robots.txt(`RobotsTxt`), HTML 추출(`HtmlExtractor`), 인스타그램 게시물 페이지(`InstagramPostPage`), 주소 다루기(`LinkUrls`). 패키지는 나누지 않음 | 내부 주소 판정 같은 보안 규칙을 수집기 전체를 거치지 않고 표 형태로 직접 검증하려는 것이다. 수집기 구현에만 쓰는 코드라 패키지를 나눌 이유는 없다. 나눈 파일의 판정 함수는 같은 모듈의 테스트가 직접 부르도록 `internal`로 둔다 |
| ID 하나로 바꾸는 저장소 메서드는 회원을 받지 않음. 소유 확인은 서비스가 내 저장물 찾기로 먼저 함. 판정(누구 것인지, 살아 있는지)은 `SavedItem` 메서드, 찾기(살아 있는 것만, 지운 것 포함, 여러 개, 없으면 404)는 `core/item`의 한 파일(`FindMine.kt`) | 처리 상태 · 분석 결과를 바꾸는 메서드는 워커도 쓴다(회원 요청이 아니다). 사용자 요청 전용 메서드(메모 · 삭제 · 확인 · 북마크 · 본 횟수)에만 회원 조건을 넣으면 같은 저장소 안에서 규칙이 둘로 갈리고, 메서드 · 가짜 구현 시그니처가 모두 바뀐다. 대신 확인을 빠뜨리지 않게 찾기를 한 파일에 모은다. 다른 회원의 저장물을 없는 것과 같게 404 로 두어 남의 저장물 ID 가 있는지 드러내지 않는다. 지운 것 포함 찾기는 삭제가 이미 지운 저장물에 204 로 끝나게 하려는 것이다. 워커의 `findById`는 사용자 요청이 아니라 대상이 아니다 |
| 저장소 인터페이스는 애그리거트 단위. 저장소는 자기 애그리거트의 테이블만 읽고 씀. 처리 작업 저장소의 저장물 화면 · 한도 조회는 `ProcessingJobRepository`에 두고 `saved_item`을 조인함. 채팅 메시지 저장소의 회원별 하루 답변 수는 같은 기능의 `chat`을 조인함 | 화면 · 한도 조회를 다른 인터페이스로 빼면 같은 테이블을 저장소 둘이 읽고 인터페이스 · 가짜 구현이 둘로 는다. 회원별 재분류 · 다시 정리 수와 컬렉션 카드 · 현황의 진행 상태를 정하는 작업(`findUnsettledByMember`)은 처리 작업 행에 회원이 없어 `saved_item` 조인이 필요하다. 처리 작업은 저장물 처리를 담는 공용 기반이라 이 조인을 예외로 둔다. 채팅 메시지 저장소의 회원별 하루 답변 수(`countAnswersSince`)도 메시지 행에 회원이 없어 같은 기능의 `chat`을 조인한다. 같은 기능 안이라 다른 기능의 규칙이 새지 않고, 메시지에 회원 번호를 두려면 컬럼을 더해야 해 예외로 둔다 |
| 채팅 저장소는 저장물 테이블을 읽지 않는다. 채팅은 저장물 기능의 서비스(`ItemService.memberState` · `summaries`)에 회원의 저장물 상태(저장물 유무, 정리 중 여부)와 ID 목록의 요약(관련 저장물의 지금 제목 · 메모 · 메모만 여부 · 저장일 · 원문 주소(유튜브 시작 시점 포함) · 삭제 여부. 지운 저장물도 저장일을 준다)을 묻는다. 채팅 엔티티는 저장물을 ID 로만 잇는다 | 저장물 규칙("지운 저장물은 세지 않는다", 정리 중의 기준)을 저장물 기능 한 곳에 둔다. 채팅 JPQL 이 같은 조건을 다시 적으면 저장물 규칙이 바뀔 때 채팅이 따라가지 못한다. 관련 저장물은 조회 두 번(관련 저장물 ID, 그 ID 들의 요약)이고, 화면의 답변들의 ID 를 모아 한 번에 묻는다. 결정 19(읽을 때 지금 값을 준다)를 따른다 |
| 저장소 조건이 다시 적는 도메인 판정 값(메모 · 카테고리를 바꿀 수 있는 처리 상태 등)은 `core`의 도메인 모델에 한 번 둠 | 도메인 판정(`SavedItem.canEditMemo` 등)과 저장소 조건 · 가짜 구현의 상수가 따로 있으면, 하나만 바뀔 때 서비스 검사는 통과하고 UPDATE는 0건이 된다. 메모는 이때 저장되지 않았는데 성공으로 응답할 수 있다. 저장소 구현이 도메인 값에 묶이는 것은 `infra`가 원래 `core`에 의존하므로 비용이 없다 |
| 컬렉션 · 정리 상태 목록 조건은 저장소 파일 안 상수로 뽑아 `@Query`에서 이음. 첫 페이지와 이어 받기 쿼리는 합치지 않음 | 같은 조건이 여러 쿼리에 글자 그대로 반복돼 하나를 빠뜨리면 목록과 개수 · 현황이 어긋난다. 컬렉션 기준은 처리 상태와 카테고리 둘로 정해져(`SavedItem.isInCollection`) 상태 집합 하나로 옮길 수 없으므로, 조건 전체를 문자열 상수로 둔다. 쿼리를 합치면 커서가 null 인 조건 때문에 실행 계획이 달라질 수 있어 상수로 잇는 데서 멈춘다 |
| 규칙 표에 있는 판정 · 변환은 두 기능 이상(또는 한 기능의 두 곳 이상)에 있으면 한 곳에 두고 예외를 두지 않음. 표에 없는 것을 모으려면 이 장에 행을 넣고 사람 확인을 받은 뒤 표에 더함. 지금 표: 외부 AI 전송 동의 확인 · 거절(채팅 답변 포함, `MemberConsentService`), 회원 없음 401(`member` 안 한 함수), 외부 연동 오류 변환(`infra/external`의 `ExternalErrors`), 내 저장물 찾기(`core/item` 한 파일), 처리 작업 실패 코드(기능 패키지 한 파일), 처리 작업의 상태 · 사유 분류(`core/job` enum), 컬렉션에 남긴 다시 정리의 동의 확인(`core/item`의 실패 코드 파일), 채팅의 메시지 찾기 · 하루 질문 한도 계산(`core/chat`의 `ChatMessageLookup.kt`). 회원 행을 잠가야 하는 곳(저장 · 재분류 · 다시 정리)은 `MemberConsentService`가 잠그고 거절까지 한 뒤 돌려준 `Member`로 뒤 판정을 함 | 예외를 하나 두면 그 자리부터 기준이 다시 갈린다. 대상을 "같은 판정"이라는 말로만 정하면 여러 파일 · 기능에 흩어진 흔한 조건까지 모으라고 읽혀 이슈 범위를 넘으므로, 대상은 표로 정하고 늘리는 일은 사람이 정한다. 도메인 판정 값과 저장소 파일 안 조건 상수는 따로 정한 규칙(바로 위 두 행)을 따른다. 서비스마다 거절을 만들면 회원 없음과 거절이 서로 다른 코드로 나가거나, 거절 이유를 남기지 않고 403 을 만드는 경로가 생긴다. 재분류 · 다시 정리는 잠가서 읽은 회원으로 철회 이력도 보므로 `Member`를 돌려받아야 한다 |
| 회원 행이 없을 때의 401은 `member` 기능 안 한 함수(`MemberLookup.kt`)로 만듦 | 같은 판정의 로그 상세 문구가 여러 가지로 갈리면 로그로 찾기 어렵다. 다른 기능에서 회원 없음을 만나는 곳은 동의 확인과 탈퇴다. 동의 확인은 `MemberConsentService`를 거치고, 탈퇴(`auth`)는 동의와 상관없이 되어야 해서 이 함수를 직접 부른다. 토큰 재발급은 없는 회원을 탈퇴한 회원과 묶어 리프레시 토큰 거절(`AUTH_INVALID_REFRESH_TOKEN`)로 답하므로 대상이 아니다 |
| 처리 작업의 진행 중 상태와 사유 분류(처음 정리 · 다시 정리 · 자동으로 한 번 더 정리, 자동 분류, 메모 자동 분류)는 `core/job`의 enum(`JobStatus.isActive`, `JobReason.isProcessing` · `isAutoClassify` · `isMemoClassify`)에 한 번 둠. JPQL · SQL 문자열과, 쿼리마다 다른 사유 집합은 그대로 직접 적음 | 상태나 사유가 늘 때 같은 분류를 다시 적은 곳 하나를 빠뜨리면 그곳만 다르게 판정한다. 분류가 enum 의 필수 값이라 새 값을 더하면 분류를 정해야 컴파일된다. 쿼리 문자열은 enum 의 분류를 읽을 수 없고, 상태는 부분 인덱스 조건과 글자가 맞아야 인덱스를 타므로 직접 적는다 |
| 지금 대화의 메시지 찾기(읽기 전에 멈춘 답변을 끝냄)와 하루 질문 한도 계산은 `core/chat`의 한 파일(`ChatMessageLookup.kt`)에 두고 `ChatService`와 `ChatWriteService`가 함께 씀 | 두 서비스에 따로 두면 대화 소유 · 멈춘 답변 · 한도 기준을 바꿀 때 하나만 고칠 수 있다. 서비스가 아니라 저장소의 내부 함수로 둔 것은 내 저장물 찾기(`FindMine.kt`)와 같은 방식이고, 함께 쓰는 의존이 저장소와 같은 계정 찾기뿐이기 때문이다. 대화를 잠글지(`lockActive`)는 트랜잭션을 가진 쪽이 정해야 해서 함수가 읽지 않고 읽은 대화를 받는다 |
| 한국 시간 하루의 경계(하루 한도를 세기 시작하는 시각, 다시 채워지는 시각, 날짜)는 `core/common`의 `KoreanDay`로, 일주일의 경계(월요일 00:00)는 `KoreanWeek`로 계산함 | 다시 정리 · 재분류 · 질문 · LLM 사용량 한도는 모두 한국 시간 자정에, 링크 · 이미지 저장 한도는 월요일 00:00에 새로 센다. 기능마다 시간대를 따로 적으면 하나만 다른 시각에 풀릴 수 있다. 답변 프롬프트에 넣는 저장일(`LlmChatAnswerer`)은 한도가 아니라 보여 주는 날짜라 대상이 아니다 |
| 저장물이 정하는 처리 작업 실패 코드는 `core/item`의 한 파일(`ItemJobFailures.kt`)에 두고, 에러 코드 enum 이름을 쓰는 코드는 enum을 원본으로 둠. 외부 오류(LLM · 링크 수집)를 작업 실패로 바꾸는 것도 종류마다 한 번 둠 | 서비스와 화면 상태 계산이 작업 수행 클래스의 상수를 참조하면 작업 수행 클래스를 고칠 때 화면 쪽이 함께 흔들리고, 같은 값을 두 작업 수행 클래스가 따로 두면 하나만 바뀔 수 있다. 실패 코드는 `core/job`이 아니라 기능이 정하므로 기능 패키지에 둔다. 값은 운영 경보가 문자열로 조회하므로 위치만 정하고 값은 정하지 않는다 |
| 처리 작업의 재시도 여부는 실패 코드(`JobErrorCode`)에 붙이고 `JobFailure`는 따로 받지 않음. 외부 오류의 재시도 여부는 `LlmError` · `LinkError`가 아니라 작업을 쓰는 기능(`core/item`의 `asJobError`)이 정함 | 같은 코드의 재시도 여부는 늘 같은데 던지는 곳마다 적으면, 하나만 잘못 적어도 컴파일러가 잡지 못한다. `LlmError`는 채팅 답변도 쓰고, `link` · `llm`은 `job`을 참조하지 않으므로 오류 enum 에 붙이지 않는다 |
| 컬렉션에 남긴 다시 정리의 동의 확인(요청한 뒤 철회했으면 결과 없이 끝냄, `checkRetryConsent`)은 실패 코드와 같은 파일(`ItemJobFailures.kt`)에 한 번 둠 | 정리 작업과 벡터 작업이 같은 기준으로 끝나야 한다. 동의 이력 판정은 `MemberConsentService.keptAiTransferConsent`가 하고, 여기서는 그 결과를 작업 실패 코드로 바꾸기만 한다. 요청을 403 으로 거절하는 확인이 아니라서 `MemberConsentService`에 두지 않는다 |
| 외부 연동 오류 변환의 공통 매핑(429 → `*_RATE_LIMITED`, 그 밖의 응답 오류 · 응답 시간 초과 · 연결 실패 → `*_UNAVAILABLE`. 로그 수준과 남길 키는 `.claude/rules/logging.md`)은 `infra/external`의 공통 도구 하나(`ExternalErrors`)에 두고, 클라이언트별 규칙(Claude 크레딧 소진, 링크 수집의 404 · 410 · 그 밖의 4xx · 노션 404 · 인스타그램 게시물의 4xx(429 포함) · robots.txt 4xx · 호스트마다 다른 DNS 실패, 카카오 토큰 발급 4xx · 연결 끊기 -101, 애플 토큰 발급 `invalid_grant`)은 각 클라이언트가 공통 매핑보다 먼저 가름. Claude · Gemini 의 실패 로그는 경보 · 대시보드가 찾는 문구라 각 클라이언트가 남김 | 카카오 · 애플 · Claude · Gemini 두 종류 · 링크 수집기가 같은 모양의 변환을 따로 가지면 한 곳을 고치면 다른 곳과 어긋날 수 있다. 공통 매핑만 모으고, 벤더마다 뜻이 다른 응답(다시 해도 소용없는 거절, 인가 코드 오류 등)은 각 클라이언트가 먼저 가른다 |
| 잠그지 않는 조회 여러 번으로 만드는 판정은 한 방향으로 넘어가는 단계의 앞 단계부터 읽음. 읽는 순서는 KDoc 에 이유와 함께 적고 리팩터링에서 바꾸지 않음 | 다시 정리 중 판정(`RetryProgress`)은 진행 중인 다시 정리 작업, 최신 ANALYZE(DONE 여부), 진행 중인 벡터 작업을 따로 읽는다. 최신 ANALYZE 를 먼저 읽으면, 두 조회 사이에 다시 정리 작업이 끝나 벡터 작업이 이어받을 때 첫 조회는 끝나기 전 ANALYZE 를, 두 번째 조회는 진행 중 작업 없음을 보아 다시 정리 중인데도 아니라고 판정한다. 앞 단계부터 읽으면 사이에 넘어가도 둘 중 하나는 보인다. 순서는 코드 모양만으로 드러나지 않는다. 조회를 기본값 인자로 옮기면 Kotlin 이 호출하는 쪽 인자를 먼저 평가해 순서가 바뀐다 |
| 서비스 인터페이스를 두지 않음 | 구현이 하나뿐인 인터페이스는 코드만 늘린다. 바깥 기술과 닿는 경계에만 인터페이스를 둔다. 기능 사이 참조가 서로 돌지 않게 두는 인터페이스(`AiTransferConsentListener`)는 예외다 |
| 도메인 모델과 JPA 엔티티 분리 | `core`가 DB 기술을 모르게 하려면 필요하다. 비용은 변환 코드 |
| 스케줄러는 `worker`의 진입점, 배치 프레임워크 미사용 | 예약 작업은 필요하지만 규모상 `@Scheduled`와 쿼리로 충분하다 |
| JDK 25 + Spring Boot 4.1 + Kotlin 2.3 + Gradle 9 | 시작 시점의 최신 LTS JDK와 최신 안정 버전이다. Kotlin은 2.3부터 JDK 25를 지원한다. 서버는 컨테이너로 실행하므로 JDK 버전이 클라우드 선택에 영향을 주지 않는다 |
| 기본 패키지는 `com.depromeet.checkout` | 서비스명(CheckOut)과 레포 이름(checkout-server)에 맞춘다. 서비스명이 바뀌어도 패키지명은 바꾸지 않는다 |
| 실행 모듈 이름은 `api` | 배포 단위는 주된 역할로 이름 짓는다 |
| 로컬 DB는 Docker Compose, 테스트 DB는 Testcontainers | 로컬과 테스트 모두 운영과 같은 PostgreSQL로 돌려, H2 같은 대체 DB와의 문법 차이를 없앤다 |
| 작업 큐는 SQS | 지금 규모에는 DB 작업 테이블로도 충분하지만, 이미지 입력을 미리 고려했다. 이미지를 받으면 썸네일을 만드는 Lambda가 워커에 결과를 알릴 통로가 필요한데, Lambda가 서버의 PostgreSQL에 직접 쓰려면 DB 포트를 밖에 열어야 한다. 우리 규모의 요청 수는 SQS 무료 범위 안이다 |
| 이미지 파일은 S3 비공개 버킷에 두고 1~2시간 열리는 서명 주소로 보여 줌 | 사용자 기기에만 두면 다른 기기 · 웹에서 보이지 않고 앱을 지우면 사라진다. 서버 디스크 · DB는 DB · 로그와 용량을 나눠 써 이미지가 쌓이면 서비스가 멈출 수 있다. Cloudflare R2는 전송 요금이 없지만 관리할 업체가 는다. 스크린샷에는 대화 · 예약 · 바코드가 있을 수 있어 공개 주소를 쓰지 않고, 서버가 이미지를 직접 전달하면 서버 한 대에 부담이 몰린다. 주소를 부를 때마다 새로 만들면 브라우저가 같은 이미지를 다시 받으므로 한 시간 단위로 같은 주소를 준다 |
| 이미지는 화면이 S3로 바로 올리지 않고 서버가 받아서 올림 | 형식 · 크기 · 이미 담은 이미지인지를 S3에 넣기 전에 확인해, 받을 수 없는 파일과 이미 담은 이미지는 올리지 않는다. 바로 올리면 올린 뒤에 확인하고, 통과한 것만 옮기거나 나머지를 지우는 단계가 따로 필요하다. 대신 사진이 서버를 지나가므로 동시에 올리는 양을 제한한다(7장 "이미지 저장물") |
| SQS는 작업을 가져오는 방법만, 상태·시도 횟수·실패 기록은 DB의 처리 작업에 | 재발행, 화면의 처리 상태, 재분석 실패 처리를 한 곳에서 푼다. 진행 상태와 시도 횟수는 큐에서 조회할 수 없다 |
| 재시도는 SQS 재전송, 실패 판정은 DB의 시도 횟수 | 재시도 대기를 DB에 따로 두지 않고 메시지의 가시성 제한 시간을 줄여 정한다. SQS 수신 횟수는 재발행 때 0으로 돌아가 판정 기준이 될 수 없다 |
| 모든 상태 전이에 현재 상태 조건, 실행 이후 전이는 차례 번호 조건 | 늦게 끝난 갱신이나 중복 메시지가 상태를 덮지 않게 한다 |
| SQS 수신은 `worker`의 루프가 `JobQueue`로, 리스너 어노테이션(`@SqsListener`) 미사용 | 리스너를 쓰면 진입점이 `infra`에 생기거나 `worker`가 AWS 라이브러리를 알아야 해서 모듈 규칙과 어긋난다 |
| 처리 결과는 작업 시작 때 읽은 저장물 버전으로 조건부 저장, 어긋나면 다시 읽어 다시 분석하고(재분류는 대상이 아니면 끝냄), 사용자 값은 덮지 않음 | 사용자가 정한 카테고리와 메모가 분석 결과에 덮이지 않게 한다. 저장할 때 새로 읽어 복사하면 잠금이 무력해진다 |
| 카테고리 직접 고르기는 정리 완료 · 실패에서만 받고 다시 분석하지 않음. 정리 실패가 아닌 저장물의 다시 정리는 409 | 고르기는 사용자 값만 바꾸면 되고, 재분류 중에 고른 값은 `version` 규칙으로 살아남는다. 다시 정리는 처리 중 상태에 갇히는 경로를 막는다 |
| 처리 상태는 웹이 폴링 | 화면이 열려 있을 때만 필요한 갱신이다. SSE는 서버가 여러 대가 되면 이벤트를 모든 서버에 퍼뜨릴 장치가 따로 필요하다 |
| 입력은 링크와 이미지. 이미지는 저장만 하고 설정으로 꺼 둔다 | 담은 이미지는 외부 AI로 보낼 것이라, 그 내용이 담긴 새 동의 전문을 본 회원에게만 열어야 한다. 켜기 전에 할 일은 deployment.md에 있다. AI 정리와 동영상 파일은 넣지 않았다 |
| 링크 본문은 저장하지 않고 분석에만 쓴다 | 서비스에 필요한 건 본문에서 뽑은 제목·요약·주제어·카테고리별 정보·임베딩이고, 본문 원문은 분석이 끝나면 쓸 곳이 없다. 남의 글 원문을 서버에 쌓으면 저작권·약관 위험이 커지고, 개인정보 최소 수집 원칙(2장)과도 어긋난다. 재분석이 필요하면 링크를 다시 수집한다 |
| 링크 수집기는 카테고리를 정하지 않음 | 수집기는 받은 값만 돌려주고, 주소로 정하는 카테고리는 분석(E4-6)이 정한다. 수집과 분류 규칙이 섞이지 않는다 |
| 유튜브는 oEmbed만 쓰고 Data API는 쓰지 않음 | Data API 정책의 파생 데이터 조항(III.E.4.h)과 부딪힌다. oEmbed로 제목·채널·썸네일을 받는다 |
| 링크 수집은 robots.txt를 지키고, 약관이나 봇 차단으로 막는 곳은 요청하지 않음 | 사용자가 저장한 링크를 한 번 받는 봇이어도 사이트가 정한 규칙을 따른다. 요청하지 않는 곳(SNS, 지도, 쇼핑·선물, 네이버 뉴스)은 도메인 단위로 막는다 |
| 인스타그램 게시물 · 릴스와 그 대표 이미지만 robots.txt를 확인하지 않음 | 인스타그램과 그 이미지 서버의 robots.txt는 모든 봇을 막아, 지키면 게시물을 정리할 수 없다. 사용자가 저장한 공개 게시물만 읽고, 우리 봇 이름을 밝히고, 로그인하지 않고, 정리할 때만 읽는다(보통 한 번. 정리를 다시 시도하거나 다시 정리 · 재분류하면 다시 읽는다). 막히면 우회하지 않고 링크만 남긴다. 글 원문은 저장하지 않는다. 프로필 · 스토리 등 다른 인스타그램 주소는 요청하지 않는다 |
| 저장물 삭제는 소프트 딜리트. 이미지 파일은 바로 지움 | 사용자에게서는 사라지고, 데이터는 남겨 분석에 쓴다. 이미지 파일은 개인 사진이라, 복사한 썸네일은 남의 게시물이라 남기지 않는다. 회원이 탈퇴하면 30일 뒤 함께 지운다 |
| 탈퇴는 카카오 · 애플 연결을 끊고 로그인 수단 · 리프레시 토큰을 정리하며, 회원 데이터는 30일 보관한 뒤 예약 작업이 지움 | PRD COMMON-04를 따른다. 보관 목적은 문의 · 분쟁 대응과 서비스 개선 분석이다. LLM 사용량(`llm_usage`)은 통계로 쓰려고 남긴다. 질문 · 저장물 내용은 없지만 회원 번호와 작업 · 답변 번호는 남는다 |
| 애플 리프레시 토큰은 AES-256-GCM으로 암호화해 `member_credential`에 두고, 탈퇴하면 비움. `core`는 암호화한 값만 다룸 | 애플은 탈퇴할 때 토큰으로 연결을 끊어야 해 원문을 되살릴 수 있게 저장해야 한다(우리 리프레시 토큰처럼 해시로 둘 수 없다). DB만 유출되면 쓸 수 없게 키는 환경변수(`CREDENTIAL_ENCRYPTION_KEY`)에 둔다. 연결을 끊은 뒤에는 쓸 데가 없어 비운다. 끊지 못했으면 나중에 끊을 수 있게 남기고, 탈퇴 30일 뒤 로그인 수단과 함께 지운다 |
| 애플 값이 비어 있거나 읽을 수 없으면 카카오처럼 `dev` · `prod`가 뜨지 않음 | 설정이 빠진 채 배포돼 애플 로그인만 계속 실패하는 일을 막는다. 값이 하나라도 없으면 카카오 로그인까지 멈추므로 배포하기 전에 값을 먼저 넣는다 |
| 푸시는 만들지 않음 | PRD 5절 범위 밖(관심사 분석 · 정기 푸시). 웹팀은 웹 푸시를 구현하지 않고, 앱 푸시는 앱에서 다룬다 |
| 인증은 JWT(Spring Security OAuth2 Resource Server). 토큰은 응답 본문으로 주고 리프레시는 해시로 저장해 로테이션 | 앱이 붙어도 웹과 같은 API를 쓴다(공유 시트 세션 발급만 앱 전용). 서명·검증은 Spring Security가 하고 라이브러리 버전은 BOM이 관리한다. 리프레시 원문을 저장하지 않아 DB가 유출돼도 토큰을 쓸 수 없고, 로테이션으로 탈취된 토큰의 재사용을 막는다. 토큰 세부(만료 시간, 전달 방식)는 관례대로 두고 웹 요청이 오면 바꾼다 |
| 웹과 API는 같은 도메인 아래(루트 도메인 또는 서브도메인) | 같은 사이트로 취급돼 인증 쿠키가 서드파티 쿠키 차단(Safari 등)에 걸리지 않는다. 웹팀이 리프레시 토큰을 httpOnly 쿠키로 받기를 원할 때도 막히지 않는다. 도메인은 하나만 사면 되고, 인증서도 같은 도메인 아래에서 관리한다 |
| 임베딩은 PostgreSQL `bytea`에 저장하고 유사도는 앱에서 계산 | 설계 기준 규모(회원 100명, 회원당 저장물 수백 건)면 앱 계산으로 충분하고, DB나 확장을 더하지 않아도 된다. 한계가 오면 pgvector를 붙인다 |
| 개발 서버는 AWS Lightsail 한 대에 앱·PostgreSQL·Caddy를 Docker Compose로 | 요금이 고정이고 숨은 항목이 없다. 작업 큐가 SQS라 AWS 계정은 어차피 필요하다. EC2(서버·디스크·IP 따로 과금), NCP(2GB 상품 없음), Oracle 무료 서버(ARM, 재고 부족, 무료 한도 변동)를 검토했다. ECS·Kubernetes 대신 Compose를 쓰는 이유는 서버 2명이 관리할 것이 가장 적어서다 |
| 개발 서버의 DB는 앱과 같은 서버의 컨테이너 | 관리형 DB는 서버 한 대 분의 비용이 더 든다 |
| 운영 서버는 별도 AWS 계정의 Lightsail 한 대(4GB)에 개발 서버와 같은 Compose 구성, 관측 스택도 서버 안에 | 개발 서버에서 확인한 구성을 그대로 옮긴다. 외부 관측 서비스 비용이 들지 않는다. 자원은 Terraform으로 관리한다([deployment.md](deployment.md) 7절) |

## 11. 지금 넣지 않는 것

| 항목 | 넣지 않는 이유 | 도입 시점·확장 지점 |
| --- | --- | --- |
| 추가 DB (캐시, 검색, 벡터) | 하나 늘 때마다 서버 메모리가 는다. 임베딩 검색은 PostgreSQL과 앱 계산으로 한다 | 검색이 느려지면 pgvector부터. 다른 DB는 `infra`의 `storage`에 패키지 추가 |
| 이미지 AI 정리 | 지금은 저장하고 메모로만 찾는다(7장 "이미지 저장물"). 내용을 읽지 못한 이미지인지 알 수 없어 확인이 필요한 정보(S-13)에도 넣지 않는다 | 처리 작업(`ProcessingJob`)에 이미지 정리를 더한다. 한 번에 담은 이미지도 정리 작업을 만들게 한다 |
| 푸시 (웹·앱) | PRD 5절 범위 밖. 웹팀은 웹 푸시를 구현하지 않는다 | 앱 출시 후. 그때 알림 발송 경계 인터페이스를 설계한다 |
| SSE·WebSocket | 처리 상태는 웹이 폴링한다 | 화면 실시간 갱신이 필요해질 때 |
| 스케줄 중복 실행 잠금 | 환경마다 서버가 1대 | 서버를 2대 이상으로 늘릴 때 |
| 정적 분석 (detekt) | 안정 버전(1.x)이 JDK 25에서 실행되지 않는다. 포맷 검사는 ktlint로 한다 | detekt 2.0 정식 출시 후 |
| 커버리지 수치 기준 | 수치를 채우려는 테스트만 늘어난다 | 도입하지 않는다. 테스트 규칙은 [testing.md](testing.md) |
| 무중단 배포, 외부 APM 서비스 | 최소 구성 원칙. 트레이스 · 앱 지표는 서버 안 Tempo · Prometheus로 본다(4장) | 여유가 생기면 |

## 12. 인프라 전제

개발·운영 서버는 AWS Lightsail에 올렸다(4장). 애플리케이션은 아래만 전제하므로 다른 곳으로 옮겨도 코드는 바뀌지 않는다.

- 산출물은 컨테이너 이미지 1개
- 설정은 전부 환경변수 주입
- 외부 의존은 PostgreSQL 1대와 SQS(작업 큐, DLQ). SQS는 AWS 계정이 필요하다
- 서버 한 대에 앱 컨테이너 둘(app · worker)과 PostgreSQL 컨테이너를 함께 올릴 수 있는 메모리. 개발 서버는 2GB, 관측 스택까지 올리는 운영 서버는 4GB다

빌드 명령, 서버 구성, 배포 절차는 [deployment.md](deployment.md)에 있다.

## 13. 기능 하나를 만드는 순서

안쪽(`core`)에서 바깥쪽으로 작업한다. 파일 이름은 저장물(Item)을 예로 든 것이다.

| 순서 | 모듈 | 만드는 것 | 위치 |
| --- | --- | --- | --- |
| 1 | `core` | 도메인 모델. 프레임워크 어노테이션 없이 규칙과 상태 변경을 담는다 | `core/item/SavedItem.kt` |
| 2 | `core` | 경계 인터페이스, 서비스, 에러 코드 | `core/item/SavedItemRepository.kt`, `ItemService.kt`, `ItemError.kt` |
| 3 | `core` | 가짜 구현과 서비스 테스트. Spring 없이 서비스를 조립한다 | `core/src/testFixtures`, `core/src/test` |
| 4 | `infra` | JPA 엔티티, 인터페이스 구현, 변환 함수, Flyway 스크립트 | `infra/storage/postgresql/item/`, `resources/db/migration/` |
| 5 | `infra` | 저장소 테스트. 실제 PostgreSQL에서 쿼리를 실행한다 | `infra/src/test` |
| 6 | `api` | 컨트롤러, 요청·응답 DTO, 컨트롤러 테스트 | `api/web/item/` |
| 7 | `worker` | 비동기 작업이 있을 때만. 작업을 가져와 서비스를 호출한다 | `worker/job/` |

- 1~3이 끝나면 DB 없이도 업무 로직이 검증된 상태다. 테이블 설계는 4에서 사람의 확인을 받고 진행한다.
- 단계마다 따르는 규칙은 `.claude/rules/`의 해당 파일에 있다.

실제 예시는 저장물 구현이다: `core/item/SavedItem.kt` · `SavedItemRepository.kt` · `ItemService.kt` · `ItemError.kt`, `infra/storage/postgresql/item/`의 `SavedItemJpaEntity` · `JpaSavedItemRepository` · `SavedItemMapping`, `api/web/item/ItemController.kt`.
