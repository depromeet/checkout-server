# 지표와 이벤트

서버가 관리하는 지표와, 지표를 계산하는 데 쓰는 이벤트를 정의한다. 로그인 전 단계와 첫 저장 시도는 웹이 GA(Google Analytics)로 보고, 서버가 어디부터 보는지는 5절에 있다. 지표는 최소한으로 두고, 쌓인 데이터를 분석해 팀에 기준 수치와 추가 지표를 제안한다. 이벤트 모델과 저장소(`core`의 `metric` 패키지), 저장 테이블(`analytics.behavior_event`)이 있다. 3절의 서버 이벤트 다섯 개를 모두 기록하고, `BehaviorEventService`로 남긴다. 탈퇴 사유는 이벤트가 아니라 `analytics.withdrawal_reason`에 `WithdrawalReasonService`로 남긴다(3절 "탈퇴 사유"). 기능과 PRD 기능 ID는 [plan/scope.md](plan/scope.md)에 있다.

## 1. 원칙

- **내용을 넣지 않는다.** 서버 이벤트에 URL, 제목, 요약, 주제어, 메모, 채팅 질문·답변 원문, 카카오 · 애플 계정 정보를 넣지 않는다. 정해진 값 중 하나인 코드와 숫자만 넣는다.
- **사용자는 내부 `userId`로만 가리킨다.** 탈퇴 사유는 `userId`로도 가리키지 않는다(3절 "탈퇴 사유").
- **이벤트는 90일이 지나면 지운다.** 개인정보 처리방침에 알린 이용 기록 보관 기간이다(PRD COMMON-07). `occurred_at`에서 90일이 지난 `analytics.behavior_event` 행을 예약 작업이 하루 한 번 지운다([architecture.md](architecture.md) 8장 "예약 작업"). 그래서 2절의 지표는 최근 90일까지만 계산할 수 있다.
- **탈퇴하거나 저장물을 삭제해도 90일까지는 이벤트를 남긴다.** 탈퇴 30일 뒤 회원 데이터를 지울 때도 이벤트는 지우지 않는다.
- **시각은 UTC로 저장하고, 날짜·주 단위 집계는 KST로 한다.** 주는 월요일에 시작한다.
- **기록 실패가 기능을 막지 않는다.** 이벤트를 기록하지 못해도 사용자 요청은 성공해야 한다.

## 2. 지표

핵심 지표는 1번(방문)이다. 기준 수치(목표값)는 정하지 않고, 데이터가 쌓인 뒤 팀에 제안한다.

PRD 1절 성공 지표 네 가지와는 이렇게 이어진다. 서비스 재방문율은 1번의 주간 재방문율, 채팅 탐색 성공률은 3번의 채팅 탐색 성공률이다. 저장물 재확인율과 미확인 → 확인 전환은 정의가 PRD OQ-27에 열려 있다.

| 지표 | 보는 것 | 쓰는 이벤트 |
| --- | --- | --- |
| 1. 방문 (핵심) | 일·주간 방문자 수. 주간 재방문율: 이번 주 방문자 중 지난주에도 방문한 사람 수 ÷ 이번 주 방문자 수. 회원마다 남는 날짜별 방문 기록으로 센다 | `user_active` |
| 2. 저장물을 어디서 꺼내 보는지 | 경로별(3절 `entryPath`) 저장물 열람 수와 비율, 원본 링크로 이동한 비율 | `item_viewed`, `item_original_opened` |
| 3. 채팅으로 활용하는지 | 방문자당 질문 수, 결과 없음 비율: 관련 저장물이 0개인 답변 수 ÷ 찾아서 답한 답변 수(아래 "결과 없음 비율"), 채팅 탐색 성공률: 원문이나 이미지를 한 번이라도 연 답변 수 ÷ 관련 저장물이 1개 이상인 답변 수(아래 "채팅 탐색 성공률"). 채팅에서 링크를 누르면 상세를 거치지 않고 원문이, 이미지를 누르면 상세가 열린다 | `chat_question_sent`, `item_original_opened`, `item_viewed` |

### 결과 없음 비율

- **분자**: `resultCount`가 0이고 `unsupported`가 없는 `chat_question_sent` 수.
- **분모**: `unsupported`가 없는 `chat_question_sent` 수. 개수 · 순서를 묻는 질문은 찾지 않고 정해진 문구로 답해 찾은 결과가 없는 것이 당연하므로 두 쪽에서 모두 뺀다.

```sql
select count(*) filter (where (properties ->> 'resultCount')::int = 0)::numeric
     / nullif(count(*), 0)
from analytics.behavior_event
where event_name = 'chat_question_sent'
  and properties ->> 'unsupported' is null;
```

기간 조건(`occurred_at`)과 4절의 제외 조건을 함께 붙인다. 규칙이 알아보지 못한 개수 · 순서 질문은 찾아서 답하므로 이 비율에 들어간다.

### 채팅 탐색 성공률

- **분자**: `entryPath`가 `CHAT`이고 `messageId`가 있는 `item_original_opened`(원문)와 `item_viewed`(이미지)를 합쳐 회원과 `messageId`로 묶고 중복을 뺀 수. 한 답변에서 여러 개를 열거나 여러 번 열어도, 원문과 이미지를 모두 열어도 1이다. 이미지는 열 원문이 없어 상세를 여는 것을 원문을 여는 것과 같게 본다.
- **분모**: `resultCount`가 1 이상인 `chat_question_sent` 수. 답변 하나가 완료될 때 한 번만 남고, 실패한 답변을 다시 물어도 같은 답변이라 한 번이다.

```sql
select (select count(distinct (member_id, properties ->> 'messageId'))
        from analytics.behavior_event
        where event_name in ('item_original_opened', 'item_viewed')
          and properties ->> 'entryPath' = 'CHAT'
          and properties ->> 'messageId' is not null)::numeric
     / nullif((select count(*)
               from analytics.behavior_event
               where event_name = 'chat_question_sent'
                 and (properties ->> 'resultCount')::int >= 1), 0);
```

기간 조건(`occurred_at`)과 4절의 제외 조건은 두 쪽에 같이 붙인다. 남는 한계:

- `messageId`는 웹이 보낸 값 그대로다. 그 회원의 답변인지, 관련 저장물이 있는 답변인지 확인하지 않는다. 없는 번호를 보내면 분자가 실제보다 커진다. `chat_question_sent`에는 답변 번호가 없어 이벤트끼리는 맞춰 볼 수 없다. 거르려면 사람이 쓰는 집계 SQL에서 `chat_message`(`id` = `messageId`)와 `chat`(`member_id`)을 함께 읽어 그 회원의 답변만 남긴다. 앱 코드는 이 조인을 하지 않는다. 탈퇴 30일 뒤에는 대화가 지워져 그 회원이 원문이나 이미지를 연 기록이 분자에서만 빠지므로, 이렇게 거를 때는 `member`에 없는 회원을 분모에서도 뺀다.
- 원문이나 이미지를 연 기록에는 답변한 시각이 없다. 기간을 자르면 그 전에 받은 답변에서 연 것도 분자에 들어가, 짧은 기간에서는 100%를 넘을 수 있다.
- 이미지는 상세가 열린 것만 안다. 채팅에서 이미지를 눌러 상세를 열면 바로 닫아도 1로 센다.
- 채팅에서 원문이나 이미지를 열었어도 `messageId`가 없으면(웹이 번호를 보내기 전 기록) 분자에서 빠진다. 웹이 번호를 보내기 시작한 뒤의 기간만 센다.

## 3. 이벤트

- **서버**: 서버가 API를 처리하면서 알 수 있는 이벤트다. 서버가 기록한다.
- **화면**: 웹만 알 수 있는 이벤트다. 서버에는 남지 않고, 이 문서에서 다루지 않는다(5절).

| 이벤트 | 언제 기록 | 속성 (공통 속성 외) | 기록 위치 |
| --- | --- | --- | --- |
| `user_active` | 가입을 마친 사용자의 KST 날짜별 첫 인증 요청. 필수 약관 동의가 남은 사용자와 탈퇴한 사용자의 요청, 앱 공유 시트의 요청은 남기지 않는다 | 없음 | 서버 |
| `item_viewed` | 저장물 상세에 들어왔을 때. 웹이 조회 기록 API(S-11)를 부른다 | `entryPath`, 채팅에서 이미지를 열면 `messageId` | 서버 |
| `item_original_opened` | 원본 링크로 이동했을 때. 웹이 원문 열기 API(S-4)를 부른다 | `entryPath`, 채팅에서 열면 `messageId` | 서버 |
| `chat_question_sent` | 채팅 답변이 완료(`DONE`)로 저장됐을 때. 관련 저장물 없음 답변과 개수 · 순서 질문에 정해진 문구로 답한 것도 남기고, 실패한 답변은 남기지 않는다. 실패한 답변을 다시 물어 완료되면 그때 한 번 남겨, 질문 하나에 한 번이다 | `resultCount`, 찾지 않고 정해진 문구로 답했으면 `unsupported` | 서버 |
| `member_withdrawn` | 탈퇴가 끝났을 때(A-8, 애플 계정 삭제 알림). 카카오 연결 끊기에 실패한 요청은 탈퇴하지 않아 남기지 않는다 | 없음 | 서버 |

- `user_active`는 화면이 스스로 보내는 요청(가져오기 탭 · 컬렉션의 정리 상태 확인, 상세의 5초 재조회)과 사용자가 누른 요청을 나누지 않는다. 화면을 켜 둔 채 자정을 넘기면 다음 날 방문으로 한 번 잡힌다.
- 앱 공유 시트로 담기만 한 날은 방문이 아니다. 같은 날 웹 화면으로 들어오면 그때 방문으로 남는다. 공유 시트로 담은 수는 저장물의 담은 경로로 따로 센다(4절 "담은 방법별 저장 수").

### 공통 속성

| 속성 | 설명 |
| --- | --- |
| `eventName` | 위 표의 이벤트 이름 |
| `userId` | 내부 사용자 ID |
| `occurredAt` | 일어난 시각 (UTC) |

### 속성 값

| 속성 | 값 |
| --- | --- |
| `entryPath` | `item_viewed`: `DASHBOARD`(대시보드의 최근 담아둔 정보), `COLLECTION`(컬렉션 전체 목록), `CATEGORY`(카테고리별 목록), `BOOKMARK`(북마크 목록), `ATTENTION`(확인이 필요한 정보 목록), `DUPLICATE`(이미 담은 것을 다시 담았을 때 안내의 [보러가기]. 웹과 앱 공유 시트가 같은 값), `IMPORT_DETAIL`(가져오기 탭), 이미지면 `CHAT`(채팅에서 연 이미지)도. `item_original_opened`: `DETAIL`(상세 화면), `CHAT`(채팅 결과). 이벤트에 맞지 않거나 모르는 값이면 기록하지 않는다. 모르는 값이면 경고 로그를 남긴다. 웹이 새 값을 보내기 전의 기록에는 북마크 · 미확인 목록이 `COLLECTION`에, 중복 안내가 `IMPORT_DETAIL`에 섞여 있어 그 전후를 화면별로 바로 비교하지 않는다. |
| `messageId` | 원문이나 이미지를 연 채팅 답변의 메시지 번호. `entryPath`가 `CHAT`이고 웹이 번호를 보냈을 때만 있다. 받은 값을 그대로 남긴다 |
| `resultCount` | 답변에 보여 준 관련 저장물 수 (0~5) |
| `unsupported` | 채팅이 답할 수 없어 찾지 않고 정해진 문구로 답한 질문의 종류. `COUNT_ORDER`(담은 정보의 개수 · 순서를 묻는 질문). 찾아서 답했으면 없다. 질문 원문은 남기지 않는다 |

### 탈퇴 사유

탈퇴 사유는 PRD COMMON-04에 따라 계정과 연결하지 않고 `analytics.withdrawal_reason`에 남긴다. 탈퇴 한 번에 한 행이고, `member_withdrawn`과 같은 때 남긴다. 애플 계정을 지워 탈퇴한 회원은 고른 사유가 없어 남기지 않는다.

| 컬럼 | 값 |
| --- | --- |
| `reasons` | 고른 탈퇴 사유 코드 배열(하나 이상): `ITEMS_POORLY_ORGANIZED`, `CHAT_HARD_TO_FIND`, `ANSWER_INACCURATE`, `USE_LESS_THAN_EXPECTED`, `USING_OTHER_SERVICE`, `OTHER` |
| `withdrawn_on` | 탈퇴한 KST 날짜 |

- 회원을 찾을 수 있는 값을 넣지 않는다. 회원 번호, 정확한 시각(회원의 탈퇴 시각과 맞춰 볼 수 있다), 순번(탈퇴한 순서가 드러난다)이 여기에 해당한다. 남는 한계: 하루에 한 명만 탈퇴한 날은 날짜로, DB에 직접 접속하면 PostgreSQL이 행마다 갖는 내부 값(저장한 순서)으로 짐작할 수 있다.
- 사유별 · 날짜별 수는 셀 수 있고, 사유와 그 회원의 행동을 엮어 볼 수는 없다. 팀원 · 테스트 계정의 사유도 뺄 수 없다(4절의 제외 조건은 `member_id`가 있어야 한다).
- `properties`에 `reasons`가 있는 `member_withdrawn` 행은 이 테이블이 없을 때 남긴 것이다. 다른 이벤트처럼 90일이 지나면 지워지므로, 남아 있는 동안 전체 기간의 사유를 볼 때만 함께 센다.

```sql
select reason, count(*)
from analytics.withdrawal_reason, jsonb_array_elements_text(reasons) as reason
group by reason;
```

## 4. 이벤트로 남기지 않는 분석

DB 테이블에 이미 남는 것은 이벤트를 만들지 않고, 필요할 때 SQL로 본다. 저장 수, 자동 정리 성공률과 처리 시간, 메모 입력 여부, 삭제된 저장물(소프트 딜리트라 남는다)이 여기에 해당한다. 이벤트는 DB에 남지 않는 행동(방문, 조회, 클릭, 질문)에만 쓴다. 탈퇴한 회원의 행은 30일 뒤 지워지므로([architecture.md](architecture.md) 8장 "예약 작업"), 지난 기간의 가입 · 저장 수를 나중에 다시 세면 줄어든다.

### 담은 방법별 저장 수

저장물의 `save_route`로 센다. 이미 담은 것을 다시 담으면 처음 담은 값을 바꾸지 않으므로, 새로 담은 수만 나온다. 지운 저장물도 센다.

| 값 | 담은 방법 |
| --- | --- |
| `DIRECT` | 웹에서 링크를 붙여 넣거나 이미지 한 장을 담음. 이 값을 남기기 전에 담은 것도 모두 여기에 들어간다 |
| `SHARE_SHEET` | 앱 공유 시트. 공유 시트용 액세스 토큰으로 구분한다 |
| `BATCH` | 한 번에 가져오기. 고른 곳은 `import_source`(`KAKAO_TALK`, `NOTION`, `BROWSER_BOOKMARK`)이고 모르면 비어 있다. 한 번에 가져오기가 아직 없어 지금은 나오지 않는다 |

```sql
select save_route, import_source,
       case when image_id is null then 'LINK' else 'IMAGE' end as item_type,
       count(*)
from saved_item
where member_id not in (select member_id from analytics.excluded_member)
group by save_route, import_source, item_type;
```

### 팀원 · 테스트 계정

이벤트는 모두 기록하고, 집계할 때 제외할 회원을 조건으로 뺀다. 제외 목록은 `analytics.excluded_member`에 둔다. 운영에서 사람이 회원 ID와 짧은 메모(`팀원`, `QA 계정` 등)를 넣고, 레포에는 ID를 두지 않는다. 앱 코드는 이 테이블을 읽지도 쓰지도 않는다. 운영 회원 데이터를 리셋할 때 `excluded_member`도 함께 비운다. 남기면 같은 ID를 받은 실제 사용자가 집계에서 빠질 수 있다. 리셋 뒤에는 다시 가입한 팀원의 ID로 넣는다. 팀원이 탈퇴 후 다시 가입하면 새 ID를 받으므로 새 ID를 넣는다(예전 ID는 다시 발급되지 않아 남겨도 된다). 이벤트 집계와 도메인 테이블 분석(저장 수 등)에 같은 조건을 붙인다. 사람이 쓰는 집계 SQL에서만 도메인 테이블과 함께 쓴다.

```sql
where member_id not in (select member_id from analytics.excluded_member)
```

## 5. 서버가 보지 않는 단계

서버 지표는 가입부터 시작한다. 그 앞 단계(유입, 탭 이동, 로그인 시도)와 로그인 뒤의 첫 저장 시도(저장 버튼을 누름)는 서버에 남지 않고, 웹이 GA로 본다. GA로 무엇을 보내는지는 웹이 정하고, 정해진 내용은 PRD COMMON-07 · OQ-07에 있다. 서버는 GA로 아무것도 보내지 않는다.

| 단계 | 보는 곳 |
| --- | --- |
| 유입, 탭 이동, 로그인 시도, 첫 저장 시도 | 웹 GA (PRD COMMON-07) |
| 가입, 저장 | 서버 DB, 회원·저장물 테이블 (4절) |
| 방문, 열람, 원문 이동, 질문, 탈퇴 | 서버 이벤트 (3절) |

- 방문 수치는 GA 방문자 수가 아니라 `user_active`로 센다. 2절 지표도 모두 서버 이벤트로 계산한다. GA의 사용자 수와 상세 화면 페이지 뷰는 `user_active`, `item_viewed`와 세는 기준이 달라 같은 숫자로 보지 않는다.
- `item_original_opened`는 원문 열기 API(S-4)를 받은 서버가 남긴다. 웹은 원문을 새 탭으로 연 뒤 S-4를 keepalive 요청으로 보낸다. 페이지를 떠나도 요청이 끊기지 않게 하기 위해서다.
- 화면 이벤트를 서버로 받는 방법은 웹팀과 정한 **A안: 웹이 서버의 이벤트 수집 API로 보낸다**이다. 받을 화면 이벤트는 PRD OQ-07에서 정하고, 서버에 수집 API는 없다.

### GA 숫자와 나란히 볼 때

- GA 방문자와 서버 회원은 사람 단위로 이어지지 않는다. 단계별 숫자만 나란히 놓고 규모를 비교한다.
- 서버는 날짜를 KST로 집계한다(1절). GA 보고서의 날짜는 GA 속성의 시간대를 따르므로 경계가 다를 수 있다.
- 팀원·테스트 계정은 서버에서만 뺀다(4절). GA 숫자에는 이 조건이 들어가지 않는다.
