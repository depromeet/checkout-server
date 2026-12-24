# 테스트 전략

코드 대부분을 에이전트가 쓴다. 테스트는 "에이전트가 쓴 코드가 맞는지"를 사람이 일일이 읽지 않고도 확인하는 수단이다. 그래서 테스트 수보다 **틀린 코드를 통과시키지 않는 것**을 기준으로 방식을 정한다.

## 1. 계층별 방식

| 대상 | 무엇을 확인하나 | Spring | 바깥 의존을 대신하는 것 |
| --- | --- | --- | --- |
| `core` 도메인 모델 | 생성 규칙, 상태 변경, 계산 | 띄우지 않는다 | 없음 |
| `core` 서비스 | 업무 흐름, 예외, 재시도 판정 | 띄우지 않는다. 생성자로 직접 조립한다 | 직접 만든 가짜 구현 |
| `infra` 저장소 | 쿼리 결과, 제약 조건, 동시 실행. 서비스의 `@Transactional` 경계(롤백, 잠금 유지) | 필요한 만큼. 서비스는 생성자로 만들어 트랜잭션 프록시(`transactionalProxy`)를 입힌다 | 실제 PostgreSQL (Testcontainers) |
| `infra` 외부 연동 | 시간 초과·한도 초과·오류 응답을 내부 예외로 바꾸는지 | 띄우지 않는다. 설정에 따라 빈이 달라지는 테스트만 최소 컨텍스트(`ApplicationContextRunner`)를 띄운다 | 가짜 HTTP 서버. SQS 구현은 SQS 호환 서버(ElasticMQ, 2절), S3 구현은 S3 호환 서버(S3Mock, 2절) |
| `api` 컨트롤러 | 요청 검증, 서비스로 넘기는 값, 상태 코드와 응답 형식 | 컨트롤러와 예외 처리기만 | 서비스를 목으로 |
| `worker` | 작업 실행 순서, 실패 처리 | 띄우지 않는다. 설정 플래그로 켜고 끄는 테스트만 최소 컨텍스트(`AnnotationConfigApplicationContext`)를 띄운다 | 가짜 작업 큐, 가짜 저장소, 가짜 답변기 |
| 전체 | 애플리케이션이 뜨는지, 마이그레이션이 적용되는지, 설정을 조립했을 때만 보이는 동작(Swagger 문서, 지표 · 트레이스, 경로 접두어, 실제 DB에서의 요청 거절) | 전체 | 실제 PostgreSQL |
| 구조 | 모듈·패키지 규칙 | 띄우지 않는다 | — (`ArchitectureTest`) |

전체 컨텍스트를 띄우는 테스트는 느리고 메모리를 많이 쓴다. 조립해야만 확인할 수 있는 것만 둔다.

## 2. 가짜 구현, 목, 실제 DB를 쓰는 기준

| 대역 | 쓰는 곳 | 이유 |
| --- | --- | --- |
| 가짜 구현 (경계 인터페이스를 메모리로 구현한 클래스) | 서비스, 워커 테스트 | 실제처럼 동작하므로 "무엇이 저장됐는가"로 검증한다. 구현을 고쳐도 테스트를 고칠 일이 적다 |
| 목 (Mockito) | 컨트롤러 테스트에서 서비스를 대신할 때만 | 컨트롤러가 확인할 것은 값 전달과 변환뿐이다 |
| 실제 PostgreSQL | 저장소 테스트, 전체 테스트 | 쿼리는 실행해 봐야 검증된다 |
| 가짜 HTTP 서버 | 외부 연동 클라이언트 테스트 | 시간 초과와 오류 응답을 실제 통신으로 재현한다 |
| SQS 호환 서버 (ElasticMQ, Testcontainers) | `JobQueue`의 SQS 구현 테스트 | AWS 없이 실제 SQS API로 발행·받기·삭제를 확인한다. 서비스·워커 테스트는 `JobQueue`의 가짜 구현을 쓴다 |
| S3 호환 서버 (S3Mock, Testcontainers) | `ImageStorage`의 S3 구현 테스트 | AWS 없이 실제 S3 API로 올리기·주소로 받기·지우기를 확인한다. S3Mock은 주소의 서명과 기한을 검사하지 않아, 서명은 AWS SDK가 같은 시각에 만든 것과 비교한다. 기한이 지난 주소가 막히는지는 개발 버킷에서 사람이 확인한다 |

서비스 테스트에 목을 쓰지 않는 이유는 "저장소의 이 메서드가 한 번 불렸다"는 검증이 구현을 그대로 옮겨 적은 것이라 틀린 구현도 통과시키기 때문이다. H2 같은 대체 DB를 쓰지 않는 이유는 실행을 잡는 조건부 UPDATE의 동시성처럼 PostgreSQL에서만 확인되는 동작이 있기 때문이다.

**예시** (클래스 이름은 설명용이다)

```kotlin
// 쓰지 않는 방식: "저장 메서드가 불렸다"만 확인한다. 잘못된 값을 저장해도 통과한다.
service.register(command)
verify(repository).save(any())

// 쓰는 방식: 무엇이 저장됐는지 확인한다.
val items = FakeItemRepository()
val service = ItemService(items, jobs, clock)
service.register(command)
assertEquals(ItemStatus.PENDING, items.all().single().status)
```

## 3. 공용 테스트 도구의 위치

Gradle의 test-fixtures(`src/testFixtures`)에 둔다. 다른 모듈의 테스트가 `testImplementation(testFixtures(project(":모듈")))`로 가져다 쓴다.

| 위치 | 두는 것 |
| --- | --- |
| `core/src/testFixtures` | 경계 인터페이스의 가짜 구현, 도메인 객체를 만드는 함수, 가짜 구현으로 서비스를 조립하는 함수(`itemService` 등), 고정 시계(`FixedClock`), 다른 스레드를 기다리는 함수(`awaitUntil`) |
| `infra/src/testFixtures` | 테스트용 PostgreSQL 컨테이너 설정(`PostgreSqlContainerConfiguration`), 저장소 테스트 도우미(트랜잭션 프록시 `transactionalProxy`, 데이터 정리 `DatabaseCleaner`), 외부 연동 테스트 도우미(가짜 DNS 해석기 `FakeDnsResolver`, robots.txt 요청을 페이지 요청과 나눠 답하는 가짜 HTTP 서버 Dispatcher `RobotsTxtDispatcher`) |

가짜 구현을 한 곳에 두면 인터페이스가 바뀔 때 한 곳만 고치면 된다.

## 4. 작성 규칙

대역 사용, 가짜 구현, 실제 DB 테스트, 이름과 구조 규칙은 [.claude/rules/testing.md](../.claude/rules/testing.md)에 둔다. 테스트 코드를 다룰 때 에이전트가 읽는 원본이다. 기능과 테스트를 같은 PR에 넣는 것, 실패한 테스트를 약하게 고치지 않는 것은 모든 작업에 적용되므로 `CLAUDE.md`에 있다.

## 5. 테스트하지 않는 것

| 대상 | 이유 |
| --- | --- |
| 값만 옮기는 코드, 프레임워크가 보장하는 동작 | 깨질 일이 없는 테스트는 유지 비용만 든다 |
| 실제 LLM 호출 | 비용이 들고 팀 공용 키가 필요하다. 자동 테스트에서는 분석기를 가짜 구현으로 대신한다. 응답 품질은 사람이 따로 확인한다. 채팅 답변은 `CHAT_EVAL=1`로 켤 때만 도는 검증 테스트(`ChatAnswerWritingEvalTest`)로 실제 응답을 받아 사람이 판정한다 |
| 커버리지 수치 | 기준을 두지 않는다. 수치를 채우려는 테스트가 늘어난다 |

## 6. 실행

```bash
./gradlew build                 # 전체 테스트 + 포맷 검사 (Docker 필요)
./gradlew :core:test            # 모듈 하나
./gradlew :core:test --tests "com.depromeet.checkout.core.SomeTest"   # 테스트 클래스 하나
```

`main`으로 가는 PR은 전체 테스트를 실행하고, 통과해야 머지할 수 있다. `main` 푸시(머지 후)도 전체 테스트를 실행하고, 통과해야 이미지를 올린다. 기능 브랜치와 `develop` 푸시는 바뀐 모듈과 그 모듈에 의존하는 모듈의 테스트, 구조 테스트(`ArchitectureTest`), 포맷 검사를 실행한다. 빌드 전체에 영향을 주는 파일이 바뀌면 전체 테스트를 실행한다. 고르는 규칙은 [ci.md](ci.md)에 있다. `production` 푸시는 테스트를 다시 돌리지 않고 같은 트리의 `main` CI가 성공했는지 본다.
