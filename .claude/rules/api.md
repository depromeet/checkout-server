---
paths:
  - "api/src/main/**"
---

# API 규칙

- 경로는 `/api/v1/...`로 시작한다.
- 인증 API(`POST /api/v1/auth/**`) 밖의 컨트롤러 메서드는 쓰지 않더라도 `@CurrentMemberId`를 받는다. 활성 회원 확인과 방문 기록이 이 인자를 해석할 때만 돌기 때문이다. `CurrentMemberIdCoverageTest`가 검사한다.
- 컨트롤러는 요청 DTO를 도메인 값이나 명령 객체로 바꿔 서비스에 넘기고, 결과를 응답 DTO로 바꿔 `ApiResponse`로 감싼다.
- 실패 응답은 `GlobalExceptionHandler`가 만든다. 컨트롤러에서 예외를 잡아 에러 응답을 직접 만들지 않는다.
- 응답 메시지는 에러 코드에 정의된 문구만 쓴다. 상세 사유는 로그에만 남긴다.
