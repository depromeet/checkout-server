# E1-6 운영 배포 CI/CD

이슈: #158 · 에픽: E1 인프라 · 담당: 승환 · 명세: —

## 세부 작업

- [ ] 레포 설정 (사람) (머지 커밋·`production` 규칙)
  - [ ] 레포 설정에서 머지 커밋 허용. `main` 규칙(squash만)은 그대로
  - [ ] `production` 브랜치 만들기(main에서), 규칙: PR 필수, 필수 검사 `convention`, 직접 푸시·삭제 금지. 브랜치를 만드는 푸시도 곧바로 배포되므로 서버 전환 준비(apply, Environment, `install.sh`, 지금 digest 적기)가 끝난 뒤에 만든다
- [x] `convention` 검사가 `production` 대상 PR을 처리 (`convention`)
  - [x] 테스트 먼저: `scripts/test-check-convention.sh`에 `release-head` 경우(이 레포의 `main`만 통과, 포크의 `main`은 실패)
  - [x] `check-convention.sh release-head <head 레포> <head 브랜치>`
  - [x] `convention.yml`: base가 `production`이면 PR 제목·브랜치 이름·본문 검사 대신 head 검사. 커밋 메시지 검사는 그대로
- [x] `production` 푸시 이미지 (`production`·이력 태그, concurrency, `cleanup-images.sh`)
  - [x] 테스트 먼저: `test-cleanup-images.sh`에 `production` 태그와 `production-<UTC>-<sha7>` 이력 태그 이미지를 남기는 경우
  - [x] `cleanup-images.sh`: `production` 태그·이력 태그가 붙은 이미지는 개수와 관계없이 남김(테스트 먼저)
  - [x] `ci.yml` 새 잡 `release-image`: 머지 커밋의 두 번째 부모(= `main` 커밋)와 트리가 같은지 확인 → 그 커밋의 `main` CI 성공을 Actions API로 확인(진행 중이면 20분까지 기다림, 실패·취소면 바로 실패) → 직접 빌드해 `production`·`production-<UTC>-<sha7>`로 올림 → `<이력 태그>@<digest>`를 넘김
  - [x] `ci.yml` concurrency: `production` 푸시를 취소하지 않는 쪽에 넣음
  - [x] `ci.yml`: `production` 푸시에서는 `test`·`docs`를 돌리지 않음(같은 트리를 main에서 검사함)
- [x] 서버 배포 스크립트 (SSM 배포)
  - [x] 테스트 먼저(`deploy/prod/test-scripts.sh`): `태그@digest` 형식 검사, HOME 이 없으면 `/root`, 이전 값이 배포 형식이 아니면 되돌리기를 알리지 않음, 덤프 실패면 중단, pull 실패면 `.env`를 바꾸지 않음, `.env`의 `APP_IMAGE_TAG`만 바뀜(600 유지), 상태 확인 실패면 실패, `install.sh`가 `deploy.sh`를 둠
  - [x] `deploy/prod/deploy.sh <production 이력 태그>@<digest>`: `backup.sh`(배포 직전 덤프) → 그 digest로 `pull app` → `.env`의 `APP_IMAGE_TAG`를 그 태그로 → `up -d --no-deps app` → 서버 안(`caddy` → `app:8080`)에서 `/actuator/health` UP. 배포와 되돌리기가 같은 명령
  - [x] `write-env.sh`: `.env`가 없을 때 기본 `APP_IMAGE_TAG`를 `production`으로(테스트 먼저)
- [ ] AWS 쪽 (Terraform, `terraform/prod/server`) (OIDC·배포 역할, SSM 명령 문서)
  - [x] GitHub OIDC 공급자
  - [x] 배포 역할: 신뢰 정책 `aud=sts.amazonaws.com`, `sub=repo:<숫자 ID 형식>:environment:production`. 권한은 배포 문서 하나 + 운영 노드 하나에 `ssm:SendCommand`, 명령 결과 읽기·취소만
  - [x] SSM 명령 문서 `checkout-prod-deploy`: `ImageTag` 허용 패턴(production 이력 태그@digest만), 실행 시간 제한. 내용은 `/srv/checkout/deploy.sh '{{ ImageTag }}'` 한 줄
  - [ ] plan → 승환님 확인 → PR 리뷰 → main 머지 → main에서 apply
    - [x] plan(12/9, 157 워크트리의 tfvars·backend 복사, 잠금 없이): 추가 4(OIDC 공급자, 역할, 역할 정책, 명령 문서), 변경·삭제 0
    - [x] 리뷰 반영(digest 패턴, 취소 권한) 뒤 plan 다시(12/9): 추가 4, 변경·삭제 0
- [ ] GitHub Environment `production` (사람): 배포 브랜치 `production` 하나, Secret(역할 ARN), Variable(노드 ID, 상태 확인 주소). AWS 키는 두지 않음
- [x] `deploy-prod` 잡 (`deploy-prod` 잡)
  - [x] `release-image` 다음, `environment: production`, `id-token: write`, concurrency `deploy-prod`(취소 안 함), timeout
  - [x] OIDC로 역할 받기 → `send-command`(전달 대기 60초) → 명령 끝날 때까지 기다리며 결과 확인(조회 오류는 바로 실패) → 바깥 주소 `/actuator/health` UP 확인
  - [x] 기다리다 끝나거나 잡이 실패·취소되면 아직 실행되지 않은 명령(Pending·Delayed)만 취소
  - [x] PR 리뷰 반영: `release-image`·`deploy-prod`는 그 실행이 `production` 끝 커밋일 때만 진행(다시 돌린 옛 실행 막기), `deploy.sh` 배포 잠금(`flock`), `write-env.sh`가 이력 태그@digest 유지(테스트 먼저)
- [ ] 서버 전환 (사람과 함께) (반영 확인)
  - [ ] `install.sh`로 `deploy.sh`를 서버에 올리기
  - [ ] 지금 떠 있는 이미지 digest 적기(docs/deployment.md "처음 전환")
  - [ ] SSM으로 실행했을 때 덤프(`backup.sh`의 AWS CLI)가 성공하는지 확인
  - [ ] `production` 푸시로 운영 반영·UP 확인, 되돌리기 1회 확인
- [ ] 문서 (문서)
  - [x] `docs/ci.md` 1·4장(실행 범위 표, 태그, 보관), `docs/deployment.md` "운영 배포" 절 추가
  - [x] `docs/deployment.md` 7절 "운영 서버": 자동 배포·되돌리기(DB 포함)·배포 역할·Environment 값
  - [x] `docs/conventions.md`: 릴리스 PR(main → production, 머지 커밋)
  - [ ] `docs/plan/roadmap.md` E1-6 행 확인, 이 파일 지우기

## 참고

- 규칙: `.claude/rules/architecture.md`(코드 변경 없음, 해당 적음)
- 문서: `docs/ci.md` 1절 실행 범위·4절 이미지, `docs/deployment.md` 7절 "자동 배포"·"운영 서버"·"운영 인프라 (Terraform)", `docs/conventions.md`
- 결정: 첫 주 배포는 "나"(12/12 전에 `deploy-prod` 자동까지, 12/9 승환). Terraform은 리뷰 → 머지 → apply

## 작업 중 메모

- 선행 #157이 아직 열려 있지만 승환님 지시로 착수(12/9).
- 레포 설정 할 일(사람): `main` 규칙의 허용 머지 방식은 squash만으로 두고, 레포 설정에서 머지 커밋을 켬(지금 `allow_merge_commit: false`). `production` 규칙은 머지 커밋만
- OIDC sub 형식은 GitHub API(`repos/.../actions/oidc/customization/sub`)로 확인: 기본 템플릿 + immutable subject, 앞부분 `repo:depromeet@18240792/checkout-server@1452686604`
- 12/9 정함(승환): 되돌리기는 DB를 복원하지 않는다(덤프 뒤의 외부 AI 동의 철회·탈퇴가 되살아나면 안 됨). 마이그레이션은 지금 운영 앱(`production`)이 새 스키마에서도 돌게, expand/contract로(`.claude/rules/storage.md`). 배포는 새벽에만(서버 한 대라 배포 때 앱이 잠깐 내려감)
- 12/9 리뷰 뒤 바꿈(승환): `production` 이미지는 `main` 이미지에 태그만 붙이지 않고 `production` 푸시에서 직접 빌드(GHCR 태그·`fp-` 이미지는 어느 브랜치든 올릴 수 있어서). 서버는 `이력 태그@digest`로 받음
- 12/9 정함(승환, 추천안 그대로. 이미지·배포 값은 위 리뷰 뒤 결정으로 바뀜): 릴리스 PR은 head 검사만(제목·본문 검사 건너뜀) / 배포는 production 이력 태그를 받아 `.env`의 `APP_IMAGE_TAG`를 그 값으로(되돌리기도 같은 명령) / main 이미지는 머지 커밋의 두 번째 부모 + 트리 같음 확인 / `production` 푸시는 테스트 안 돌림 / Terraform은 `prod/server`, 명령 문서는 얇게 / 배포 직전 덤프는 `backup.sh` / 배포 실패 알림 채널은 미정이라 잡 실패까지만
