---
paths:
  - "core/src/main/**"
  - "infra/src/main/**"
  - "api/src/main/**"
  - "worker/src/main/**"
  - "deploy/prod/observability/**"
  - "deploy/observability/**"
---

# 로그 규칙

`core` · `infra` · `api` · `worker`의 main 코드에서 로그를 남기거나 고칠 때, 그리고 로그를 조회하는 경보 · 대시보드를 고칠 때 적용한다. 운영 · 개발 앱 로그는 ECS JSON 한 줄로 나가고(`application-prod.yml`, `application-dev.yml`), 수준 · 로거 · 예외는 JSON 필드, 문구는 `message` 필드가 된다. 관측 구성은 `docs/deployment.md`의 "운영 서버 관측"에 있다.

## 원칙

불필요한 경보는 만들지 않는다. 경보가 잦으면 받는 사람이 무뎌져 모니터링이 의미를 잃는다.

- 수준은 사람이 할 일로 나눈다. ERROR 는 우리 코드의 결함이라 사람이 고쳐야 하는 것, WARN 은 외부 · 일시적 실패라 재시도로 회복되는 것(우리 설정 오류가 섞일 수 있는 외부 실패는 아래 수준 표대로 ERROR), INFO 는 정상 흐름에서 남길 사건이다. DEBUG 는 운영에서 끈다.
- 경보는 "지금 사람이 조치해야 하는 것"에만 둔다. 새 경보를 만들 때 받으면 할 일을 `docs/deployment.md`의 경보별 대응 표에 한 줄로 적는다. 적을 일이 없으면 경보 대신 Grafana 대시보드 패널로 둔다.
- 경보는 한 건마다 울리지 않고 시간 창 안의 건수로 판단한다. 지금은 `app-error-spike`가 5분 동안 ERROR 10건을 넘을 때, 문구 경보가 5분 안에 1건 이상일 때 울린다. 디스코드로 보내는 규칙(`contact-points.yaml`)은 처음 울린 뒤 30초(`group_wait`) 모아 보내고, 계속 울리면 4시간(`repeat_interval`)마다 다시 보낸다. 그래서 같은 원인의 로그가 쏟아져도 메시지는 몇 건으로 묶인다.
- Loki 라벨은 값 종류가 적은 것만 쓴다(Alloy 가 붙이는 라벨은 운영 `job`, `container`, `unit`, `level`, 개발 `job`, `container`, `level`, `env`). `jobId` · `memberId` 같은 번호는 라벨로 만들지 않고, 조회할 때 문구에서 뽑는다. 라벨 값마다 스트림이 생겨 서버 메모리를 쓰기 때문이다.

## 로거

- `private val log = LoggerFactory.getLogger(<클래스>::class.java)`(SLF4J)만 쓴다. `println`, `printStackTrace`, 다른 로깅 라이브러리를 쓰지 않는다.
- 값은 `{}` 자리표시자로 넘긴다. 문구에 문자열 템플릿(`$`)을 쓰지 않는다.
- 외부 라이브러리가 사용자 데이터나 응답 원문을 로그에 남기면 `application.yml`의 `logging.level`에서 그 로거의 수준을 올려 막는다(예: `crawlercommons.robots.SimpleRobotRulesParser: ERROR`).

## 수준

| 수준 | 남기는 것 | 예외(스택) |
| --- | --- | --- |
| ERROR | 우리 코드의 결함이라 사람이 고쳐야 하는 실패. 5xx 응답(분류 `ErrorCategory.UPSTREAM_RATE_LIMITED` 제외. 분류 `SERVICE_UNAVAILABLE`은 외부 장애와 함께 우리 설정 오류(카카오 앱 키, 애플 키 등)도 담아 ERROR 로 둔다), 예외를 응답 · 실패 기록으로 바꾸는 곳(아래 "한 사건은 한 줄")이 잡은 예상하지 못한 예외(`JOB_UNEXPECTED_ERROR` 등) | 붙인다. 직접 만들지 않은 예외가 스택에 들어가면 경로(API · 처리 작업 · 채팅 답변)와 상관없이 아래 "남기면 안 되는 것"에 따라 메시지를 뺀 스택(예외 클래스와 프레임)만 남긴다 |
| WARN | 외부 · 일시적 실패라 재시도로 회복되는 것. 외부 호출 실패 · 호출 한도 초과, 외부 서비스의 호출 한도 초과(503, 분류 `ErrorCategory.UPSTREAM_RATE_LIMITED`), 재시도하거나 실패로 끝낸 작업 · 답변, 기동 때 설정 누락, 4xx 응답(`AUTH_TOKEN_EXPIRED`는 남기지 않는다) | 붙이지 않는다. 원인은 `cause=`에 종류만 |
| INFO | 정상 흐름에서 남길 사건. 결과를 버리거나 건너뛴 분기, 진입점이 아닌 곳에서 작업 · 답변을 끝낸 일, 예약 작업이 바꾼 건수 | 붙이지 않는다 |
| DEBUG | 요청 · 작업마다 찍히는 정상 경로(시작 · 완료). 필요할 때만 두고, 운영에서는 켜지 않는다 | 붙이지 않는다 |

- `앱 에러 로그 급증` 경보가 ERROR 건수를 센다. ERROR 로 올리거나 내리면 경보 건수가 바뀐다는 것을 PR 에 적는다.
- 4xx 는 외부 실패는 아니지만 요청 쪽 사정이라 우리가 고칠 결함이 아니어서 WARN 이다. 기동 때 설정 누락도 WARN 이다. 키가 없으면 꺼지는 선택 기능(Gemini 대체, 카카오 연결 끊기)은 일부러 비워 둘 수 있기 때문이다.
- 정상 흐름은 실패로 남기지 않는다. 만료된 액세스 토큰(`AUTH_TOKEN_EXPIRED`)은 웹이 재발급하는 정상 흐름이라 로그를 남기지 않는다. 그 밖의 인증 실패(`AUTH_UNAUTHORIZED`: 위조 · 형식 오류 · 토큰 없음 · 탈퇴했거나 없는 회원의 토큰)는 WARN 이다.
- 요청마다 반복될 수 있는 실패(행동 이벤트 기록 실패처럼 실패해도 요청이 성공하는 기록)는 WARN 에 스택을 붙이지 않는다.

## 한 사건은 한 줄

- 예외를 응답이나 실패 기록으로 바꾸는 곳이 로그를 남긴다: API 는 `GlobalExceptionHandler` · `AuthenticationErrorEntryPoint`, 처리 작업은 `ProcessingJobService`, 채팅 답변은 `ChatAnswerService`.
- 예외를 던지는 쪽은 사유를 `AppException.detail`에 담고, 같은 사유로 로그를 남기지 않는다. 처리 작업은 핸들러가 `AppException`을 `JobFailure`로 감싸므로, `JobFailure`를 만들 때 링크 수집 오류는 그 detail 을 넘긴다(`linkErrorAsJobFailure`). LLM 호출 실패는 클라이언트 줄에 사유가 있어 넘기지 않는다(`llmErrorAsJobFailure`, 아래 외부 호출 실패 줄 예외).
- 예외: 받는 쪽이 모르는 정보(외부 응답의 상태 · 오류 종류)를 detail 에 담지 못하거나, 경보 · 대시보드가 그 줄을 조회하면 던지는 쪽도 남긴다. 이때 두 줄이 같은 문구를 되풀이하지 않게 한다.
- 예외: 외부 호출 실패 줄(`Claude 호출 실패:` 등, 아래 "경보 · 대시보드가 읽는 로그")은 대시보드가 건수를 세므로 던지는 쪽(외부 클라이언트)이 남긴다. 받는 쪽 실패 줄(채팅 답변 실패)은 어느 답변의 실패인지(`chatMessageId`) 잇기 위해 같은 사유를 `detail=`로 다시 남긴다. 처리 작업은 LLM 상세를 `JobFailure`로 넘기지 않아 작업 실패 줄에는 이 사유가 없다. 두 줄의 사유가 같아도 되고, 문구는 서로 다르게 둔다(클라이언트 줄 `Claude 호출 실패: status=…`, 상세 `Claude 호출이 실패했다: status=…`).
- 받는 쪽 실패 로그는 detail 을 함께 남겨(`detail={}`) 한 줄로 원인을 알 수 있게 한다. 처리 작업은 `JobFailure`의 상세, 채팅 답변은 원인 `AppException`의 detail 이다.
- 예외: 예상하지 못한 예외(처리 작업의 `JOB_UNEXPECTED_ERROR`, 채팅 답변의 `AppException`이 아닌 예외)는 실패 WARN 줄(재시도 · 실패로 끝냄 · 답변 실패)에 더해 스택을 붙인 ERROR 한 줄을 남긴다. 경보 `job-failed`가 WARN 줄의 `작업 실패로 끝낸다`를 읽고, 대응 표(`docs/deployment.md`)가 같은 시각의 ERROR 줄에서 스택을 보게 하기 때문이다. 두 줄 모두 `jobId`(또는 `chatMessageId`)와 `attempt`를 남겨 서로 잇는다. 처리 작업은 그사이 다른 워커가 작업을 다시 잡았거나 API · 정리 5분 마감이 먼저 끝내 실패 기록이 0건이면, 실패 WARN 줄 대신 INFO 줄 `차례가 지난 실행이라 실패 기록을 버린다`가 같은 번호로 남는다. 같은 결함이 한꺼번에 터져 ERROR 가 쏟아져도 경보는 위 "원칙"의 건수 기준과 묶어 보내기로 몇 건만 온다.

## 문구 형식

```
<무슨 일이 일어났고 무엇을 하는지 한국어 문장>: key={}, key={}
```

이 형식을 고정하는 것은 Grafana 에서 정규식으로 키를 뽑아 쓰기 위해서다(예: `| regexp "jobId=(?P<jobId>\\d+)"`). 번호를 라벨로 만들지 않으므로(위 "원칙") 번호로 찾고 모으는 일은 이 형식에 기댄다.

- 문장은 한국어로 쓴다. 다만 검색에 쓰는 용어는 영어 그대로 둔다: 에러 코드, 키 이름, 클래스 · 라이브러리 이름(`Claude`, `SQS`), HTTP 용어(`timeout`, `429`).
- 문장은 "~했다", "~한다", "~건너뛴다"처럼 "~다"로 끝낸다. 명사형("읽음", "삭제")으로 끝내지 않는다.
- 경보가 조회하는 문구(아래 표)는 이 형식의 예외다. 문구를 고치지 않고 `: ` 뒤의 키만 이 형식에 맞춘다. 문구까지 바꿔야 하면 같은 PR 에서 경보를 고친다.
- 문장과 키 사이는 `: `(쌍점과 공백), 키끼리는 `, `(쉼표와 공백)로 나눈다. 괄호나 공백만으로 키를 잇지 않는다.
- 값마다 키를 붙인다. 키 없는 `{}`를 두지 않는다. 여러 값을 한 문자열로 묶어 한 자리에 넣지 않고(`summary`), 값마다 키로 나눈다(`status={}, vendorType={}, vendorCode={}`).
- 값이 없는 로그(기동 때 설정 누락)는 문장 끝 괄호에 환경변수 이름을 적는다: `JWT 서명 키가 비어 있다. …(JWT_SECRET)`.
- 외부 서비스 로그는 서비스 이름으로 시작한다(`Claude …`, `Gemini …`, `카카오 …`, `애플 …`).
- API 실패 로그는 `[<에러 코드>] ` 머리말로 시작한다. 로그 대시보드가 이 머리말의 앞 단어로 도메인을 가른다.
- `AppException.detail`도 같은 형식을 따른다: 사유가 있으면 한국어 문장, 값은 `key=value`를 `, `로 잇는다.

## 키

키는 lowerCamelCase 로 쓰고 도메인 필드 이름을 따른다. 같은 값은 레포 전체에서 한 이름만 쓰고, 한 이름은 한 값만 뜻한다. 표에 없는 키가 필요하면 표에 더하고 쓴다.

| 키 | 값 |
| --- | --- |
| `memberId` | 회원 번호 |
| `savedItemId` | 저장물 번호 |
| `imageId` | 올린 이미지 번호(`item_image`). 파일 이름과 여는 주소는 남기지 않는다 |
| `jobId`, `nextJobId` | 처리 작업 번호, 이어 발행한 작업 번호 |
| `jobIds` | 작업 번호 목록(최대 100개) |
| `jobType` | 처리 작업 종류(`JobType` 이름) |
| `chatId` | 대화 번호 |
| `chatMessageId` | 채팅 메시지(`chat_message`) 번호. `messageId=`로 쓰지 않는다 |
| `refreshTokenId` | 리프레시 토큰 행 번호. `id=`로 쓰지 않는다 |
| `sqsMessageId` | 작업 큐(SQS) 메시지 ID. 채팅 메시지 번호와 SQS 메시지 ID 가 둘 다 있는 줄은 둘 다 남긴다 |
| `attempt` | 작업 · 답변의 시도 번호 |
| `code` | 이 줄의 결과로 기록 · 응답하는 코드 이름. API 는 에러 코드, 처리 작업은 작업 실패 코드(`last_error_code`), 채팅 답변은 `ChatMessageFailCode`. `errorCode=`, `failCode=`로 쓰지 않는다. 원인의 에러 코드는 `cause`에 둔다 |
| `cause` | 원인 예외의 종류. `AppException`이면 에러 코드 이름, 아니면 예외 클래스의 `simpleName`. `core/common/error`의 `causeName`으로 만든다 |
| `detail` | `AppException.detail`. 링크 수집 누락 줄에서는 누락 사유의 상세(`FetchedLink.missDetail`)이고, 지금은 `POST_UNREADABLE`만 있다 |
| `miss` | 링크 수집 누락 사유(`FetchMiss` 이름) |
| `platform` | 저장물 플랫폼(`Platform` 이름) |
| `stage` | 정리 마감(시작하고 5분 · 요청하고 1시간 안에 시작) 때 정리가 머물던 단계(`ProcessingStage` 이름) |
| `event` | 행동 이벤트 이름(`BehaviorEventName.code`) |
| `count` | 바꾼 · 지운 건수 |
| `used`, `limit` | 사용량과 상한 |
| `bytes`, `width`, `height` | 올린 이미지의 파일 크기 · 가로 · 세로 |
| `entryPath` | 모르는 들어온 곳의 받은 값. 영문 대문자와 `_`로 된 30자 이하일 때만 적고, 아니면 null 이다(`EntryPath.loggable`) |
| `size`, `length` | 요청 값의 개수(한 번에 요청한 목록 개수 포함) · 길이 |
| `fields` | 요청 검증에서 틀린 필드 · 파라미터를 `이름:규칙`으로 적어 `,`로 이은 것(`title:NotBlank,items.url:Size`). 규칙은 어긴 검증 규칙의 이름이다: 검증 오류 코드, 빠진 파라미터는 `missing`, 형식이 틀린 파라미터는 `typeMismatch`, 본문을 읽지 못하면 Jackson 예외 이름에서 `Exception`을 뗀 것(`InvalidFormat`, 문자열에 NUL 문자가 있으면 `NulCharacter`). 규칙을 못 구하면 이름만 남긴다. 거절된 값과 메시지는 남기지 않는다 |
| `status` | 외부 HTTP 응답 상태 코드 |
| `answerStatus` | 채팅 답변의 상태(`ChatMessageStatus` 이름) |
| `vendorType`, `vendorCode` | 외부 서비스가 준 오류 종류 · 오류 코드(카카오 `error` · `error_code`, 애플 `error` · 알림 종류, Claude `type` · `error_code`, SQS 오류 코드는 `vendorCode`) |
| `claim` | 애플 토큰(신원 토큰 · 알림)에서 맞지 않은 칸 이름(`iss`, `aud`, `exp`, `sub`, `events`). 값은 남기지 않는다 |
| `callFailReason` | 외부 호출이 상태 코드 · 예외 없이 실패한 사유 이름(LLM 클라이언트의 `NO_API_KEY`, `EMPTY_BODY`, `NO_TEXT_OR_USAGE`, 임베딩의 `NO_VECTOR`, `DIMENSION_MISMATCH`) |
| `dimension` | 받은 임베딩 벡터의 차원(`DIMENSION_MISMATCH`일 때) |
| `step` | 외부 호출 단계(카카오 · 애플 `토큰 발급`, `사용자 조회`, `공개 키 조회`, `연결 끊기`, 작업 큐 `발행`, `받기`, `삭제`, `재시도 예약`) |
| `method`, `path` | HTTP 메서드, 쿼리 문자열을 뺀 요청 경로(`requestURI`) |
| `retryAfterSeconds` | 다시 시도하기까지 기다리는 초 |
| `processStatus`, `category` | 저장물의 정리 상태 · 카테고리(enum 이름) |
| `memoWrittenAt`, `lastClassifiedAt` | 메모를 고친 시각, 마지막 분류 시각(재분류 거절) |
| `state`, `failReason` | 다시 정리할 수 있는지의 상태(`ItemRetryState` 이름), 정리 실패 사유(`ItemFailReason` 이름, 정리 실패가 아니면 null). 다시 정리 거절에 쓴다 |
| `reason`, `missing` | 외부 AI 로 보낼 수 없는 이유(enum 이름), 동의가 남은 필수 약관을 `,`로 이은 것(`SERVICE,PRIVACY`). 없으면 비운다 |
| `type` | 약관 종류(enum 이름) |
| `shownVersion` | 동의할 때 화면이 보여 준 약관 버전. 보내지 않았으면 1 |
| `model` | LLM 모델 이름 |
| `scope` | 걸린 LLM 사용량 상한이 회원별(`MEMBER`)인지 전체(`GLOBAL`)인지 |
| `kind` | 걸린 LLM 사용량 상한이 저장물(`ITEM`)인지 채팅(`CHAT`)인지 |
| `sinceRevokedSeconds`, `graceSeconds` | 폐기된 리프레시 토큰이 폐기 뒤 몇 초 지나 다시 왔는지, 재사용 유예 초 |
| `withdrawnDays` | 보관 기간이 지났는데 지우지 못한 회원이 탈퇴한 뒤 지난 날 수 |

필수 키:

| 로그 | 반드시 남기는 키 |
| --- | --- |
| 처리 작업 한 건에 대한 로그(작업 핸들러, `ProcessingJobService`) | `jobId`, `savedItemId`. 작업 행을 읽기 전인 워커 `job/`은 `jobId`만 |
| 처리 작업 · 채팅 답변 실패 | 위 번호와 `attempt`, `code`, `cause`. 상세가 있으면 `detail`. 실패 WARN 에 더해 남기는 ERROR 줄은 스택이 원인을 대신하므로 번호와 `attempt`(정해졌으면 `code`)만 |
| 채팅 답변 경로 | `chatMessageId`. 대화 단위 처리면 `chatId` |
| API 실패(`[코드]` 머리말, `GlobalExceptionHandler` · `AuthenticationErrorEntryPoint`) | `method`, `path`. 회원을 알면 `memberId`, 상세가 있으면 `detail`(탈취 감지의 `refreshTokenId` 등은 detail 에 담긴다), `AppException`이 아니면 `cause`, 요청 검증 실패면 `fields` |
| 외부 호출 실패 | `status`, `cause`, `callFailReason` 중 하나. 단계가 여럿이면 `step` |
| 여러 건을 한 번에 바꾼 요약 로그(예약 작업 등) | `count`. 번호 목록은 아래 흐름 표가 정한 곳만(`jobIds`) |

## 요청 · 작업을 잇는 번호

- 번호는 문구의 키로 직접 남긴다. 코드에서 MDC(요청 ID)에 값을 넣지 않는다.
- 운영은 트레이싱이 켜져 있어 Spring 이 로그 줄에 `traceId` · `spanId`를 자동으로 붙인다. 이것은 Grafana 에서 로그와 트레이스를 오가는 데만 쓴다(docs/deployment.md 7절 "트레이스"). 로그끼리는 아래 번호로 잇는다. 개발 서버 · 로컬은 트레이싱이 꺼져 있어 붙지 않는다.
- 처리 작업은 `jobId`, 채팅 답변은 `chatMessageId`, API 요청은 `method` · `path`(+ `memberId`)로 잇는다. 그래서 API 실패 로그는 위 필수 키대로 메서드 · 경로 · 회원 번호를 남긴다. 저장물 하나의 흐름은 `savedItemId`로 모은다.
- 외부 클라이언트(LLM · 링크 수집 · 카카오 · 애플)는 어느 작업 · 메시지의 호출인지 모른다. 그래서 외부 실패 사유는 `AppException.detail`에 담고, 받는 쪽이 번호와 함께 `detail=`로 남긴다. 처리 작업의 LLM 호출 실패는 예외로, 사유는 클라이언트 줄에만 있다.

## 흐름별 반드시 남길 지점

실패하지 않은 요청 · 작업은 INFO 이상으로 남기지 않는다(성공은 DB 기록과 Caddy 접속 로그로 본다). 아래는 결과가 바뀌거나 버려지는데 DB 만으로는 이유를 알 수 없는 지점이다.

| 흐름 | 지점 | 수준 | 키 |
| --- | --- | --- | --- |
| 저장 → 분석 → 임베딩 | 커밋 뒤 작업 발행 실패 | WARN | `jobId`, `savedItemId`, `cause` |
| | 작업 큐(SQS)가 오류 코드로 답한 호출 실패(발행 · 받기 · 재발행 등 모두 `SqsJobQueue`가 남긴다. 부른 쪽 WARN 은 따로 남는다. 삭제 실패는 예외가 `JobReceiver`까지 올라가 오류 코드와 상관없이 ERROR 로도 남는다) | 권한 · 인증 · 설정 오류(`MISCONFIGURED_CODES`)는 ERROR(스택 없음), 그 밖(5xx · 호출 한도)은 WARN. SQS 권한 오류면 앱 SQS 키 · IP 조건 확인 | `step`, `status`, `vendorCode` |
| | 작업 큐(SQS)의 응답을 받지 못한 호출 실패. 앱이 멈추면서 끊은 호출은 남기지 않는다 | 네트워크 실패는 WARN, 자격 증명이 없으면 ERROR(스택 없음) | `step`, `cause` |
| | API 가 진행 중인 작업을 끝냄(`failUnfinished`가 1건 이상) | INFO | `jobId`, `savedItemId`, `code` |
| | 작업을 건너뛰거나 결과를 버림(동의 철회 · 대상 아님 · 요약이 바뀌어 저장 안 함 · 다시 넣음 · 정리 전으로 되돌림). 메모를 써서 시작한 분류(`MEMO_WRITTEN`)가 대상이 아니게 된 것은 실패로 끝내므로 `작업 실패로 끝낸다`(WARN, `MEMO_CLASSIFY_NO_RESULT`)로 남는다 | INFO | `jobId`, `savedItemId` |
| | 링크 수집 누락(본문 없이 진행) | INFO | `jobId`, `savedItemId`, `miss`, `detail` |
| | 수집기가 오류로 알린 접근할 수 없는 링크(없는 페이지 · 접근 거절. 링크만 저장) | INFO | `jobId`, `savedItemId`, `cause`, `detail` |
| | 상태 갱신이 0건(차례가 지난 실행) | INFO | `jobId`, `savedItemId`, `attempt` |
| | 재시도 · 실패로 끝냄 | WARN | `jobId`, `savedItemId`, `attempt`, `code`, `cause`, `detail` |
| | 예상하지 못한 예외(`JOB_UNEXPECTED_ERROR`) | ERROR + 메시지를 뺀 스택 | `jobId`, `savedItemId`, `attempt`, `code` |
| | 멈춘 작업 재발행 | INFO | `count`, `jobIds` |
| | 정리 5분 마감 · 1시간 안에 시작하지 못함으로 정리를 끝냄(예약 작업, 저장물마다. 자동으로 한 번 더 정리하게 된 것도 남긴다) | WARN | `savedItemId`, `platform`, `stage` |
| | 차례가 된 작업을 발행하지 못함. 그 주기는 멈추고 다음 주기에 다시 한다 | WARN | `jobId`, `savedItemId`, `cause` |
| | 자동으로 한 번 더 정리하는 작업을 만들지 못함. 정리 실패로 끝난다 | WARN | `jobId`, `savedItemId`, `cause` |
| | 실패 기록까지 실패해 실행기(`JobReceiver`)로 올라온 예외. 메시지를 지우지 않아 다시 오고, 5번 넘으면 DLQ 경보가 울린다 | ERROR + 메시지를 뺀 스택 | `jobId` |
| | 인스타그램 썸네일을 복사하지 못해 썸네일 없이(보이던 썸네일이 있으면 그대로 두고) 정리함. 복사하다 만 파일을 지우지 못한 것도 같다 | WARN. 예상하지 못한 예외면 ERROR + 메시지를 뺀 스택 | `jobId`, `savedItemId`, `cause`, `detail` |
| 이미지 | 저장물을 지울 때 파일을 지우지 못함. 예약 작업이 다시 지운다 | WARN | `imageId`(썸네일이면 `savedItemId`), `cause`, `detail` |
| | 저장물을 지울 때 예상하지 못한 예외(`AppException`이 아닌 것). 삭제가 성공이라 API 실패 로그가 없다 | ERROR + 메시지를 뺀 스택 | `imageId`(썸네일이면 `savedItemId`) |
| | 예약 작업도 파일을 지우지 못함. 개인 사진이 남아 사람이 봐야 한다. 한 번 돌 때 한 줄 | ERROR + 메시지를 뺀 스택 | 실패한 `count`, `cause`, `detail` |
| 채팅 답변 | 답변 실패 | WARN | `chatMessageId`, `attempt`, `code`, `cause`, `detail` |
| | 결과를 버림(차례가 지난 답변) | INFO | `chatMessageId`, `attempt` |
| | 30초 실패 처리(예약 작업 · 대화 단위 모두, 1건 이상일 때). 쓰기 트랜잭션 안에서는 커밋 전에 남겨, 롤백되면 다음 판정이 한 줄 더 남긴다 | INFO | `count`, 대화 단위면 `chatId` |
| | `ChatAnswerService`가 잡은 예상하지 못한 예외(`AppException`이 아닌 것) | 답변 실패 WARN 에 더해 ERROR + 메시지를 뺀 스택 | `chatMessageId`, `attempt`, `code` |
| | 종료 중 실행 칸을 기다리다 실패로 끝낸 답변(`ChatAnswerService.abandon`) | 답변 실패 WARN | `chatMessageId`, `attempt`, `code`, `cause` |
| | 실패 기록까지 실패해 실행기로 올라온 예외(완료 저장 예외는 `ChatAnswerService`가 실패로 기록한다) | ERROR + 메시지를 뺀 스택 | `chatMessageId`, `attempt` |
| 로그인 · 인증 · 탈퇴 | 실패 | API 실패 한 줄 | `[코드]`, `method`, `path` |
| | 외부(카카오 · 애플) 실패의 벤더 사유 | detail 에 담음 | `step`, `status`, `vendorType`, `vendorCode`(카카오만) |
| | 애플 연결 끊기가 실패했지만 탈퇴는 계속함. 탈퇴가 성공이라 API 실패 로그가 없고, 사람이 다시 끊어야 해 호출 한도 초과도 ERROR | ERROR + 메시지를 뺀 스택 | `[코드]`, `memberId`, `detail` |
| | 애플 서버 알림을 받음(로그아웃시킴 · 탈퇴시킴 · 바꿀 것 없음) | INFO | `vendorType`, `memberId`, 로그아웃이면 `count` |
| | 리프레시 토큰 탈취 감지 | API 실패 한 줄 | `refreshTokenId`, `memberId`, `sinceRevokedSeconds`, `graceSeconds`, 지운 토큰 `count` |
| | 로그아웃으로 로그인 묶음을 지움. 공유 시트 로그인이 풀린 이유를 DB 로는 알 수 없어서다 | INFO | `memberId`, `count` |
| | 공유 시트 세션을 다시 발급해 이전 세션을 지움(지운 것이 1건 이상일 때). 이전 세션이 풀린 이유를 DB 로는 알 수 없어서다 | INFO | `memberId`, 지운 토큰 `count` |
| 약관 동의 | 옛 버전의 약관을 본 동의라 기록하지 않음(이미 지금 버전 이상에 동의한 약관은 남기지 않음). 204 로 답하고 DB 에도 남지 않아 동의 화면이 다시 뜨는 이유를 알 수 없어서다 | INFO | `memberId`, `type`, `shownVersion` |
| API 공통 | 실패 응답 | 5xx(분류 `ErrorCategory.UPSTREAM_RATE_LIMITED` 제외) ERROR + 스택(직접 만들지 않은 예외는 메시지를 뺀 스택), `AUTH_TOKEN_EXPIRED` 남기지 않음, 그 밖 WARN | `[코드]`, `method`, `path`, 회원을 알면 `memberId`, `detail`(`AppException`이 아니면 `cause`, 요청 검증 실패면 `fields`) |
| 행동 이벤트 | 기록 실패 | WARN(스택 없음) | `event`, `memberId`, `cause` |
| | 모르는 들어온 곳(`entryPath`)이라 기록을 건너뜀. 응답이 성공이라 로그가 없으면 웹이 새 값을 먼저 보낸 것을 알 수 없다 | WARN | `event`, `memberId`, `savedItemId`, `entryPath`, `length` |
| 탈퇴 사유 | 기록 실패 | WARN(스택 없음) | `cause`만. 사유와 `memberId`를 남기지 않는다 |
| 기동 | 설정이 비어 기능이 꺼지거나 실패함 | WARN | 환경변수 이름(괄호) |
| 예약 작업 | 바꾼 · 지운 건수(0건이면 남기지 않음) | INFO | `count` |
| | 멈춘 저장물(정리 전 · 벡터 없음)의 작업을 만들지 못함(저장물마다). 다음에 다시 만든다 | WARN | `savedItemId`, `cause` |
| | 보관 기간이 지난 탈퇴 회원의 데이터를 지우지 못함(회원마다). 다음 날 다시 지운다. 탈퇴한 지 33일이 지나면 경보가 읽는 문구로 바꿔 남긴다 | ERROR + 메시지를 뺀 스택 | `memberId`, 33일이 지났으면 `withdrawnDays` |
| | 지울 탈퇴 회원 목록을 읽지 못함. 그날 아무도 지우지 못해 바로 경보가 울린다 | ERROR + 메시지를 뺀 스택 | — |

## 남기면 안 되는 것

- LLM 에 보낸 내용과 받은 응답 원문, 외부 응답 본문
- 사용자가 저장 · 입력한 내용: 링크 주소 · 호스트, 이미지를 여는 서명된 주소, 제목, 요약, 메모, 채팅 질문 · 답변
- 비밀값: 토큰(액세스 · 리프레시 · 카카오 · 애플), 인가 코드, API 키, 비밀번호, 접속 문자열. 환경변수는 이름만 남긴다
- 개인정보: 이메일, 닉네임, 카카오 · 애플 사용자 정보
- 탈퇴 사유. PRD COMMON-04 가 탈퇴 사유를 계정과 연결하지 않고 따로 저장하라고 정하므로 `memberId`와 함께 남기지 않는다
- 요청이 보낸 임의 문자열(커서 등)의 원문. 길이(`length`)만 남긴다. 예외: 들어온 곳(`entryPath`)은 정해진 모양(영문 대문자와 `_`, 30자 이하)일 때만 받은 값을 적는다
- 직접 만들지 않은 예외의 메시지(`e.message`). 주소나 사용자 데이터가 섞일 수 있어 종류(`cause`)만 남긴다. `AppException.detail`은 남길 수 있고, detail 에도 위 값을 넣지 않는다
- 메시지에 위 값을 담을 수 있는 예외를 원인(`cause`)으로 붙여 스택 트레이스로 내보내지 않는다. 직접 만들지 않은 예외(DB 제약 오류, HTTP 클라이언트 I/O 오류, 링크 수집 · LLM 예외 등)는 값 · 주소 · 질문이 메시지에 섞일 수 있어, 경로와 상관없이 스택을 남길 때 메시지를 뺀다. 사본은 `core/common/error`의 `withoutForeignMessages()`로 만든다(원인 · suppressed 까지 `MessageRemovedException`으로 바꾸고, `AppException`은 detail 을 남긴다)

남길 수 있는 것: 위 키 표의 번호, 에러 코드, 외부 상태 코드 · 오류 종류 · 오류 코드, 건수 · 길이, 요청 검증에서 틀린 필드 · 파라미터 이름과 어긴 규칙 이름(`fields`), 정해진 모양의 들어온 곳(`entryPath`), enum 이름(탈퇴 사유는 위에 따라 뺀다).

## 경보 · 대시보드가 읽는 로그

`deploy/prod/observability/grafana/provisioning/alerting/`의 경보와 대시보드가 문구 · 형식 · 수준을 조회한다. 아래를 바꾸면 같은 PR 에서 경보 · 대시보드와 `docs/deployment.md`의 경보 · 대응 표를 함께 고친다.

| 읽는 것 | 조회하는 곳 | 찍는 곳 |
| --- | --- | --- |
| 문구 `작업 실패로 끝낸다`와 `code=<코드>,` 형식(키 이름 `code`, 값 뒤 쉼표, `code`는 `detail`보다 앞), 제외하는 코드 이름. detail 안에는 `code=`를 쓰지 않는다(제외 정규식이 장애 줄까지 뺀다). 문구 `정리 5분 마감으로 끝낸다`(코드 없이 함께 센다) | 경보 `job-failed`(`user-features.yaml`) | `ProcessingJobService`, `ItemService` |
| 문구 `Claude 크레딧·지출 한도 소진`(가운뎃점 U+00B7) | 경보 `llm-credit-exhausted` | `ClaudeLlmClient` |
| 문구 `하루 전체 토큰 상한에 걸렸다` | 경보 `llm-global-limit` | `LlmUsageGuard` |
| 문구 `보관 기한이 3일 지난 탈퇴 회원을 지우지 못했다` · `탈퇴 회원 목록을 읽지 못해 아무도 지우지 못했다` | 경보 `withdrawn-member-overdue` | `WithdrawnMemberCleanupService` |
| 수준 ERROR 건수 | 경보 `app-error-spike`(`rules.yaml`) | 모든 `log.error`(트레이스 전송 로거 `io.opentelemetry.exporter.*` 제외) |
| `[<에러 코드>] ` 머리말의 앞 단어, 없으면 스택(`error.stack_trace`)의 첫 우리 코드 프레임, 그것도 없으면 로거 패키지 이름 | 로그 대시보드의 도메인 분류(`prod-logs.json`, `dev-logs.json`). 스택을 빼면 분류가 로거 기준으로 바뀐다 | `GlobalExceptionHandler`, `AuthenticationErrorEntryPoint`, 모든 로거 |
| 문구 `작업 실패, 다시 시도한다` · `작업 실패로 끝낸다`와 `jobId=<n>, … code=<코드>` 형식(줄 안 첫 `code=`가 원인 코드)과 외부 원인 코드 이름(`LLM_UNAVAILABLE` · `LLM_RATE_LIMITED` · `LINK_UNAVAILABLE` · `LINK_RATE_LIMITED`), `기본 LLM 크레딧 소진, 대체 LLM 으로 넘긴다`, 외부 호출 실패 문구의 앞부분(`Claude 호출 실패:` · `Claude 호출 한도 초과:` · `Claude 크레딧·지출 한도 소진:` · `Gemini 호출 실패:` · `Gemini 호출 한도 초과:` · `Gemini 임베딩 호출 실패:` · `Gemini 임베딩 호출 한도 초과:`), 카카오 실패는 API 실패 로그의 머리말 `[AUTH_OAUTH_UNAVAILABLE]` · `[AUTH_OAUTH_RATE_LIMITED]`와 `detail=` 뒤 `카카오 호출이 실패했다:` · `카카오 호출 한도를 넘었다:` · `카카오 응답에 값이 없다:`(애플도 `애플`로 시작하는 같은 문구다. 두 클라이언트는 실패를 따로 로그로 남기지 않는다. 탈퇴 때 애플 연결 끊기 실패는 머리말과 `detail=`은 같고 문구만 `애플 연결을 끊지 못했지만 탈퇴는 계속한다`다), 단계 `연결 끊기`(탈퇴로 가른다) | 대시보드 `운영 · 개발 외부 API 실패 · 재호출`(`prod-external-retry.json`, `dev-external-retry.json`) | `ProcessingJobService`, `FallbackLlmClient`, `ClaudeLlmClient`, `GeminiLlmClient`, `GeminiEmbeddingClient`, `KakaoOAuthClient`, `AppleOAuthClient`, `AppleTokenVerifier`, `ExternalErrors`(카카오 · 애플 상세 문장), `GlobalExceptionHandler`, `AuthService` |
| 예외 종류 `error.type`이 `.MessageRemovedException`으로 끝나면 그 메시지(`error.message`, 원래 예외 클래스의 전체 이름) | 로그 대시보드의 예외 종류 칸(`prod-logs.json`, `dev-logs.json`). 이름이 바뀌면 칸이 사본 이름만 보인다(`test-scripts.sh`가 클래스 이름을 확인) | `core/common/error`의 `withoutForeignMessages()` |
| 컨테이너 이름 `checkout-app-1` · `checkout-worker-1`(질의는 `container=~"checkout-(app\|worker)-1"`. 처리 작업 · 예약 작업 로그는 worker, API · 채팅 답변 · 작업 발행 로그는 app 에서 나온다) | 로그 경보 다섯 개, Alloy, 대시보드, 트레이스 → 로그 연결(`datasources.yaml`) | Compose 프로젝트 · 서비스 이름. 한쪽만 보는 질의는 `test-scripts.sh`가 막는다 |

- `job-failed`는 사용자 쪽에서 끝난 코드(`ITEM_DELETED`, `LINK_NOT_FOUND`, `LINK_BLOCKED`, `RECLASSIFY_WITHDRAWN`, `RETRY_WITHDRAWN`, `MEMO_CLASSIFY_NO_RESULT`)와 `LLM_LIMIT_EXCEEDED`만 뺀다. `RECLASSIFY_TIME_LIMIT`는 빼지 않는다. 이 코드는 작업 하나가 스레드를 5분 동안 잡았다는 뜻이 아니다. 재분류는 요청한 시각(작업을 만든 시각)부터 5분이 지나도록 끝나지 못했다는 뜻이고, 메모 자동 분류는 시작하고 5분 안에 끝나지 못했거나 요청하고 1시간 안에 시작하지 못했다는 뜻이다. `AnalyzeJobHandler.checkReclassify`가 작업을 시작할 때와 결과를 저장하기 직전에 본다. 어느 쪽이든 작업 큐가 밀렸거나 재시도 · 외부 호출이 늦었다는 신호라 사람이 볼 일이다. API 가 진행 중인 재분류를 끝낸 경우(`failUnfinished`)는 `작업 실패로 끝낸다` 줄을 남기지 않아 이 경보에 잡히지 않는다.
- 채팅 답변 실패와 행동 이벤트 · 탈퇴 사유 기록 실패에는 경보를 두지 않는다. 사용자가 다시 묻거나 요청이 그대로 성공해, 받아도 할 일이 없기 때문이다.
- 문구 경보는 `noDataState: OK`라 문구가 사라지면 오류 없이 울리지 않는다. 그래서 경보가 조회하는 로그 줄은
  - 출력 캡처 테스트(`OutputCaptureExtension`)로 문구와 형식을 고정하고,
  - 로그 호출 위에 조회하는 경보 uid 를 주석으로 적는다.
- 새 문구 경보를 만들 때도 위 둘을 같은 PR 에 넣는다. 경보 라벨 · 설명에는 로그 내용과 회원 · 작업 · 저장물 번호를 넣지 않는다.
- 로그 문구를 바꾸기 전에 `alerting/`과 `dashboards*/`에서 그 문구를 grep 한다.
