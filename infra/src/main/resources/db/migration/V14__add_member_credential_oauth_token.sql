-- 애플 로그인(#285). 탈퇴할 때 애플 토큰을 취소하는 데 쓴다. 카카오 행은 비워 둔다.
-- encrypted_refresh_token: 암호화한 애플 리프레시 토큰. 탈퇴하면 비우고, 애플 연결을 끊지 못했으면 남긴다.
-- client_id: 토큰을 받은 앱의 client_id. 애플은 같은 client_id 로만 취소할 수 있다.
alter table member_credential add column encrypted_refresh_token text;
alter table member_credential add column client_id varchar(255);
