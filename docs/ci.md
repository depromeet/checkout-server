# CI

GitHub Actions(`.github/workflows/ci.yml`)가 테스트를 돌리고 서버 이미지를 GHCR에 올린다. 변경을 문서·spec과 비교하는 검사(`.github/workflows/doc-review.yml`)는 5장, PR을 Claude가 리뷰하는 검사(`.github/workflows/claude-review.yml`)는 6장, 의존성 업데이트(Dependabot)와 이미지 취약점 검사(Grype)는 8장에 있다. PR 형식 검사(`convention.yml`)와 담당자 자동 지정(`auto-assign.yml`)은 [conventions.md](conventions.md)에 있다. 이 문서는 무엇을 언제 돌리는지와 그렇게 정한 이유를 담는다.

## 1. 실행 범위

| 이벤트 | 테스트 | 이미지 |
| --- | --- | --- |
| `main` 대상 PR | 전체 | 없음 |
| `main` 푸시 (PR 머지) | 전체 | `main` 태그 (운영에 나갈 후보) |
| `production` 푸시 (릴리스 PR 머지) | 없음 | 같은 트리의 `main` CI가 성공했으면 그 실행이 직접 빌드해 `production` 태그와 이력 태그로 올린다(지문 재사용 없음). 올린 digest로 운영 서버에 반영 |
| `develop` 푸시 | 영향받는 모듈의 테스트 | `develop` 태그 (개발 서버용). 올린 뒤 개발 서버에 반영 |
| 기능 브랜치 푸시 | 영향받는 모듈의 테스트 | 없음 |
| 수동 실행 | 전체 | 없음 |

- 브랜치 보호의 필수 검사는 CI 워크플로의 `ci-result`와 Convention 워크플로의 `convention`이다. `ci-result`는 CI의 검사 잡(`test`, `docs`) 결과를 모은 잡이다. 검사 잡을 추가하면 이 잡과 `image` 잡의 `needs`에 더하고, `test`·`docs`처럼 `production` 푸시에서는 돌지 않게 한다(`if: github.event_name != 'push' || github.ref != 'refs/heads/production'`). `production`을 골라 수동 실행하면 돈다.
- `develop`·`main` 이미지는 검사 잡이 모두 통과해야 올린다. CI가 실패한 커밋은 이미지도 개발 서버 반영도 나가지 않는다. `production` 이미지의 관문은 같은 트리의 `main` CI 결과다(아래).
- `ci-result`라는 이름은 `main` 대상 PR 실행(전체 테스트)에만 붙는다. 브랜치 푸시 실행은 `ci-result (push)`로 남아 필수 검사가 아니다. 같은 커밋에 두 실행이 같은 이름을 남기면 GitHub이 어느 결과로 머지를 허락할지 문서에 정해져 있지 않기 때문이다.
- `docs` 잡은 `production` 푸시가 아니면 이벤트와 바뀐 파일에 관계없이 항상 돈다. 문서 검사(`scripts/check-docs.sh`)와 Gradle 밖의 스크립트 테스트(`scripts/test-check-docs.sh`, `scripts/test-check-convention.sh`, `scripts/claude/test-next-story.sh`, `scripts/claude/test-fetch-prd.sh`, `scripts/ci/test-cleanup-images.sh`, `scripts/ci/test-check-grype-ignore.sh`, `scripts/ci/test-grype-summary.sh`, `scripts/ci/test-doc-review-report.sh`, `scripts/ci/test-claude-review.sh`, `terraform/scripts/test-put-param.sh`, `terraform/prod/app/lambda/test-alarm-to-discord.sh`, `deploy/prod/test-scripts.sh`)다. Grype 예외 목록(`.grype.yaml`) 형식도 본다(8장). PR 본문 검사는 본문을 고칠 때도 다시 돌아야 해서 Convention 워크플로에 있다.
- `develop` 이미지를 올리면 `deploy-dev` 잡이 개발 서버에 반영하고 상태 확인(`/actuator/health`)이 UP인지 본다. 접속 정보와 서버에서 실행하는 명령은 [deployment.md](deployment.md) 7절에 있다.
- `production` 푸시는 테스트를 돌리지 않는다. `release-image` 잡이 머지 커밋의 트리가 `main` 커밋(두 번째 부모)과 같고, 그 커밋이 `main`에 있고, 그 커밋의 `main` CI가 성공했는지 확인한다. 같은 트리를 `main`에서 이미 전체 테스트했기 때문이다. 확인이 끝나면 이미지를 직접 빌드하고, `deploy-prod` 잡이 운영 서버에 반영한다.
- `production` 이미지는 `main` 이미지나 `fp-` 이미지를 다시 쓰지 않는다. GHCR 태그는 어느 브랜치의 워크플로든 붙이거나 옮길 수 있어서, 태그로 찾은 이미지는 브랜치에서 미리 올린 것일 수 있다. 개발 서버는 이 위험을 받아들이고 지문 재사용을 유지한다. 흐름과 권한, 되돌리기는 [deployment.md](deployment.md) 7절 "운영 배포"에 있다.
- PR이 열린 기능 브랜치에 푸시하면 선택 실행(푸시)과 전체 실행(PR)이 함께 돈다. 선택 실행은 빠른 확인, 전체 실행은 머지 관문이다.
- 같은 PR이나 기능 브랜치에 새로 푸시하면 진행 중인 이전 실행을 취소한다. `main`·`develop`·`production` 푸시는 취소하지 않고 앞 실행이 끝나기를 기다린다. 이미지를 올리거나 서버에 반영하는 도중에 끊기지 않게 하기 위해서다. 기다리는 실행이 여럿이면 GitHub이 가장 최신 것 하나만 남기고 나머지를 취소한다.
  - `main`·`develop` 실행을 다시 돌릴 때는 그 브랜치의 최신 실행을 고른다. 옛 실행을 다시 돌리면 브랜치 태그가 옛 커밋의 이미지로 돌아간다. `production`은 옛 실행을 다시 돌리면 "`production` 끝 커밋이 아니다"로 빌드 전에 실패해 태그도 배포도 바뀌지 않는다.

## 2. 영향받는 테스트 고르기

바뀐 파일이 속한 모듈과, 그 모듈에 의존하는 모듈의 테스트를 모두 돌린다. 나머지 모듈의 테스트는 돌리지 않는다. 구조 테스트는 항상 돌린다.

**순서** (`scripts/ci/select-tests.sh`. 모듈과 모듈 간 의존은 루트 `build.gradle.kts`의 `ciModules` 태스크가 출력한다)

1. 비교 기준(base)을 정한다. 기능 브랜치는 `main`과의 공통 조상, `develop`은 CI가 마지막으로 성공한 `develop` 커밋이다. 직전 푸시를 기준으로 하면, 실패했거나 취소된 실행의 변경이 다시 테스트되지 않은 채 이미지로 나간다.
2. base와 현재 커밋 사이에 바뀐 파일 목록을 만든다. 이름이 바뀐 파일은 옛 경로와 새 경로를 모두 넣는다.
3. 파일마다 아래 표로 분류한다. 모듈 안의 파일은 디렉터리가 가장 깊게 맞는 모듈의 변경으로 본다.
4. 바뀐 모듈과, Gradle 프로젝트 의존을 따라 그 모듈에 닿는 모듈을 고른다. 의존은 설정 종류(`implementation`, `runtimeOnly`, `testFixtures(project(..))` 등)를 구분하지 않는다.
5. 실행할 Gradle 태스크를 정한다. 모든 모듈의 포맷 검사(`ktlintCheck`), 고른 모듈의 `check`(테스트 전부), 구조 테스트가 있는데 고르지 않은 모듈의 `test --tests *ArchitectureTest`다. 예: `infra`가 바뀌면 `./gradlew ktlintCheck :infra:check :api:check`, 문서만 바뀌면 `./gradlew ktlintCheck :api:test --tests *ArchitectureTest`.

고른 모듈과 이유는 실행 요약(Summary)에 표로 남는다.

| 바뀐 파일 | 돌리는 테스트 |
| --- | --- |
| `scripts/check-docs.sh`, `scripts/test-check-docs.sh`, `scripts/claude/**` | Gradle 테스트 없음. `docs` 잡이 항상 테스트한다 |
| 루트 빌드 파일, `gradle/**`, `gradle.properties`, `gradlew*`, `.github/workflows/**`, `scripts/ci/**` | 전체 |
| 모듈 안의 파일 (코드, 테스트, 리소스, 마이그레이션, 모듈의 `build.gradle.kts`, `.md`를 포함한 모든 파일) | 그 모듈과 그 모듈에 의존하는 모듈 |
| 모듈 밖의 `*.md`, `docs/**`, `.claude/**`, `.github/ISSUE_TEMPLATE/**`, `compose.yaml`, `.env.example`, `Dockerfile`, `.dockerignore`, `.editorconfig`, `.gitignore`, `.gitattributes`, `scripts/git-hooks/**`, `scripts/check-convention.sh`, `scripts/test-check-convention.sh`, `scripts/llm-eval/**`, `terraform/**` | 없음 |
| 그 밖에 모듈 밖의 파일 | 전체 |

지금 모듈 의존은 `core ← infra, worker ← api`다. 그래서 `core`가 바뀌면 모든 모듈, `infra`·`worker`가 바뀌면 그 모듈과 `api`, `api`가 바뀌면 `api`만 돈다.

- 구조 테스트는 항상 돌린다. 테스트 디렉터리에서 이름이 `ArchitectureTest.kt`로 끝나는 파일을 찾아 그 모듈에서 돌린다. 하나도 없으면 전체를 돌린다.
- 포맷 검사(`ktlintCheck`)는 모든 모듈에 돌린다.
- base를 정하지 못하거나(`develop`에서 성공한 실행이 없거나 force push로 이력이 이어지지 않음, `main`과 공통 조상이 없음 등) 바뀐 파일 목록이나 모듈 목록을 만들지 못하면 전체를 돌린다. 그 밖에 스크립트가 오류로 멈추면 테스트 단계가 실패한다.
- 규칙에 없는 파일은 판단하지 않고 전체를 돌린다. 분류가 틀려도 더 많이 돌리는 쪽으로만 틀린다.

**놓칠 수 있는 경우**: 테스트에 영향이 없다고 분류한 파일(위 표의 "없음")을 테스트가 읽으면 놓친다. 예를 들어 테스트가 `docs/`의 파일을 읽는 경우다. 이런 테스트는 `main`으로 가는 PR의 전체 실행에서 잡힌다. 모듈 안의 변경은 Spring DI나 리플렉션으로만 이어진 연결도 모듈 테스트 전체를 돌리므로 놓치지 않는다.

## 3. 테스트 선택 방식을 고른 이유

**고른 것**: Gradle 모듈 의존 그래프로 영향받는 모듈을 고르고, `main`으로 가는 단계에서 전체를 돌린다. Google TAP(빌드 그래프의 영향받는 타깃), AndroidX와 Dropbox의 AffectedModuleDetector가 쓰는 방식이다.

- 장점: 빌드 도구가 가진 의존 정보만 쓰므로 규칙이 작고, Spring DI·슬라이스 테스트의 스캔·리플렉션처럼 코드 참조로 안 보이는 연결을 따로 다루지 않아도 된다. Spring Boot 버전이 바뀌어도 고칠 것이 없다.
- 단점: 덜 걸러낸다. 지금 구조에서는 `core`가 바뀌면 모든 모듈의 테스트가 돈다. 모듈이 기능 단위로 나뉘면 걸러지는 양이 늘어난다.

| 대안 | 고르지 않은 이유 |
| --- | --- |
| 클래스 단위 정적 분석 (바뀐 클래스에 참조로 닿는 테스트만) | 더 촘촘하지만, Spring이 실행할 때 잇는 연결(인터페이스 → 구현 빈, `@SpringBootTest`, 슬라이스 테스트의 스캔, `@Bean` 메서드)을 따로 모델링해야 하고 그래도 놓치는 경우가 남는다. 직접 관리할 코드가 크고, Spring 테스트 어노테이션의 패키지가 버전마다 바뀌면 따라가야 한다 |
| 메서드 단위 정적 분석 | 클래스 단위의 문제에 더해 인터페이스 호출 해석과 Kotlin이 만드는 메서드 처리가 크다 |
| 테스트별 커버리지(JaCoCo) 매핑 | 전에 실행되지 않은 줄이 바뀌면 아무 테스트도 고르지 못한다. 매핑을 계속 갱신해야 하고, `main`마다 계측한 전체 실행이 필요하다 |
| 머신러닝 예측 (Develocity Predictive Test Selection 등) | 유료이고, 테스트가 매우 많은 조직에서 효과가 난다 |
| 매번 전체 실행 | 테스트가 늘수록 모든 푸시가 느려진다 |

## 4. 이미지

| 항목 | 내용 |
| --- | --- |
| 위치 | `ghcr.io/depromeet/checkout-server` |
| 내용 | `api` 실행 jar 하나. `api`가 의존하는 `core`·`infra`·`worker` 모듈이 함께 들어간다 |
| 태그 | `fp-<지문>`(jar, `Dockerfile`, `.dockerignore` 내용), `<브랜치>-<UTC 시각>-<커밋 7자리>`(브랜치 이력, 예: `develop-20261120-153000-abc1234`), `develop`·`main`·`production`(각 브랜치의 최신). `production` 이미지는 `production` 푸시에서 따로 빌드하고 `fp-` 태그를 붙이지 않는다 |
| 권한 | `GITHUB_TOKEN` + `packages: write`, 취약점 검사 결과를 Security 탭(Code scanning)에 올리는 `security-events: write`. 따로 넣는 비밀값은 없다 |
| 취약점 검사 | 새로 빌드한 이미지를 올리기 전에 Grype로 검사한다. 기준과 매일 검사는 8장 |

**새 이미지를 만드는 조건**: `develop`·`main`은 지문이 처음 보는 값일 때만 만든다. `production`은 매번 만든다(1장).

- 지문은 실행 jar(`./gradlew :api:bootJar`)와 `Dockerfile`·`.dockerignore`의 `sha256`을 합친 값이다. 같은 코드로 다시 빌드하면 jar가 바이트 단위로 같다(Gradle의 재현 가능한 아카이브 설정).
- `fp-<지문>` 태그가 이미 있으면 빌드하지 않고, 브랜치 태그와 이력 태그만 그 이미지로 옮긴다. 이미지 라벨 `org.opencontainers.image.revision`은 처음 빌드한 커밋으로 남는다. 어느 커밋에 배포됐는지는 이력 태그로 본다.
- 빌드 증명(provenance)은 첨부하지 않는다. 첨부하면 이미지 하나가 레지스트리에 여러 조각으로 저장돼 정리가 복잡해진다.
- 실행 jar에 빌드 시각이 들어가면(`springBoot { buildInfo() }`의 `build-info.properties` 등) 커밋마다 지문이 달라져 새 이미지가 생긴다. 넣으려면 지문 계산에서 그 항목을 빼야 한다.
- `develop`·`main`에서 코드와 `Dockerfile`·`.dockerignore`가 그대로인 커밋(문서, 워크플로만 바뀜 등)은 지문이 같아 새 이미지를 만들지 않는다. 브랜치 태그와 이력 태그를 이미 있는 이미지로 옮긴다.
- 주석이나 포맷만 바꿨어도 줄 수가 달라져 뒤쪽 코드의 줄 번호가 밀리면 클래스 파일이 달라져 새 이미지가 생긴다. 한 줄 안에서 주석만 고치면 클래스 파일은 그대로다. 줄 번호를 지우고 비교(정규화)하면 막을 수 있지만 하지 않는다.
  - 지우지 말아야 할 정보를 지우면 동작이 바뀐 코드도 지문이 같아 배포가 조용히 빠진다. 정규화하지 않으면 틀려도 이미지가 한 번 더 생기는 쪽으로만 틀린다.
  - 새로 빌드하지 않은 이미지는 옛 커밋의 줄 번호를 가져서 운영 로그의 줄 번호가 최신 소스와 어긋난다.
  - 클래스 파일을 읽는 라이브러리(ASM)를 JDK를 올릴 때마다 함께 올려야 한다.

**보관**: `develop`·`main` 이미지를 올린 뒤 같은 잡에서 오래된 이미지를 정리한다(`scripts/ci/cleanup-images.sh`). `release-image` 잡에는 정리 단계가 없다. 푸시마다 이미지가 쌓이므로, 올릴 때마다 오래된 것을 밀어내 브랜치별 개수를 일정하게 둔다.

지금 정리 단계는 `ci.yml`에서 `DRY_RUN: "true"`라 지울 목록만 실행 요약(Summary)에 남기고 아무것도 지우지 않는다. 켜려면 이 값을 `"false"`로 바꾼다. 아래는 켰을 때의 규칙이다.

- 브랜치(`main`, `develop`)마다 이력 태그를 최신순으로 훑어 서로 다른 이미지 5개를 남긴다. 태그만 옮긴 푸시로 한 이미지에 이력 태그가 여러 개 붙어 있으면 1개로 센다.
- `production` 태그나 `production` 이력 태그가 하나라도 붙은 이미지는 개수와 관계없이 지우지 않는다. 운영 되돌리기에 쓴다. 개수로 자르면 다시 돌린 빌드나 실패한 배포가 늘 때 마지막으로 성공한 운영 이미지가 밀려날 수 있다. 릴리스마다 하나라 많이 쌓이지 않는다.
- 지금 `main`·`develop` 태그가 붙은 이미지와, 브랜치 중 한쪽에라도 남는 이미지는 지우지 않는다. 나머지 버전(태그 없는 버전 포함)을 지운다.
- 이미지가 만들어진 시각이 아니라 이력 태그로 순서를 정한다. `develop`에서 만든 이미지를 `main`이 태그만 옮겨 받으면, `main`에서는 최신이어도 만들어진 시각은 오래됐기 때문이다.
- 지운 버전은 30일 안에 GHCR 패키지 설정에서 복구할 수 있다.
- `main`과 `develop`의 이미지 잡은 서로 기다리지 않아, 한쪽이 정리하는 동안 다른 쪽이 같은 이미지에 태그를 옮길 수 있다.
  - 정리는 지우기 직전에 버전을 다시 읽어, 목록을 읽은 뒤 태그가 바뀐 버전은 지우지 않는다. 다시 읽은 직후와 지우는 사이의 짧은 틈은 남는다.
  - 정리가 먼저 지운 이미지로 태그를 옮기려 하면 그 잡이 실패한다. 다시 실행하면 이미지를 새로 빌드한다.
  - 두 잡을 같은 concurrency 그룹으로 묶지 않는다. GitHub은 그룹마다 대기 실행을 하나만 두어, 기다리던 `main` 이미지 잡이 뒤에 온 실행에 밀려 취소될 수 있다.

**develop과 main 이미지를 따로 두는 이유**: "한 번 빌드해 여러 환경에 승격"은 같은 커밋이 개발에서 운영으로 넘어갈 때의 원칙이다. 이 레포는 `develop`을 `main`으로 머지하지 않고, 기능 브랜치가 각각 들어간다([conventions.md](conventions.md)). 두 브랜치의 코드가 다르므로 이미지도 다르다. 지문이 같으면 같은 이미지를 쓴다. `main` → `production`은 같은 코드가 넘어가지만 승격하지 않고 다시 빌드한다. 승격하려면 태그로 `main` 이미지를 찾아야 하는데, 태그는 어느 브랜치에서나 옮길 수 있기 때문이다(1장).

서버에서 쓰는 방법은 [deployment.md](deployment.md)에 있다.

## 5. 문서 정합성 검사 (Codex)

`main`·`develop` 대상 PR과 `develop` 푸시에서 Codex가 변경(`git diff`)을 문서와 비교해 어긋난 곳을 찾는다(`.github/workflows/doc-review.yml`). 링크·이슈 번호처럼 기계적으로 볼 수 있는 것은 문서 검사(`scripts/check-docs.sh`)가 하고, 이 검사는 문장이 실제 동작과 맞는지처럼 읽고 판단해야 하는 것을 본다.

대조하는 문서는 두 가지다.

- 서버 문서: `CLAUDE.md`, `.claude/rules/`, `docs/` (`docs/plan/` 제외)
- spec 레포(`depromeet/checkout-spec`) main의 `PRD.md`와 `be/*.md`. 기능의 원본은 PRD이고 웹 파트는 `be/` 스펙을 보고 구현한다. 서버 문서만 보면 코드가 둘과 어긋나도 잡지 못한다.

지적하는 것은 아래와 같다. 지시문은 `.github/codex/doc-review.md`, 결과 형식은 `.github/codex/doc-review.schema.json`이다.

- 서버 문서: 변경 때문에 문서 문장이 틀린 말이 된 곳, 변경이 문서의 규칙을 어긴 곳, 문서가 같이 적으라고 정한 것을 빠뜨린 곳
- PRD: 변경이 만든 동작이 확정인 요구사항 줄과 다르면 "어긋남", `결정 필요` 줄이나 5절 범위 밖을 구현했으면 "확인 필요". CLAUDE.md는 확정인 줄만 구현하라고 정하는데, 어겨도 알려 주는 장치가 없어서 둔다.
- `be/`: 경로, 메서드, 요청 · 응답 필드, 상태 코드, 에러 코드가 스펙과 다르면 "어긋남", 구현이 끝나 스펙의 상태 표기를 바꿔야 하면 "확인 필요"
- 아직 구현하지 않은 부분과, 변경이 건드리지 않은 곳끼리의 어긋남(PRD와 `be/`만 서로 다른 것 등)은 지적하지 않는다. 스토리 하나가 요구사항 줄의 일부만 구현하는 일이 흔하기 때문이다.

**언제 도는가**

| 때 | 동작 |
| --- | --- |
| PR이 열리거나 draft에서 ready로 바뀔 때 | 자동 검사. PR마다 한 번이다. 이미 검사 댓글이 있으면 건너뛴다. draft는 건너뛴다. PR에 푸시해도 다시 돌지 않는다 |
| 쓰기 권한이 있는 사람이 PR에 `/doc-review` 댓글을 쓸 때 | 다시 검사. 이 PR의 이전 검사 댓글에서 지적한 것은 고쳐졌든 아니든 빼고, 새 어긋남만 찾는다 |
| `develop`에 푸시할 때 | 푸시마다 검사. 결과는 실행 요약에만 남긴다 |

- PR 검사를 푸시마다 돌리지 않는 이유: 다시 검사에서 이전 지적을 빼려면 이전 지적이 댓글로 남아 있어야 해서 검사마다 댓글을 하나씩 단다. 푸시마다 돌면 댓글이 쌓이고 Codex 사용량이 는다. Claude 리뷰(6장)와 같은 방식이다.
- 이전 지적을 빼므로 고치지 않은 이전 지적은 다시 알리지 않는다. 이전 댓글에서 확인한다. 이전 지적을 고치다 새로 생긴 어긋남은 새 지적으로 적는다.
- `/doc-review` 댓글로 도는 검사는 기본 브랜치(`main`)의 워크플로 파일로 돈다(`issue_comment`). 워크플로를 고친 내용은 머지한 뒤에 적용된다.
- 댓글로 도는 검사는 PR의 검사 목록에 뜨지 않는다. 결과는 PR 댓글과 Actions의 `Doc review` 실행 요약에 남는다.

결과와 실행 방식

- 지적마다 문서 쪽과 코드 쪽 줄을 인용한다. 틀린 게 분명하면 "어긋남", 확실하지 않으면 "확인 필요"로 남긴다. PRD 지적은 요구사항 ID가 든 줄을 인용한다.
- 결과는 출처(서버 문서 · API 스펙 · PRD)별로 나누고 출처마다 고칠 곳을 적는다. 서버 문서는 같은 PR에서 고치고, `be/`는 코드를 맞추거나 spec 레포에 스펙 수정 PR을 올리고, PRD는 코드를 맞추거나 PRD의 열린 질문(OQ)으로 올린다.
- 실행마다 spec 레포 main을 `.spec/`에 받아 대조하고, 받은 커밋을 결과 머리에 적는다. spec 쪽 지적은 그 커밋의 해당 줄로 링크한다. 받지 못하면 spec 쪽만 "검사 못 함"으로 남기고 서버 문서는 대조한다. 받은 파일은 실행 머신에만 있고 레포에 들어가지 않는다(`.gitignore`).
- PR이면 검사를 시작할 때 GitHub API로 읽은 PR head 커밋을 받아 그 PR의 base부터 비교한다. 댓글 이벤트에는 PR 정보가 없고, `refs/pull/N/head`는 그사이 바뀔 수 있기 때문이다. `develop` 푸시면 직전 푸시부터 비교한다. 새 브랜치이거나 강제 푸시로 직전 커밋이 조상이 아니면 `main`과 갈라진 곳부터 비교한다. `develop`은 PR 없이 머지해 푸시하므로([conventions.md](conventions.md)) 푸시에서도 돈다.
- 결과는 실행 요약에 남기고, PR이면 PR 댓글로도 남긴다. 검사 한 번에 댓글 하나이고 이전 댓글은 고치지 않는다. 다시 검사 댓글은 제목에 "다시"를 붙이고, 새 지적이 없으면 "새 어긋남 없음"으로 적는다.
- 같은 PR의 검사는 하나씩 돈다. 앞 검사를 취소하지 않는다. `/doc-review`가 아닌 댓글은 PR 검사와 묶지 않는다. `develop` 푸시는 푸시마다 비교 범위가 달라 푸시마다 따로 돈다.
- 검사하지 않고 끝나는 경우(포크 PR, draft, 이미 검사함, `skip-ai-review` 라벨, 댓글 쓴 사람에게 쓰기 권한이 없음, 열려 있지 않거나 `main`·`develop` 대상이 아닌 PR)에는 댓글을 달지 않고 실행 요약에만 이유를 남긴다. 대상 PR을 확인하는 GitHub API 호출이 실패해도 검사하지 않는다.
- 머지를 막지 않는다. 결과 단계의 `BLOCKING`이 `"false"`다. `"true"`로 바꾸면 어긋남이 있을 때 `review` 잡이 실패하고, 브랜치 보호의 필수 검사에 `review`를 더하면 머지를 막는다.
- Codex는 읽기 권한만 가진 `review` 잡에서 읽기 전용 샌드박스로 돈다. 댓글은 다른 잡(`comment`)이 쓴다. diff, 문서, spec 문서에 든 지시문으로 Codex를 조종하려 해도 파일을 고치거나 토큰을 쓸 수 없게 하기 위해서다.
- 외부 포크 PR에는 시크릿이 넘어오지 않아 돌지 않는다.
- PR에 `skip-ai-review` 라벨이 있으면 자동 검사를 건너뛴다(아래 "AI 검사 건너뛰기"). `/doc-review` 댓글로 직접 요청한 검사와 `develop` 푸시는 라벨과 상관없이 돈다.

**인증**: API 키 대신 Codex 구독 로그인 파일(`auth.json`)을 레포 시크릿 `CODEX_AUTH_JSON`에 둔다. API 키는 사용량만큼 따로 비용이 든다.

- 로그인은 평소 쓰는 로그인과 따로 한다. 같은 로그인을 쓰면 PC의 Codex가 토큰을 갱신할 때 시크릿의 토큰이 무효가 될 수 있다.
  ```bash
  mkdir -p ~/.codex-ci
  printf 'cli_auth_credentials_store = "file"\n' > ~/.codex-ci/config.toml
  CODEX_HOME=~/.codex-ci codex login
  jq -c . ~/.codex-ci/auth.json | gh secret set CODEX_AUTH_JSON -R depromeet/checkout-server
  ```
- 시크릿은 한 줄로 줄여 넣는다(`jq -c`). 여러 줄이면 GitHub이 로그에서 줄마다 가려 `{`, `}` 같은 짧은 줄까지 `***`로 바뀐다.
- Codex는 로그인이 약 8일 지나면 토큰을 갱신하는데, CI는 갱신된 토큰을 시크릿에 다시 쓸 수 없다. 그래서 매주 위 명령으로 다시 로그인해 시크릿을 바꾼다. 같은 워크플로의 `auth-age` 잡이 매일 한 번 마지막 로그인 시각을 보고, 6일이 지났으면 실패로 표시한다.
- 시크릿이 없거나 로그인이 만료돼 Codex가 돌지 못하면 "검사 못 함"을 남기고 통과한다. 시크릿 갱신을 놓쳐도 머지가 막히지 않는다.
- OpenAI는 구독 로그인 파일을 공개 레포의 CI에 쓰지 말라고 안내한다. 레포에 쓰기 권한이 있는 사람은 브랜치에서 워크플로를 고쳐 시크릿을 꺼낼 수 있다. 쓰기 권한이 팀원에게만 있어 받아들였다.

## 6. Claude 리뷰

`main`·`develop` 대상 PR을 Claude가 적대적으로 리뷰해 PR 댓글로 남긴다(`.github/workflows/claude-review.yml`). 변경이 맞다고 가정하지 않고, 틀린 입력·순서·상태를 만들어 바뀐 코드가 깨지는 경우를 찾는다. 문서와 코드가 어긋나는 것은 5장의 검사가 보므로 지적하지 않는다.

**언제 도는가**

| 때 | 동작 |
| --- | --- |
| PR이 열리거나 draft에서 ready로 바뀔 때 | 자동 리뷰. PR마다 한 번이다. 이미 리뷰 댓글이 있으면 건너뛴다. draft는 건너뛴다 |
| 쓰기 권한이 있는 사람이 PR에 `/claude-review` 댓글을 쓸 때 | 다시 리뷰. 이전 리뷰에서 지적한 것은 고쳐졌든 아니든 빼고, 새로 생긴 문제만 찾는다 |

- 외부 포크 PR은 리뷰하지 않는다.
- PR에 `skip-ai-review` 라벨이 있으면 자동 리뷰를 건너뛴다(아래 "AI 검사 건너뛰기"). `/claude-review` 댓글로 직접 요청한 리뷰는 라벨이 있어도 돈다.
- 같은 PR의 리뷰는 하나씩 돈다. 앞 리뷰를 취소하지 않는다. 취소해도 이미 쓴 토큰 비용은 돌아오지 않는다.
- 머지를 막지 않는다. 필수 검사가 아니다.

**결과**

- 리뷰를 시작하면 "리뷰 중" 댓글(실행 링크)을 바로 달고, 끝나면 그 댓글을 결과로 고쳐 쓴다. high effort 리뷰는 몇 분 걸려, 그동안 요청이 받아들여졌는지 보이게 하기 위해서다. "리뷰 중" 댓글을 달 때는 리뷰할 커밋을 아직 받지 않아 커밋 번호를 적지 않는다.
- 리뷰하는 커밋은 리뷰 잡이 PR을 받은 때의 마지막 커밋이다. 리뷰는 항상 PR 전체(PR 대상 브랜치(`main` 또는 `develop`)와 갈라진 곳부터 그 커밋까지)를 보므로, 앞 커밋의 변경도 함께 본다.
- 리뷰하는 동안 PR에 커밋이 들어오면 결과를 올리지 않고, 최신 커밋으로 처음부터 한 번 더 리뷰해 그 결과만 올린다. 중간 결과로 댓글이 두 번 바뀌거나, 사람이 이미 지난 커밋의 결과를 보지 않게 하기 위해서다. 더 리뷰하는 것은 한 번까지다. 푸시가 이어질 때 비용이 끝없이 늘지 않게 하기 위해서다. 그 리뷰 중에도 커밋이 들어오면 결과 댓글에 빠진 커밋을 적고, 포함하려면 `/claude-review` 댓글로 다시 리뷰받는다. 다시 리뷰가 실패하면(토큰, 거절, 시간 초과, 취소 등) 첫 결과도 올리지 않고 "리뷰하지 못했습니다"로 남긴다. 지난 커밋의 결과가 최신 커밋까지 본 것처럼 보이지 않게 하기 위해서다. 새 커밋을 확인하려고 PR의 마지막 커밋을 받아 오지 못하면 새 커밋이 없는 것으로 보고 그때까지의 결과를 올리고, 받아 오지 못했다는 것은 실행 로그에만 남긴다. 확인이 잠깐 실패했다고 끝난 리뷰를 버리지 않기 위해서다.
- 결과를 올린 뒤에 들어온 커밋은 그 댓글을 고치지 않는다. `/claude-review`로 다시 리뷰받으면 새 댓글로 남는다.
- 리뷰 한 번에 댓글 하나다. 이전 리뷰 댓글은 고치지 않는다. 다시 리뷰의 댓글은 새 문제만 담으므로, 아직 고치지 않은 이전 지적은 이전 댓글에 남아 있어야 한다.
- 지적은 반드시 수정(머지 전에 고칠 것), 권장(고치면 좋은 것), 확인 필요(이 PR만으로 판단할 수 없는 것) 순서로 나눈다.
- 댓글은 위에서부터 훑어 읽게 짠다.

  | 순서 | 내용 |
  | --- | --- |
  | 리뷰한 커밋 | 이 댓글이 어느 커밋까지 봤는지. 리뷰 중에 들어와 빠진 커밋이 있으면 그 커밋과 다시 리뷰받는 법 |
  | 요약 | 이 PR이 하는 일 한 줄, 가장 큰 위험 최대 3줄 |
  | 지적 목록 표 | 등급·번호, 문제, 언제 겪는지, 위치 |
  | 등급별 절 | 지적마다 언제 → 무슨 일 → 어디서(해당 코드를 펼쳐 보임) → 이 코드가 하는 일 → 왜 문제인지 → 어긴 규칙(있으면) → 깨지는 과정 → 고치기 |
  | 맨 아래 작은 글씨 | diff만 본 파일, 모델, 토큰 수 |
- 지적이 1~2개면 본문을 펼쳐 두고, 3개 이상이면 접어 둔다. 표로 전체를 먼저 훑게 하기 위해서다.
- 깨지는 과정이 3단계 이상이면 흐름 표로 보이고 단계마다 코드 위치를 붙인다. 원인이 되는 줄은 ⚠️로 표시한다. 여러 파일을 거쳐 생기는 문제에서 어느 줄에서 어긋나는지 보이게 하기 위해서다. 2단계 이하면 번호 목록이다.
- 위치 글자는 파일 이름과 줄만 보이고, 링크는 리뷰한 커밋의 전체 경로로 건다.
- 결과 형식(`.github/claude/review.schema.json`)은 칸마다 한 문장, 목록 칸은 항목 하나에 한 문장이다. "짧게 쓰라"는 지시만으로는 모델이 긴 문단을 써서, 형식으로 나눠 받고 배치는 댓글 스크립트가 정한다.
- 같은 지적을 되풀이하지 않는다. 원인이 같은 지적은 하나로 묶는다. 다시 리뷰할 때는 이 PR의 이전 리뷰 댓글을 모두 함께 보내, 거기서 지적한 문제는 고쳐졌든 아니든 빼고 새 문제만 적게 한다. 이전 지적을 고치면서 새로 생긴 문제는 새 문제로 본다.
- 의미 있는 문제가 없으면 없다고 적는다. 다시 리뷰에서 새 문제가 없으면 그렇게 적는다.
- 리뷰하지 못하면(인증 실패, diff가 80만 자를 넘음, 거절 등) "리뷰 중" 댓글을 그 이유로 고쳐 쓴다. 리뷰 잡이 실패하거나 취소돼 결과가 없어도 "리뷰 중"으로 남기지 않고 실패 안내로 바꾼다. 다시 리뷰는 `/claude-review` 댓글로 한다.
- 댓글을 남기지 않고 끝나는 경우: 리뷰 대상이 아닐 때(포크 PR, draft, 이미 리뷰함, `skip-ai-review` 라벨, 댓글 쓴 사람에게 쓰기 권한이 없음)와 대상 PR을 확인하는 GitHub API 호출이 실패할 때다. 이유는 Actions의 `Claude review` 실행 요약과 로그에만 남는다.
- 댓글이 PR 댓글 길이 한도(65536자)를 넘으면 본문 없이 지적 목록 표와 지적마다 제목·위치만 담아 달고, 전체 내용은 실행 요약에 둔다. 댓글에 실행 요약 주소를 적는다.
- 이 PR에서 지운 파일을 지적하면 리뷰한 커밋에 그 파일이 없으므로 링크 없이 전체 경로만 적는다.
- Claude가 쓴 글의 `@`는 사람을 호출하지 않게 바꿔 적는다. 리뷰 대상 PR에 든 글이 Claude의 답에 섞일 수 있기 때문이다.

**Claude에게 보내는 것**

| 무엇 | 어디서 |
| --- | --- |
| 리뷰 지시문 | `.github/claude/review.md`. 결과 형식은 `.github/claude/review.schema.json` |
| 레포 규칙 | `main`의 `CLAUDE.md`, `.claude/rules/*.md` |
| PR 제목·본문, 리뷰하는 커밋 번호, diff, 바뀐 파일의 내용(줄 번호를 붙임) | 제목·본문은 리뷰를 시작할 때 GitHub API로 읽은 것, 나머지는 리뷰하는 커밋. 지운 파일은 diff만 보낸다. 바이너리, 10만 자를 넘는 파일, 합쳐서 80만 자를 넘는 나머지 파일은 diff만 보내고 댓글에 그 파일을 적는다 |
| 이 PR의 이전 리뷰 댓글 전부 | 다시 리뷰할 때만 |

- 모델은 `claude-opus-5-5`, effort는 `high`다. 워크플로 맨 위의 `CLAUDE_MODEL`, `CLAUDE_EFFORT`에서 바꾼다. 안전 분류기가 거절하면 서버가 다른 모델로 다시 돌린다(server-side fallback). 실제로 답한 모델과 토큰 수는 댓글 맨 아래에 적는다.
- 요청 한 번에 답 한 번이다. Claude에게 도구를 주지 않는다.

**인증과 보안**

레포가 public이라 인증 정보가 새지 않는 것을 먼저 정했다.

- **저장한 키가 없다**: API 키 대신 Anthropic Workload Identity Federation(WIF)을 쓴다. 실행마다 GitHub OIDC 토큰을 받아 10분짜리 Anthropic 토큰으로 바꾼다. 레포·환경 시크릿에 Claude 인증 정보가 없다.
- **토큰은 `main`의 이 워크플로만 받는다**: Console의 federation rule이 GitHub 토큰의 claim을 이렇게 고정한다.

  | claim | 값 |
  | --- | --- |
  | `sub` | `repo:depromeet@18240792/checkout-server@1452686604:ref:refs/heads/main`. 이 레포의 토큰은 조직·레포 이름 뒤에 숫자 ID가 붙는다(GitHub 문서의 기본 형식 `repo:depromeet/checkout-server:...`과 다르다) |
  | `ref` | `refs/heads/main` |
  | `job_workflow_ref` | `depromeet/checkout-server/.github/workflows/claude-review.yml@refs/heads/main` |
  | `repository_id`, `repository_owner_id` | 레포·조직의 숫자 ID. 이름이 바뀌어도 그대로고, 같은 이름의 다른 레포가 생겨도 맞지 않는다 |
  | `event_name` | `workflow_run`, `issue_comment` 중 하나 (CEL 조건) |

- **리뷰는 PR 브랜치의 워크플로로 돌지 않는다**: `pull_request` 실행은 PR 브랜치의 워크플로 파일로 돌아 PR 작성자가 고칠 수 있다. 그래서 PR 이벤트는 신호만 남기고(`.github/workflows/claude-review-trigger.yml`, 권한 없음), 리뷰는 그 실행이 끝났을 때의 `workflow_run`과 댓글의 `issue_comment`로 돈다. 두 이벤트는 항상 기본 브랜치(`main`)의 워크플로로 돈다. `pull_request_target`을 쓰지 않는 이유는 PR이 향하는 브랜치의 워크플로로 돌기 때문이다. `develop`은 보호되지 않은 브랜치라, 그러면 `develop`에 푸시할 수 있는 사람이 워크플로를 고쳐 토큰을 얻을 수 있다.
- **PR 코드를 실행하지 않는다**: PR head는 `refs/pull/<번호>/head`를 git 객체로만 받는다. 리뷰가 끝난 뒤 새 커밋을 확인할 때도 같다(`scripts/ci/claude-review-head.sh`). 체크아웃하거나 빌드하지 않는다. 지시문, 규칙, 스크립트는 `main`의 것을 쓴다.
- **diff 속 지시문으로 인증 정보를 얻을 수 없다**: Claude에게 도구가 없어 명령을 실행하거나 환경을 읽지 못한다. 토큰은 SDK 메모리에만 있고 프롬프트에 들어가지 않는다.
- **리뷰 결과는 조작될 수 있다**: PR에 든 글(본문, 주석, 코드)이 Claude의 판단에 영향을 주는 것은 막지 못한다. 지시문은 PR에 든 글을 데이터로만 다루고 결과를 바꾸려는 지시문이 있으면 지적하게 하지만, 이것으로 보장되지는 않는다. 그래서 이 리뷰는 머지를 막지 않는 참고 의견이고, "문제 없음"이 사람 리뷰를 대신하지 않는다. 할 수 있는 최대 피해는 엉뚱한 댓글 하나다. 댓글의 `@`는 바꿔 적어 사람을 호출하지 못한다.
- **잡을 나눈다**: `target`(대상 확인, 읽기) → `start`("리뷰 중" 댓글, `pull-requests: write`만) → `review`(Claude 호출, `contents: read`와 `id-token: write`만) → `comment`(결과로 고쳐 씀, `pull-requests: write`만). Claude 토큰을 받는 잡은 댓글을 쓰지 못하고, 댓글을 쓰는 잡은 Claude 토큰을 받지 못한다.
- **비용 한도**: rule은 리뷰 전용 workspace 하나에만 묶이고, 그 workspace에 지출 한도를 건다.
- 남는 위험: `main`에 머지할 수 있는 사람은 워크플로를 바꿀 수 있다. `main`의 브랜치 규칙(PR과 검사 필수)으로 막는다.

**설정 (Anthropic Console, 조직 관리자)**

1. 리뷰 전용 workspace를 만들고 지출 한도를 건다.
2. Workload identity(`platform.claude.com/keys/workload-identity`) → Connect workload → GitHub Actions. issuer는 `https://token.actions.githubusercontent.com`, 서비스 계정은 리뷰 전용으로 새로 만들어 1번 workspace에 넣는다. rule은 위 표대로 고급 일치 옵션에 넣는다.
3. 나온 ID를 레포 Variables에 넣는다. 비밀값이 아니다. rule을 통과하지 못하면 ID를 알아도 쓸 수 없다.
   ```bash
   gh variable set ANTHROPIC_FEDERATION_RULE_ID -R depromeet/checkout-server -b "fdrl_..."
   gh variable set ANTHROPIC_ORGANIZATION_ID    -R depromeet/checkout-server -b "..."
   gh variable set ANTHROPIC_SERVICE_ACCOUNT_ID -R depromeet/checkout-server -b "svac_..."
   gh variable set ANTHROPIC_WORKSPACE_ID       -R depromeet/checkout-server -b "wrkspc_..."
   ```

- rule이 맞지 않아 인증이 실패하면 `review` 잡의 "OIDC 토큰" 단계 로그에서 실제 claim 값(서명 제외)을 보고 rule을 고친다. 실패 댓글은 `Token exchange failed (HTTP 401)`로 남는다.
- 워크플로 파일 이름이나 레포를 옮기면 rule의 `job_workflow_ref`·`sub`도 고친다.

**AI 검사 건너뛰기**

Claude 리뷰어나 CI 자체를 고치는 PR처럼 AI 검사가 의미 없는 PR에는 `skip-ai-review` 라벨을 붙인다. Dependabot PR에는 Dependabot이 붙인다(8장). 붙어 있으면 Claude 자동 리뷰(6장)와 Doc review 자동 검사(5장)가 그 PR에서 돌지 않고, 실행 요약에 이유를 남긴다.

- 라벨은 PR을 만들 때 붙인다. 둘 다 PR이 열릴 때 한 번 돌기 때문에, 열고 나서 붙이면 이미 시작한 검사를 막지 못한다.
- 라벨을 떼도 자동으로 다시 돌지 않는다. `/claude-review`, `/doc-review` 댓글로 요청한다. 댓글로 요청한 검사는 라벨이 있어도 돈다.
- 라벨은 이벤트 내용이 아니라 실행할 때 GitHub API로 읽는다. PR을 만들면서 붙인 라벨이 PR이 열린 이벤트에는 빠져 있을 수 있기 때문이다.
- 이미 단 Doc review 댓글은 지우지 않는다.

## 7. 검사를 추가할 자리

머지를 막는 새 검사는 `ci.yml`에 잡으로 추가하고 `ci-result`와 `image`의 `needs`에 더한다. `production` 푸시에서는 돌지 않게 한다(1장). 브랜치 보호 설정은 바꾸지 않아도 된다.

결과만 남기고 머지를 막지 않는 검사는 5장의 `Doc review`처럼 별도 워크플로로 두고 `needs`에 넣지 않는다. 검사가 실패하거나 느려도 이미지 빌드가 기다리지 않게 하기 위해서다.

## 8. 의존성 · 이미지 보안

라이브러리 · 이미지 버전은 Dependabot이 PR로 올리고, 서버 이미지는 Grype로 취약점을 검사한다. 무엇을 언제 보는지는 아래 표와 같다.

| 무엇 | 언제 | 어디서 | 결과 |
| --- | --- | --- | --- |
| 버전 업데이트 PR | 매주 월요일 09:00(서울). 나온 지 7일이 지난 버전만 | `.github/dependabot.yml` | 생태계마다 마이너 · 패치를 묶은 PR 하나, 메이저는 따로 |
| 보안 업데이트 PR | 취약점 알림이 생기면 바로 | 레포 설정 Dependabot security updates | 고친 버전으로 올리는 PR |
| 취약점 알림 | 알림 데이터가 갱신될 때 | GitHub Dependabot alerts(Security 탭) | 알림 |
| Gradle 의존성 제출 | `main` 푸시 | `.github/workflows/dependency-graph.yml` | 의존성 그래프에 간접 의존성까지 올라가 알림 대상이 된다 |
| 이미지 검사(빌드) | `develop` · `main`에서 새로 빌드할 때, `production` 릴리스 | `ci.yml`의 `image` · `release-image` 잡 | 걸리면 이미지를 올리지 않고 배포하지 않는다 |
| 이미지 검사(매일) | 매일 06:00(서울) | `.github/workflows/image-scan.yml` | 운영 이미지(`production` 태그)를 검사. 걸리면 실행만 실패한다 |
| 예외 목록 형식 | `main` 대상 PR, `production`을 뺀 모든 브랜치 푸시 | `ci.yml`의 `docs` 잡 | 형식이 틀리면 실패. `production`은 `main`에서 검사한 트리라 다시 보지 않는다 |
| 예외 목록 다시 볼 날 | 매일 06:00(서울) | `image-scan.yml` | 날짜가 지난 항목이 있으면 실행이 실패한다 |

**Dependabot 대상**

| 생태계 | 파일 | 빼는 것 |
| --- | --- | --- |
| Gradle | `gradle/libs.versions.toml` | — |
| GitHub Actions | `.github/workflows/*.yml` | — |
| Docker | `Dockerfile` 베이스 이미지 | `eclipse-temurin` 메이저(Java 버전은 LTS를 골라 사람이 올린다) |
| Docker Compose | `compose.yaml`, `deploy/compose.yaml`, `deploy/prod/compose.yaml` | `postgres` 메이저(데이터 디렉터리를 덤프 · 복원으로 옮겨야 한다) |
| Terraform | `terraform/bootstrap`, `terraform/prod/{account,server,app}`의 프로바이더와 `.terraform.lock.hcl` | — |
| pip | `scripts/llm-eval/requirements.txt` | — |

- 7일을 기다리는 이유: 배포 계정을 빼앗아 올린 악성 버전이나 바로 다음 패치가 나오는 고장 버전은 보통 며칠 안에 발견된다. 보안 업데이트 PR은 기다리지 않는다.
- 모든 Dependabot PR에 `skip-ai-review` 라벨이 붙어 Claude 리뷰(6장)와 Doc review(5장) 자동 검사가 돌지 않는다. 팀원이 바뀐 버전의 릴리스 노트를 보고 확인한다. 테스트(`ci-result`)는 사람 PR과 같이 돈다.
- Dependabot PR은 제목 · 브랜치 이름 형식을 바꿀 수 없어 `Convention` 검사에서 뺀다([conventions.md](conventions.md) 4절 "Dependabot PR").
- Terraform PR을 머지해도 apply 하지 않는다. apply는 사람이 한다([deployment.md](deployment.md)).
- Dependabot은 기본 브랜치(`main`)의 설정 파일만 읽는다. 설정을 바꾼 PR의 효과는 머지한 뒤에 나타난다.
- `Dockerfile`의 `eclipse-temurin:25-jre`, compose의 `postgres:16` · `caddy:2`처럼 큰 버전만 적은 태그는 같은 줄 안에서 올릴 버전이 없다. 그 안의 패치는 이미지를 새로 빌드하거나 받을 때 들어온다.

**BOM이 정하는 라이브러리**

Tomcat처럼 Spring Boot BOM이 버전을 정하는 라이브러리는 `libs.versions.toml`에 없어서 Dependabot이 직접 올리지 않는다. Spring Boot를 올리는 PR로 함께 올라간다. 취약점 알림은 의존성 제출 덕분에 온다.

Spring Boot 새 버전이 아직 고친 버전을 쓰지 않는데 Critical이 걸리면(이미지 검사 실패, 취약점 알림, 보안 업데이트 PR) 사람이 그 라이브러리만 덮어쓴다.

1. `libs.versions.toml`에 고친 버전을 적고, 루트 `build.gradle.kts`의 `bomOverrides`에 라이브러리와 이유(CVE)를 넣는다. 그러면 Gradle 제약(`constraints`)으로 "이 버전 이상"이 걸리고 이유가 `because`로 남는다. 이 레포는 BOM을 `platform(...)`으로 가져와 `tomcat.version` 같은 속성으로는 바뀌지 않는다.
2. 같은 줄(예: Tomcat 11.0.x) 안의 패치 버전만 올린다. 메이저 · 마이너를 넘으면 Spring Boot와 맞지 않을 수 있다.
3. Spring Boot가 덮어쓴 버전 이상을 쓰게 되면 `checkBomOverrides`(모든 모듈의 `check`에 포함)가 실패한다. 보통 Spring Boot를 올리는 Dependabot PR에서 실패하고, 그 PR에서 toml 줄, `bomOverrides` 항목, `dependabot.yml`의 `ignore`를 지운다.

덮어쓴 라이브러리는 `dependabot.yml`의 `ignore`에 `update-types` 세 가지로 넣어 Dependabot 버전 업데이트 PR을 열지 않게 한다(설정 파일 주석에 예가 있다). 열면 덮어쓴 버전이 Spring Boot보다 계속 앞서가 3번이 오지 않는다. `update-types`로 막으면 버전 업데이트만 꺼지고 보안 알림과 보안 업데이트 PR은 그대로 온다. 패키지를 통째로 막으면 보안 업데이트 PR까지 막힌다.

지금 덮어쓰는 라이브러리는 없다.

**이미지 검사 기준**

- 도구는 Grype(`anchore/scan-action`, 커밋 SHA로 고정)다. OS 패키지와 실행 jar 안의 Java 라이브러리를 본다. Trivy는 2026년 3월 GitHub Action 태그가 덮어써져 CI 비밀값을 빼 가는 공격이 있어 고르지 않았다.
- **고친 버전이 있는** 취약점만 본다(`only-fixed`). 고친 버전이 없는 취약점은 우리가 할 일이 없어 배포만 막는다.
- **Critical**이면 실패한다. High 이하는 실행 요약과 Security 탭(Code scanning)에만 남긴다. High까지 막으면 베이스 이미지 패치를 기다리느라 자주 막혀 예외 목록이 늘어난다.
- 빌드 검사에서 실행 요약과 Security 탭에 결과를 올리는 단계는 실패해도 이미지 푸시 · 배포를 막지 않는다. 결과를 보여 주기만 하는 단계이고, 막는 일은 검사 단계가 한다.
- 빌드 검사는 새로 빌드하는 이미지만 본다. `develop` · `main`에서 지문이 같아 태그만 옮기는 이미지는 처음 빌드할 때 검사했다. 그 뒤 알려진 취약점은 매일 검사가 운영 이미지에서 찾는다.
- `develop` · `main`은 지문이 같으면 이미지를 다시 쓰므로 베이스 이미지의 OS 패치가 jar가 바뀔 때까지 들어오지 않는다. `production`은 릴리스마다 새로 빌드해 그때의 베이스 이미지를 받는다(4장).
- 매일 검사가 실패해도 배포 중인 서버는 그대로다. 실패 알림은 GitHub이 워크플로 실패 메일로 보낸다. 고치는 방법은 Critical을 고친 버전으로 올리는 PR(위 "BOM이 정하는 라이브러리" 포함)이나, 다음 릴리스로 베이스 이미지를 새로 받는 것이다.
- public 레포는 60일 동안 활동(커밋 등)이 없으면 예약 실행이 꺼진다. 꺼지면 Actions의 `Image scan`에서 다시 켠다.

**예외 목록(`.grype.yaml`)**

잘못 잡혔거나 우리 이미지에서 쓰지 않는 경로라서 빼야 하는 취약점만 적는다. 고칠 수 있으면 빼지 않고 고친다.

- 항목마다 `vulnerability`(취약점 하나)와 `reason`("왜 빼는지. 다시 볼 날: YYYY-MM-DD")을 적는다. 패키지 전체를 빼지 않는다.
- 형식은 `docs` 잡이 PR마다 본다(`scripts/ci/check-grype-ignore.sh`). 다시 볼 날이 지났는지는 매일 검사가 본다. PR마다 보면 날짜가 지났을 때 관계없는 PR이 모두 막히기 때문이다.
- 다시 볼 날이 지나면 고쳐졌는지 확인해 지우거나, 다시 확인한 뒤 날짜를 미룬다.
