<div align="center">

<img src=".github/assets/logo.png" width="96" alt="CheckOut 로고">

# CheckOut Server

저장한 정보를 다시 꺼내 쓰는 공간 · [check-out.dev](https://check-out.dev)

[![CI](https://github.com/depromeet/checkout-server/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/depromeet/checkout-server/actions/workflows/ci.yml)

</div>

## Overview

링크를 저장만 하고 다시 보지 않는 문제를 푼다. 저장하면 서버가 원문을 읽어 정리하고, 다시 꺼낼 수 있게 보여 준다.

- **저장과 자동 정리**: 원문을 수집해 LLM으로 요약 · 카테고리 · 주제어를 만든다
- **컬렉션**: 현황 카드, 미확인 · 전체 · 북마크 목록, 저장물 상세
- **채팅으로 다시 찾기**: 질문과 가까운 저장물을 임베딩으로 찾고, 찾은 저장물로만 답한다
- **카카오 로그인**, 외부 AI 전송 동의 · 철회

기능 정의는 [checkout-spec](https://github.com/depromeet/checkout-spec)의 [PRD.md](https://github.com/depromeet/checkout-spec/blob/main/PRD.md), 웹과 맞춘 API 스펙은 [be/](https://github.com/depromeet/checkout-spec/tree/main/be)에 있다. be/는 서버 파트가 관리한다.

## Project Status

- **Current**: 프리런칭 범위([scope.md](docs/plan/scope.md)). api · worker · 스케줄러가 컨테이너 하나, JVM 하나에서 돈다
- **Planned**: worker를 별도 컨테이너로 증설한다. 이미지 처리 · 저장소를 추가한다(구성 미정)

## Tech Stack

| Area | Stack |
| --- | --- |
| Backend | Kotlin 2.3 · Spring Boot 4.1 (Spring MVC, 가상 스레드) · JDK 25 · Gradle |
| Database | PostgreSQL 16 · Flyway |
| Messaging | AWS SQS 표준 큐 + DLQ (로컬은 ElasticMQ) |
| AI | Claude(기본) · Gemini(대체 · 임베딩) |
| Infrastructure | AWS Lightsail · Docker Compose · Caddy · Terraform · GitHub Actions · GHCR |
| Observability | Grafana · Alloy · Loki · Prometheus · Tempo · OpenTelemetry |

## Getting Started

Docker(Compose v2)가 필요하다. JDK 25는 없으면 Gradle 툴체인이 내려받는다.

```bash
cp .env.example .env                 # 처음 한 번. 아래 표의 값을 채운다
docker compose up -d --wait          # PostgreSQL(5432) · ElasticMQ(9324). DB가 준비될 때까지 기다린다
./gradlew :api:bootRun               # http://localhost:8080 · 프로필 local
curl localhost:8080/actuator/health  # {"status":"UP"}
```

| Variable | Local (`local`) | Server (`dev` · `prod`) |
| --- | --- | --- |
| `DB_NAME` · `DB_USERNAME` · `DB_PASSWORD` | 필수. Compose가 이 값으로 DB를 만든다 | 필수 |
| `DB_URL` | 필수. 예: `jdbc:postgresql://localhost:5432/<DB_NAME>` | 넣지 않는다. Compose가 `DB_NAME`으로 만든다 |
| `SQS_QUEUE_URL` · `SQS_REGION` · `SQS_ENDPOINT` | `.env`에 없으면 로컬 ElasticMQ(`team1-jobs`)를 쓴다 | URL · 리전은 필수, `SQS_ENDPOINT`는 비운다 |
| `JWT_SECRET` | 비우면 임시 키로 뜬다. 재시작하면 토큰이 무효가 된다 | 없으면 뜨지 않는다 |
| `KAKAO_CLIENT_ID` · `KAKAO_CLIENT_SECRET` · `KAKAO_ALLOWED_REDIRECT_URIS` | 비우면 경고만 남기고 로그인이 실패한다 | 없으면 뜨지 않는다 |
| `ANTHROPIC_API_KEY` · `GEMINI_API_KEY` | 비우면 경고만 남기고 LLM 호출이 실패한다. 임베딩은 Gemini 키가 있어야 한다 | 둘 다 없으면 뜨지 않는다 |

실제 값은 서버 파트에 묻고 커밋하지 않는다. 전체 목록은 [docs/deployment.md](docs/deployment.md) 5절에 있다.

```bash
./gradlew build                      # 전체 빌드 + 테스트 + 포맷 검사 (Testcontainers라 Docker 필요)
./gradlew :core:test                 # 모듈 하나만 테스트
./gradlew ktlintFormat               # 포맷 맞추기
```

## Development Workflow

| Purpose | Branch |
| --- | --- |
| 기능 개발 | `main`에서 `타입/이슈번호-설명`을 따서 `main`으로 PR, squash 머지 |
| 개발 서버 확인 | 기능 브랜치를 `develop`에 머지해 푸시하면 개발 서버에 반영된다 |
| 운영 배포 | `main` → `production` 릴리스 PR을 머지 커밋으로 머지하면 운영 서버에 반영된다 |

커밋 · PR 형식은 [docs/conventions.md](docs/conventions.md)를 따른다. CI 범위는 [docs/ci.md](docs/ci.md)에 있다.

## System Architecture

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/system-architecture-dark.svg">
  <img src=".github/assets/system-architecture-light.svg" width="100%" alt="시스템 구성. 웹 요청이 Caddy를 거쳐 app 컨테이너로 들어오고, 그 안에서 api 모듈과 worker 모듈이 한 JVM 프로세스로 돈다. api가 SQS에 작업을 발행하고 worker가 소비한다. api와 worker 모두 PostgreSQL을 쓰고 LLM · 카카오 · 링크 원문을 호출한다. 관측 도구가 Discord로 경보를 보내고, 운영 서버만 S3에 백업한다. GitHub Actions가 이미지를 GHCR에 올리고 서버가 받아 띄운다. 예정: worker 컨테이너 증설, 이미지 처리 · 저장소 추가.">
</picture>

1. **요청**: 브라우저는 웹(Vercel)의 `/api/v1`을 부르고 웹이 서버로 넘긴다. Caddy가 HTTPS를 받아 app에 전달한다
2. **작업 발행**: 링크 수집 · 분석 · 임베딩처럼 오래 걸리는 일은 api가 SQS에 작업 ID만 올린다
3. **작업 소비**: worker가 받아 처리한다. 재시도 · 실패 판정의 기준은 DB의 작업 상태이고, DLQ는 안전망이다
4. **DB 접근**: api와 worker 모두 PostgreSQL을 쓴다
5. **외부 호출**: LLM(정리 · 임베딩 · 채팅 답변), 카카오 로그인, 링크 원문 수집
6. **관측**: 로그 · 지표 · 트레이스를 서버 안에서 모아 보관하고, 경보를 Discord로 보낸다
7. **백업**: 운영 서버만 DB 덤프와 로그 원본을 S3에 올린다. 개발 서버는 백업하지 않는다
8. **배포**: GitHub Actions가 테스트를 통과한 이미지를 GHCR에 올리고 서버가 받아 띄운다

큐 설정과 재시도, 서버 구성의 세부는 [docs/deployment.md](docs/deployment.md) 6 · 7절, 배포 구성의 이유는 [docs/architecture.md](docs/architecture.md) 4절에 있다.

> [!NOTE]
> api와 worker는 코드에서 나뉜 모듈이고, 배포 단위는 지금 `app` 컨테이너 하나다. 역할은 `WORKER_ENABLED`(작업 큐 수신)와 `SCHEDULER_ENABLED`(예약 작업)로 켜고 끈다. 지금도 같은 이미지를 역할 플래그만 바꿔 컨테이너 둘로 띄울 수 있다. worker를 따로 배포할 때 하는 일은 [docs/architecture.md](docs/architecture.md) 5절 "확장할 때 하는 일"에 있다.

## Module Architecture

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/module-architecture-dark.svg">
  <img src=".github/assets/module-architecture-light.svg" width="100%" alt="모듈 의존 관계. api와 worker는 코드에서 core에만 의존한다. infra는 core의 경계 인터페이스를 구현한다. 지금 실행 모듈은 api 하나이고, 실행할 때 infra와 worker를 함께 조립한다. 예정: worker를 독립 실행하면 worker도 infra를 조립한다.">
</picture>

| Module | 두는 것 |
| --- | --- |
| `core` | 도메인 모델, 서비스, 경계 인터페이스(저장소 · 외부 연동), 에러 코드 |
| `infra` | 경계 인터페이스 구현: DB(`storage`), LLM · 링크 · 카카오 · SQS(`external`), 토큰(`security`) |
| `api` | 컨트롤러, 요청 · 응답 DTO, 설정. 지금 유일한 실행 모듈 |
| `worker` | 작업 큐 수신(`job`), 예약 작업(`schedule`). 지금은 `api`에 포함돼 실행된다 |

`api`는 `infra` · `worker`를 `runtimeOnly`로만 의존한다. 컨트롤러가 JPA 엔티티나 LLM 클라이언트를 직접 쓰면 컴파일되지 않는다.

## Key Design Decisions

**Small team, maintainable architecture.** 서버 두 명이 유지할 수 있는 만큼만 둔다. 헥사고날 구조에서 필요한 원칙만 가져왔다.

| 가져온 것 | 덜어 낸 것 |
| --- | --- |
| 의존이 안쪽(`core`)을 향한다 | 서비스마다 두는 입력 인터페이스. 컨트롤러가 서비스 클래스를 직접 부른다 |
| 바깥으로 나가는 경계의 인터페이스 | 유스케이스마다 클래스 하나. 기능 단위 서비스에 메서드로 둔다 |
| 도메인 모델과 JPA 엔티티 분리 | 계층마다의 모델 변환. 컨트롤러와 저장소 구현 두 곳에서만 변환한다 |

**Boundaries enforced by the compiler.** 코드 대부분을 AI 에이전트와 함께 쓰기 때문에, 지키려는 규칙을 문서가 아니라 Gradle 모듈 경계로 강제한다. 문서로 둔 규칙은 잊히지만 컴파일 오류는 무시할 수 없다.

**Room to scale without rewrites.** 진입점이 `api` · `worker` 모듈로 나뉘어 있어, worker를 따로 띄워도 서비스 코드는 그대로다. 지금은 한 컨테이너로 운영 비용을 줄인다.

경계마다 막는 것, 패키지 규칙, 정한 이유는 [docs/architecture.md](docs/architecture.md) 5 · 6 · 10절에 있다.

## Working with AI Agents

이 레포는 Claude Code와 함께 작업한다. 사람과 에이전트가 같은 규칙을 읽고, 규칙은 한 곳에만 둔다.

```
CLAUDE.md              항상 읽힘     프로젝트 소개, 빌드, 공통 작업 규칙, 아래로 가는 표
.claude/rules/         규칙의 원본
├── architecture.md    항상 읽힘     모듈, 위치와 이름, 호출, 도메인 모델, 트랜잭션
├── api.md · worker.md 그 모듈을 다룰 때
├── storage.md         DB · 마이그레이션을 다룰 때
├── external.md        외부 연동을 다룰 때
├── testing.md         테스트를 다룰 때
└── logging.md         main 코드 · 관측 설정을 다룰 때
.claude/skills/        next-story · plan-sync · doc-check
docs/                  필요할 때만   구조 설명, 그림, 정한 이유
```

- 규칙은 `.claude/rules/`, 설명과 이유는 `docs/`. 같은 내용을 두 곳에 적지 않는다
- 문서에는 지금 상태만 적는다. 변경 이력은 git에 있다
- 구조 · 규칙 · API가 바뀌면 같은 PR에서 문서를 고친다. PR마다 `doc-review`가 바뀐 코드와 서버 문서, spec의 PRD · be/를 대조한다

## Documentation

| Document | 내용 |
| --- | --- |
| [architecture.md](docs/architecture.md) | 배포 구성, 모듈 · 패키지, 도메인 모델, 결정 기록 |
| [deployment.md](docs/deployment.md) | 요구 사항, 프로필, 환경변수, 서버 구성 |
| [conventions.md](docs/conventions.md) | 브랜치 · 커밋 · PR 규칙 |
| [testing.md](docs/testing.md) | 테스트 방식 |
| [ci.md](docs/ci.md) | CI 실행 범위, 이미지, 문서 검사 |
| [metrics.md](docs/metrics.md) | 지표와 이벤트 |
| [plan/](docs/plan/roadmap.md) | 범위 · 로드맵 · 스토리 |

Related: [checkout-spec](https://github.com/depromeet/checkout-spec) · [checkout-client](https://github.com/depromeet/checkout-client)

## Team

<table>
  <tr>
    <td align="center"><a href="https://github.com/nahyeon99"><img src="https://github.com/nahyeon99.png?size=200" width="100" alt="nahyeon99 프로필 사진"><br><b>Nahyeon Kim</b></a><br>Server · Lead</td>
    <td align="center"><a href="https://github.com/SH-Seol"><img src="https://github.com/SH-Seol.png?size=200" width="100" alt="SH-Seol 프로필 사진"><br><b>Seunghwan Seol</b></a><br>Server</td>
  </tr>
</table>
