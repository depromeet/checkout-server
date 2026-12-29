---
paths:
  - "core/src/test/**"
  - "core/src/testFixtures/**"
  - "infra/src/test/**"
  - "infra/src/testFixtures/**"
  - "api/src/test/**"
  - "worker/src/test/**"
---

# 테스트 규칙

계층별 방식과 이유는 `docs/testing.md`에 있다.

## 대역

- 서비스·워커 테스트는 Spring 없이 생성자로 조립하고, 바깥 의존은 직접 만든 가짜 구현으로 바꾼다. 목을 쓰지 않는다.
- 예외: 워커·스케줄러를 설정 플래그로 켜고 끄는 테스트만 최소 Spring 컨텍스트(`AnnotationConfigApplicationContext`)를 띄운다. 켜고 끄기가 Spring 조건으로만 동작해서다.
- 예외: 서비스의 `@Transactional` 경계(실패하면 함께 되돌리는지, 잠금이 트랜잭션 끝까지 유지되는지)는 `infra` 저장소 테스트에서 실제 DB 로 확인한다. 서비스를 생성자로 만들고 `transactionalProxy`로 Spring 트랜잭션 프록시를 입혀 부른다. `TransactionTemplate`으로 트랜잭션을 대신 열지 않는다. 그러면 애너테이션을 지워도 통과한다.
- 목(Mockito)은 컨트롤러 테스트에서 서비스를 대신할 때만 쓴다.
- 쿼리는 실제 PostgreSQL(`PostgreSqlContainerConfiguration`)에서 실행해 검증한다. `EntityManager`나 Spring Data 리포지토리를 목으로 만들지 않는다. H2를 쓰지 않는다.
- 외부 연동 클라이언트는 가짜 HTTP 서버로 테스트한다. 실제 LLM을 호출하지 않는다.
  - 예외: `JobQueue`의 SQS 구현은 SQS 호환 서버(ElasticMQ, Testcontainers)로 테스트한다. ElasticMQ가 내지 않는 오류 응답(권한 오류 등)은 가짜 HTTP 서버로 테스트한다.
  - 예외: `ImageStorage`의 S3 구현은 S3 호환 서버(S3Mock, Testcontainers)로 테스트한다. S3Mock은 주소의 서명과 기한을 검사하지 않아, 서명은 AWS SDK가 만든 것과 비교한다.
  - 예외: 실제 LLM 응답을 사람이 확인하려는 검증 테스트(`ChatAnswerWritingEvalTest`)는 환경변수(`CHAT_EVAL=1`)로 켤 때만 실제 LLM을 부른다. 빌드와 CI에서는 돌지 않고, 통과 여부로 판정하지 않는다. 결과는 `build/` 아래에 쓰고 커밋하지 않는다.

## 가짜 구현과 공용 도구

- 가짜 구현은 테스트 파일마다 만들지 않고 test-fixtures에 둔다. `core/src/testFixtures`에는 가짜 구현, 도메인 객체를 만드는 함수, 서비스를 조립하는 함수(`itemService` 등), 고정 시계(`FixedClock`), 다른 스레드를 기다리는 함수(`awaitUntil`), `infra/src/testFixtures`에는 PostgreSQL 컨테이너 설정, 저장소 테스트 도우미, 외부 연동 테스트 도우미(가짜 DNS 해석기, robots.txt 요청을 페이지 요청과 나눠 답하는 가짜 HTTP 서버 Dispatcher)를 둔다.
- 가짜 구현은 실제 구현의 계약(번호 발급, 유니크 제약 위반, 없는 대상 조회)을 따른다. 테스트 전용 조회 메서드는 둬도 된다.
- 시각은 `Clock`을 주입받아 고정한다.
  - 예외: DB 시각(`now()`)으로 판정하는 흐름(30초 지난 답변 등)을 실제 DB 테스트에서 부를 때는 넘기는 시각을 DB 에서 읽는다(`select now()`). 고정 시각은 DB 의 판정과 어긋난다.

## 실제 DB 테스트

- 컨테이너 하나를 여러 테스트가 같이 쓴다. 건수 단언은 그 테스트가 만든 데이터로 좁혀서 센다.
- 커밋 이후 동작(작업 획득, 중복 방지)을 확인하는 테스트는 `@Transactional`로 롤백하지 않는다. 커밋하고, 만든 데이터를 직접 지운다.
- 스키마는 Flyway가 만든다. 테스트용 스키마를 따로 두지 않는다.

## 작성

- 이름은 한국어 문장으로 동작을 적는다. (`` `만료된 작업은 다시 획득할 수 있다` ``)
- 준비 → 실행 → 확인 순서로 쓰고 빈 줄로 구분한다. 테스트 하나는 동작 하나를 확인한다.
- 단언은 `kotlin.test`와 JUnit을 쓴다. 단언 라이브러리를 추가하지 않는다.
