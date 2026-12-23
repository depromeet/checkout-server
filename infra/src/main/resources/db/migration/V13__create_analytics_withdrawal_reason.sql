-- 탈퇴 사유(docs/metrics.md 3절). PRD COMMON-04 에 따라 계정과 연결하지 않는다.
-- 회원을 찾을 수 있는 값을 두지 않는다: 회원 번호, 정확한 시각(member.withdrawn_at 과 맞춰 볼 수 있다), 탈퇴한 순서가 드러나는 순번.

create table analytics.withdrawal_reason (
    id           uuid  primary key,
    reasons      jsonb not null,
    withdrawn_on date  not null
);
