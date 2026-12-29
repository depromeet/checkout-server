-- 원문의 대표 이미지를 복사해 둔 S3 파일 이름(ImageKey). 이미지 주소가 며칠 뒤 만료되는 인스타그램 게시물만 쓴다.
alter table saved_item add column thumbnail_key varchar(100);

-- 이미 저장된 인스타그램 게시물 · 릴스의 비교용 주소를 새 기준(https://instagram.com/p/{코드})으로 고친다(SavedLink.normalize).
-- 고치지 않으면 예전에 저장한 게시물을 다시 저장할 때 같은 링크로 알아보지 못한다.
-- 같은 회원이 이미 여러 번 저장한 게시물은 가장 먼저 저장한 것만 고친다. 다 고치면 유일 인덱스(uk_saved_item_member_url)에 걸린다.
with post as (
    select id, member_id, created_at, normalized_url,
           'https://instagram.com/p/' || (regexp_match(
               normalized_url,
               '^https://(?:[a-z0-9-]+\.)*instagram\.com/+(?:(?!share/|stories/)[^/?]+/+)?(?:p|reels?)/+(?!audio(?:$|[/?]))([A-Za-z0-9_-]+)/*(?:\?.*)?$'
           ))[1] as new_url
    from saved_item
    where deleted_at is null and normalized_url like 'https://%instagram.com/%'
),
target as (
    select distinct on (member_id, new_url) id, normalized_url, new_url
    from post
    where new_url is not null
    -- 이미 새 기준인 행이 있으면 그 행을 골라, 나머지를 고치지 않는다.
    order by member_id, new_url, (normalized_url = new_url) desc, created_at, id
)
update saved_item s
set normalized_url = t.new_url,
    normalized_url_hash = encode(sha256(convert_to(t.new_url, 'UTF8')), 'hex')
from target t
where s.id = t.id and t.normalized_url <> t.new_url;
