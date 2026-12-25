<div align="center">

<img src=".github/assets/logo.png" width="96" alt="CheckOut 로고">

# CheckOut Server

저장한 정보를 다시 꺼내 쓰는 공간 · [check-out.dev](https://check-out.dev)

[![CI](https://github.com/depromeet/checkout-server/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/depromeet/checkout-server/actions/workflows/ci.yml)

</div>

## Overview

링크를 저장만 하고 다시 보지 않는 문제를 푼다. 저장하면 서버가 원문을 읽어 정리하고, 필요할 때 다시 꺼내 준다.

- **자동 정리**: 원문을 수집해 LLM으로 요약 · 카테고리 · 주제어를 만든다
- **컬렉션**: 현황 카드, 미확인 · 전체 · 북마크 목록, 저장물 상세
- **채팅**: 내 저장물에서 찾아 그 안에서만 답한다
- **계정**: 카카오 · 애플 로그인, 외부 AI 전송 동의 · 철회

기능 정의는 [PRD](https://github.com/depromeet/checkout-spec/blob/main/PRD.md), API 스펙은 [be/](https://github.com/depromeet/checkout-spec/tree/main/be)에 있다.

## Project Status

- **Current**: 프리런칭(12/12) 출시 뒤 운영 중. 범위는 [scope.md](docs/plan/scope.md). 같은 이미지를 app(api) · worker(작업 큐 · 스케줄러) 컨테이너 둘로 띄운다
- **Planned**: 이미지 AI 정리 · 여러 장 담기

## Tech Stack

| Area | Stack |
| --- | --- |
| Backend | Kotlin 2.3 · Spring Boot 4.1 · JDK 25 · Gradle |
| Database | PostgreSQL 16 · Flyway |
| Messaging | AWS SQS + DLQ (로컬은 ElasticMQ) |
| Image storage | AWS S3 (로컬은 S3Mock) |
| AI | Claude · Gemini |
| Infrastructure | AWS Lightsail · Docker Compose · Caddy · Terraform · GitHub Actions · GHCR |
| Observability | Grafana · Alloy · Loki · Prometheus · Tempo |

## Getting Started

Docker가 필요하다. JDK 25는 Gradle이 알아서 내려받는다.

```bash
cp .env.example .env                 # DB_NAME · DB_USERNAME · DB_PASSWORD · DB_URL 채우기
docker compose up -d --wait          # PostgreSQL · ElasticMQ · S3Mock
./gradlew :api:bootRun               # http://localhost:8080
curl localhost:8080/actuator/health  # {"status":"UP"}
```

- 로컬은 DB 값만 있으면 뜬다. 카카오 · 애플 · LLM 키가 비면 로그인 · 정리 · 채팅만 실패한다
- 실제 키는 서버 파트에 묻는다. 변수 전체와 서버 설정은 [deployment.md](docs/deployment.md) 5절

```bash
./gradlew build                      # 빌드 + 테스트 + 포맷 검사 (Docker 필요)
./gradlew ktlintFormat               # 포맷 맞추기
```

## Development Workflow

- 기능: `main`에서 브랜치를 따서 `main`으로 PR, squash 머지
- 개발 서버: 기능 브랜치를 `develop`에 머지해 푸시
- 운영 배포: `main` → `production` 릴리스 PR

브랜치 · 커밋 · PR 규칙은 [conventions.md](docs/conventions.md), CI는 [ci.md](docs/ci.md)에 있다.

## System Architecture

<!-- 그림 원본은 .github/assets/system-architecture.drawio 다. draw.io(app.diagrams.net)에서 열어 고치고, SVG 로 내보낼 때 투명 배경을 끄고 화면 모드(Appearance)를 Light · Dark 로 한 번씩 골라 아래 두 파일을 바꾼다. -->
<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/system-architecture-dark.svg">
  <img src=".github/assets/system-architecture-light.svg" width="100%" alt="시스템 구성. 웹 요청이 Caddy를 거쳐 app 컨테이너로 들어오고, 그 안에서 api 모듈과 worker 모듈이 한 JVM 프로세스로 돈다. api가 SQS에 작업을 발행하고 worker가 소비한다. api와 worker 모두 PostgreSQL을 쓰고 LLM · 카카오 · 링크 원문을 호출한다. 관측 도구가 Discord로 경보를 보내고, 운영 서버만 S3에 백업한다. GitHub Actions가 이미지를 GHCR에 올리고 서버가 받아 띄운다. 예정: worker 컨테이너 증설, 이미지 처리 · 저장소 추가.">
</picture>

1. **요청**: 웹(Vercel)이 `/api/v1` 요청을 서버로 넘기고, Caddy가 HTTPS로 받는다
2. **작업 발행**: 오래 걸리는 일(링크 수집 · 정리 · 임베딩)은 api가 SQS에 올린다
3. **작업 소비**: worker가 받아 처리한다. 실패하면 DB 기준으로 재시도한다
4. **DB**: api와 worker가 같은 PostgreSQL을 쓴다
5. **외부 호출**: LLM, 카카오 · 애플 로그인, 링크 원문 수집
6. **관측**: 로그 · 지표 · 트레이스를 모으고 경보를 Discord로 보낸다
7. **백업**: 운영 서버만 S3에 백업한다
8. **배포**: Actions가 이미지를 GHCR에 올리고 서버가 받아 띄운다

> [!NOTE]
> 이미지는 하나이고, 서버에서는 같은 이미지를 `WORKER_ENABLED` · `SCHEDULER_ENABLED`만 달리해 app · worker 컨테이너 둘로 띄운다. 이유는 [architecture.md](docs/architecture.md) 4절에 있다.

세부 설정은 [deployment.md](docs/deployment.md) 6 · 7절, 배포 구성의 이유는 [architecture.md](docs/architecture.md) 4절.

## Module Architecture

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/module-architecture-dark.svg">
  <img src=".github/assets/module-architecture-light.svg" width="100%" alt="모듈 의존 관계. api와 worker는 코드에서 core에만 의존한다. infra는 core의 경계 인터페이스를 구현한다. 지금 실행 모듈은 api 하나이고, 실행할 때 infra와 worker를 함께 조립한다. worker를 독립 실행으로 나누면 worker도 infra를 조립한다.">
</picture>

| Module | 역할 |
| --- | --- |
| `core` | 도메인 모델 · 서비스 · 경계 인터페이스 |
| `infra` | DB · 외부 연동 · 토큰 구현 |
| `api` | 컨트롤러 · DTO · 설정. 지금 유일한 실행 모듈 |
| `worker` | 작업 큐 수신 · 예약 작업 |

`api`는 `infra` · `worker`를 `runtimeOnly`로만 의존한다. 그래서 컨트롤러에서 JPA 엔티티나 LLM 클라이언트를 쓰면 컴파일되지 않는다.

## Key Design Decisions

**작은 팀이 유지할 수 있는 만큼만.** 헥사고날 구조에서 필요한 원칙만 가져왔다.

| 가져온 것 | 덜어 낸 것 |
| --- | --- |
| 의존은 `core`를 향한다 | 서비스마다 입력 인터페이스 |
| 바깥 경계는 인터페이스로 | 유스케이스마다 클래스 |
| 도메인 모델과 JPA 엔티티 분리 | 계층마다 모델 변환 |

**규칙은 문서보다 컴파일러로.** AI 에이전트와 함께 코드를 쓰기 때문에 지킬 규칙을 Gradle 모듈 경계로 강제한다. 문서는 잊혀도 컴파일 오류는 무시할 수 없다.

자세한 이유는 [architecture.md](docs/architecture.md) 5 · 6 · 10절.

## Working with AI Agents

사람과 Claude Code가 같은 규칙을 읽는다.

- [CLAUDE.md](CLAUDE.md): 시작점. 빌드 방법, 공통 규칙, 규칙 파일 목록
- `.claude/rules/`: 규칙의 원본. 다루는 파일에 따라 필요한 규칙만 읽힌다
- `docs/`: 구조 설명과 정한 이유

규칙은 한 곳에만 두고, 코드가 바뀌면 같은 PR에서 문서도 고친다. `main` · `develop` 대상 PR은 `doc-review`가 코드와 문서를 대조한다.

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
