-- 앱 공유 시트의 토큰이 어느 웹 로그인(family_id)에서 나왔는지. 웹 토큰은 null 이다.
-- 웹에서 로그아웃하면 공유 시트 세션도 함께 지우려고 둔다. 웹 로그인이 만료돼 지워져도 공유 시트 세션은 남아야 해서 외래 키를 걸지 않는다.
alter table refresh_token add column web_family_id uuid;
