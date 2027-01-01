---
paths:
  - "api/src/main/**"
---

# API 규칙

- 경로는 `/api/v1/...`로 시작한다. 운영 Caddy가 이 아래 경로만 앱으로 넘기고, `ApiPathPrefixTest`가 확인한다(docs/deployment.md 운영 서버 "바깥에 여는 경로").
- 탈퇴했거나 없는 회원의 거절과 방문 기록은 인증 필터(`ActiveMemberFilter`)가 인증된 모든 요청에서 한다. 컨트롤러 · 현재 사용자 해석기에서 회원 상태를 다시 확인하지 않는다.
- 앱 공유 시트의 요청인지는 `@FromShareSheet`로 받는다. 지표를 나누는 데만 쓰고 권한 판단에는 쓰지 않는다.
- 컨트롤러는 요청 DTO를 도메인 값이나 명령 객체로 바꿔 서비스에 넘기고, 결과를 응답 DTO로 바꿔 `ApiResponse`로 감싼다.
- 요청 본문(JSON) 문자열의 NUL 문자(U+0000)는 입구 한 곳(`web/common`의 `NulRejectingStringDeserializer`)에서 400 `INVALID_INPUT`으로 거절한다. PostgreSQL 이 저장하지 못하는 문자라 도메인 모델 `init`이나 DTO 필드마다 검사하지 않는다. 새 DTO 에 따로 붙일 것은 없다.
- 요청의 enum 값은 이름(`"PLACE"`)으로만 받는다. 본문의 숫자(`0`) · 숫자 문자열(`"0"`)은 `application.yml`의 `spring.jackson.datatype.enum.fail-on-numbers-for-enums`가, 쿼리 파라미터의 숫자는 Spring 변환이 400 `INVALID_INPUT`으로 거절한다. 새 DTO · 파라미터에 따로 붙일 것은 없다.
- 실패 응답은 `GlobalExceptionHandler`가 만든다. 토큰 인증 실패의 401 은 `AuthenticationErrorEntryPoint`가 같은 형식으로 만든다. 컨트롤러에서 예외를 잡아 에러 응답을 직접 만들지 않는다.
- 응답 메시지는 에러 코드에 정의된 문구만 쓴다. 상세 사유는 로그에만 남긴다. 로그의 수준 · 형식은 `.claude/rules/logging.md`를 따른다.
