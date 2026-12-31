"""채팅 질문에서 찾을 범위(카테고리 · 담은 기간)를 읽는 규칙 (#391). 실험용이고 운영 코드가 아니다.

읽는 조건은 "낱말이 있다"가 아니라 "낱말이 담은 칸이나 담은 때를 가리킨다"다. 그래서 낱말 뒤에 칸을 가리키는 말
("카테고리", "쪽에")이나 담았다는 말("에 담은", "저장해둔")이 붙어 있을 때만 읽는다. 애매하면 읽지 않는다(전체에서 찾는다).
빼 달라는 말, 카테고리 둘 이상, 서로 다른 기간 둘 이상, 한쪽만 말한 "부터 · 까지 · 이후"는 읽지 않는다.
기간은 뒤에 담았다는 말이나 "저장물"이 올 때만 담은 날짜로 본다. "11월에 올린 영상"의 11월은 영상이 올라온 때다.
"""

from __future__ import annotations

import calendar
import re
import unicodedata
from dataclasses import dataclass
from datetime import date, timedelta

# ---------- 낱말 ----------

SEP = r"\s*[·ㆍ・∙‧.,/&]?\s*"  # 이름 가운뎃점. 빠뜨리거나 띄어 써도 같은 이름으로 본다
FULL_NAMES = {
    "PLACE": rf"맛집{SEP}장소",
    "SHOPPING": rf"제품{SEP}쇼핑",
    "LIFESTYLE": rf"레시피{SEP}생활",
    "WORK_STUDY": rf"업무{SEP}학습",
    "CONTENT": rf"(?:콘텐츠|컨텐츠|콘텐트){SEP}아티클",
    "DESIGN": rf"디자인{SEP}아이디어",
    "BENEFIT": rf"쿠폰{SEP}티켓(?:{SEP}기프티콘)?",
}
SHORT_NAMES = {
    "PLACE": "맛집|장소",
    "SHOPPING": "쇼핑|제품",
    "LIFESTYLE": "레시피|생활",
    "WORK_STUDY": "업무|학습|공부",
    "CONTENT": "콘텐츠|컨텐츠|아티클",
    "DESIGN": "디자인|아이디어",
    "BENEFIT": "쿠폰|티켓|기프티콘",
    "ETC": "기타",
}
ALL_NAMES = "|".join([*FULL_NAMES.values(), *SHORT_NAMES.values()])

# 이미 담은 것을 가리키는 말만 넣는다. "담는 방법", "담으려면", "담아줘"는 넣지 않는다.
KEEP = r"\s*(?:둔|뒀|두었|놓|논|놨|놧|두던)"
SAVED = (
    rf"(?:담(?:은|긴|았|겨\s*있|아{KEEP})"
    rf"|(?:저장|찜|스크랩|추가|보관|킵|등록|북마크|분류|정리)\s*(?:한|된|했|됐|돼\s*있|되어\s*있|해{KEEP})"
    rf"|모(?:은|았|아{KEEP})"
    rf"|넣(?:은|었|어{KEEP})"
    rf"|올(?:린|렸|려{KEEP}))"
)
# 기간 뒤에서는 담았다는 말을 더 좁게 본다. "올린"은 글이 올라온 때일 수 있어 어느 쪽에도 넣지 않는다.
SAVED_THEN = (
    rf"(?:담(?:은|긴|았|겨\s*있|아{KEEP})"
    rf"|(?:저장|찜|스크랩|보관|킵|북마크)\s*(?:한|된|했|됐|돼\s*있|되어\s*있|해{KEEP})"
    rf"|추가\s*해{KEEP}|모아{KEEP}|넣어{KEEP})"
)
# 글의 내용일 수도 있는 말("이번 달에 정리한 가계부"). 담은 칸을 함께 말했을 때만 담았다는 말로 본다.
SAVED_IN_BIN = (
    rf"(?:(?:추가|등록|분류|정리)\s*(?:한|된|했|됐|돼\s*있|되어\s*있|해{KEEP})|모(?:은|았)|넣(?:은|었))"
)
THING = r"(?:거|것|꺼|건|걸|게)"
BIN = r"(?:카테고리|카테|폴더|칸|탭|분류|항목)"
AT = r"(?:에다가|에다|에|애|으로|로)(?!\s*(?:대한|대해|관한|관해|관련))(?!서)"
FILLER = r"(?:내가|제가|나|새로|다|전부|모두|좀|따로|잔뜩|많이)"

# ---------- 기간 ----------

NUMBER_WORDS = {"한": 1, "두": 2, "세": 3, "네": 4, "일": 1, "이": 2, "삼": 3, "사": 4, "반": 6}
SPAN = (
    r"(?:\d+\s*(?:일|주일|주|개월|달)|[한두세네]\s*(?:달|주)|일\s*주일|[이삼사]\s*주일?|이틀|사흘|나흘|열흘|보름|반\s*년)"
)
MONTH_DAY = r"\d{1,2}\s*월(?:\s*\d{1,2}\s*일)?"
WHEN = (
    rf"(?P<range>(?<!\d){MONTH_DAY}\s*부터\s*{MONTH_DAY}\s*까지)"
    r"|(?P<today>오늘|금일)|(?P<yesterday>어제|어저께)|(?P<two_days_ago>(?<![엊그])(?:그저께|그제))"
    r"|(?P<last_weekend>(?<!지)(?:지난|저번)\s*주말)"
    r"|(?P<this_week>이번\s*주(?!\s*말)|금주)|(?P<last_week>(?<!지)(?:지난|저번)\s*주(?!\s*말))"
    r"|(?P<this_month>이번\s*달|이달)|(?P<last_month>(?<!지)(?:지난|저번)\s*달)"
    rf"|(?P<span>(?:최근|지난|요)\s*{SPAN}(?:\s*(?:간|동안|안|이내|사이|내))?|{SPAN}\s*(?:간|동안))"
    r"|(?:(?P<year>올해|금년|(?<!재)작년|지난해)\s*)?(?P<month>(?<!\d)\d{1,2})\s*월(?:\s*(?P<day>\d{1,2})\s*일)?(?!\s*\d)"
    r"|(?P<this_year>올해|금년)|(?P<last_year>(?<!재)작년|지난해)"
)
WHEN_PLAIN = re.sub(r"\(\?P<\w+>", "(?:", WHEN)
DAYTIME = r"(?:\s*(?:아침|점심|저녁|오전|오후|새벽|밤|낮))?"
WHEN_AT = rf"{DAYTIME}\s*(?:에만|에|애)?(?!서)"

CATEGORY_PHRASE = rf"(?:{ALL_NAMES})\s*(?:{BIN}|쪽)?\s*(?:{AT})?"
# 기간 · 카테고리와 "담은" 사이에 올 수 있는 말. 다른 낱말이 끼면 무엇의 때인지 알 수 없어 읽지 않는다.
GAP_AFTER_WHEN = rf"\s*(?:(?:{FILLER}|{CATEGORY_PHRASE})\s*)*"
GAP_AFTER_CATEGORY = rf"\s*(?:(?:{FILLER}|(?:{WHEN_PLAIN}){WHEN_AT})\s*)*"
JOINED_WHEN_BEFORE = re.compile(rf"(?:{WHEN_PLAIN})\s*(?:이랑|랑|하고|와|과|및|이나|나|,|~|-)\s*$")
TO_BIN = rf"(?:{ALL_NAMES})\s*(?:{BIN}|쪽)?\s*{AT}\s*(?:{FILLER}\s*)*"
PERIOD_RE = re.compile(
    rf"(?:{WHEN}){WHEN_AT}(?:{GAP_AFTER_WHEN}{SAVED_THEN}|\s*의?\s*(?:{FILLER}\s*)*저장물"
    rf"|\s*(?:{FILLER}\s*)*(?P<to_bin>{TO_BIN})?(?P<in_bin>{SAVED_IN_BIN}))"
)
BIN_BEFORE = re.compile(rf"{TO_BIN}$")
# 앞에 이 말이 붙으면 그 달만 떼어 읽지 않는다("2024년 11월", "재작년 11월", "내년 3월").
YEAR_BEFORE = re.compile(r"(?:년|해)\s*$")
PERIOD_EXCLUDED = re.compile(
    rf"^[가-힣]*\s*(?:{THING}|글|링크|자료|영상)?(?:들)?\s*(?:은|는|만)?\s*(?:말고|빼고|빼\s*줘|제외|아닌|외에)"
)

# ---------- 카테고리 ----------

START = r"(?:(?<=^)|(?<=[\s\"'“‘(\[]))"
AFTER_BIN = rf"(?=\s*(?:에|애|로|의|중|만|안|인|은|는|{THING}|{SAVED}|보여|알려|찾아|뭐|있|몇|전부|다|목록|글|$|[?!.,]))"
IN_BIN = rf"(?=\s*(?:에|애)?(?:는|만)?{GAP_AFTER_CATEGORY}(?:{SAVED}|있|들어|뭐|뭣|몇))"
SHORT_TAIL = rf"(?:\s*{BIN}{AFTER_BIN}|\s*쪽(?=\s*(?:에|애|으로|{THING}|{SAVED}))|(?=\s*{AT}(?:는|만)?{GAP_AFTER_CATEGORY}(?:{SAVED}|있는|들어|뭐|몇)))"
# 가운뎃점까지 이름을 다 부르면 주제로 쓴 말일 가능성이 낮아 조건을 넓힌다.
FULL_TAIL = rf"(?:{SHORT_TAIL}|{IN_BIN}|(?=\s*(?:중|{THING}|보여|알려|목록|$|[?!.])))"
CATEGORY_RES = [
    (code, re.compile(rf"{START}(?:{pattern}){tail}"))
    for table, tail in ((FULL_NAMES, FULL_TAIL), (SHORT_NAMES, SHORT_TAIL))
    for code, pattern in table.items()
]
# 담은 까닭이 카테고리를 가리키는 말. 앞에 다른 낱말이 있으면("영어 공부하려고") 주제일 수 있어 읽지 않는다.
WANT = r"(?:려고|려구|고\s*싶어서)"
PURPOSES = {
    "WORK_STUDY": rf"(?:공부|학습)\s*(?:하{WANT}|할려고|용으로)|(?:일|업무)\s*할\s*때\s*(?:보|쓰|참고하){WANT}|업무용으로",
    "SHOPPING": rf"(?:사{WANT}|살려고|구매하{WANT}|지르{WANT})",
    "PLACE": rf"(?:가\s*보|가|먹으러\s*가|놀러\s*가){WANT}",
    "LIFESTYLE": rf"(?:해\s*먹으|만들어\s*먹으|요리하){WANT}",
    "BENEFIT": rf"할인\s*받으{WANT}",
}
BEFORE_PURPOSE = rf"^\s*(?:(?:{FILLER}|혹시|나중에|(?:{WHEN_PLAIN}){WHEN_AT})\s*)*"
PURPOSE_RES = [
    (code, re.compile(rf"{BEFORE_PURPOSE}(?P<why>{pattern}){GAP_AFTER_CATEGORY}(?={SAVED})"))
    for code, pattern in PURPOSES.items()
]
JOINED_BEFORE = re.compile(rf"(?:{ALL_NAMES})\s*(?:{BIN}|쪽)?\s*(?:이랑|랑|하고|와|과|및|이나|나|,)\s*$")
EXCLUDED_AFTER = re.compile(rf"^\s*(?:{BIN})?\s*(?:에|애)?\s*(?:{SAVED})?\s*{THING}?\s*(?:은|는|만)?\s*(?:말고|빼고|빼\s*줘|제외|아닌|외에)")

# ---------- 찾을 주제가 남는지 ----------

GENERIC = re.compile(
    rf"^(?:저장물(?:들|만|도|중|중에|중에서)*(?:은|는|이|을|를|의)?|{THING}(?:들|만|도|중|중에|중에서)*(?:은|는|이|을|를|의)?|{FILLER}|{SAVED}[가-힣]*"
    r"|글(?:들|만)*(?:은|는|이|을|를)?|링크(?:들|만)*(?:를|는)?|자료(?:들|만)*(?:를|는)?|정보(?:들|만)*(?:를|는)?"
    r"|데|곳|목록(?:만|을)?|리스트(?:만|를)?|내역|개수|갯수|중|중에|중에서|가운데|만|에|에는|안에|들어가?|들어있는"
    r"|내|제|혹시|지금|지금까지|여태|가장|제일|최근에?|최신|순으로|남은|어디|어디어디|무엇|총|싹|그냥|전체|모든"
    r"|뭐(?:가|야|지|였지|였더라|있어|있지|있음|있나|뭐)*|몇\s*개?(?:야|나|지|인지|있어)*|\d+\s*개만?|개(?:야|지|나|만)?"
    r"|있(?:어|나|지|는|었지|었나|었더라|어요|나요|을까|음|는지|는거|는거중에)*(?:거|것|거중에)?"
    r"|(?:알려|보여|찾아|모아|뽑아|꺼내|골라|정리해|나열해|요약해)(?:줘|줄래|주세요|봐|줘요|주라|줄수|달라고)?|줘|주세요|줄래|볼래"
    r"|보고|싶어|궁금해|부탁해|할래)$"
)


@dataclass(frozen=True)
class Scope:
    category: str = ""
    start: date | None = None
    end: date | None = None
    listing: bool = False


def month_end(year: int, month: int) -> date:
    return date(year, month, calendar.monthrange(year, month)[1])


def months_before(day: date, months: int) -> date:
    index = day.year * 12 + day.month - 1 - months
    year, month = index // 12, index % 12 + 1
    return date(year, month, min(day.day, calendar.monthrange(year, month)[1]))


def span_start(text: str, today: date) -> date | None:
    """최근 N일은 오늘을 넣어 N일이다. 최근 N개월은 N개월 전 같은 날부터다."""
    text = re.sub(r"\s+", "", re.sub(r"^(?:최근|지난|요)\s*", "", text))
    fixed = {"이틀": 2, "사흘": 3, "나흘": 4, "열흘": 10, "보름": 15}
    for word, days in fixed.items():
        if text.startswith(word):
            return today - timedelta(days=days - 1)
    if text.startswith("반년"):
        return months_before(today, 6)
    m = re.match(r"(\d+|[한두세네일이삼사])(주일|주|일|개월|달)", text)
    if not m:
        return None
    number = int(m[1]) if m[1].isdigit() else NUMBER_WORDS[m[1]]
    if not 1 <= number <= 366:
        return None
    if m[2] in ("개월", "달"):
        return months_before(today, number)
    return today - timedelta(days=number * (7 if m[2] in ("주", "주일") else 1) - 1)


def nearest_past(month: int, day: int, until: date) -> date | None:
    """연도를 말하지 않은 날짜는 until 까지에서 가장 가까운 과거다."""
    try:
        return date(until.year if (month, day) <= (until.month, until.day) else until.year - 1, month, day)
    except ValueError:
        return None


def range_of(text: str, today: date) -> tuple[date, date] | None:
    """"10월부터 11월까지". 끝을 먼저 가장 가까운 과거로 정하고, 시작은 그 끝에서 가장 가까운 과거로 본다."""
    (m1, d1), (m2, d2) = re.findall(r"(\d{1,2})\s*월(?:\s*(\d{1,2})\s*일)?", text)
    end = nearest_past(int(m2), int(d2 or 1), today)
    if end and not d2:
        end = month_end(end.year, end.month)
    start = nearest_past(int(m1), int(d1 or 1), end) if end else None
    return (start, end) if start else None


def period_of(m: re.Match, today: date) -> tuple[date, date] | None:
    monday = today - timedelta(days=today.weekday())
    if m["range"]:
        return range_of(m["range"], today)
    if m["two_days_ago"]:
        return today - timedelta(days=2), today - timedelta(days=2)
    if m["last_weekend"]:  # 지난주의 토 · 일. 주말에 물어도 이번 주말이 아니다
        return monday - timedelta(days=2), monday - timedelta(days=1)
    if m["this_year"]:
        return date(today.year, 1, 1), date(today.year, 12, 31)
    if m["last_year"]:
        return date(today.year - 1, 1, 1), date(today.year - 1, 12, 31)
    if m["today"]:
        return today, today
    if m["yesterday"]:
        return today - timedelta(days=1), today - timedelta(days=1)
    if m["this_week"]:
        return monday, monday + timedelta(days=6)
    if m["last_week"]:
        return monday - timedelta(days=7), monday - timedelta(days=1)
    if m["this_month"]:
        return today.replace(day=1), month_end(today.year, today.month)
    if m["last_month"]:
        last = today.replace(day=1) - timedelta(days=1)
        return last.replace(day=1), last
    if m["span"]:
        start = span_start(m["span"], today)
        return (start, today) if start else None
    month, day = int(m["month"]), int(m["day"] or 1)
    if m["year"]:
        year = today.year - (m["year"] in ("작년", "지난해"))
        try:
            first = date(year, month, day)
        except ValueError:
            return None
        if first > today:  # "올해 12월"을 11월에 물으면 아직 담은 것이 없다
            return None
    elif not (first := nearest_past(month, day, today)):
        return None
    return (first, first) if m["day"] else (first, month_end(first.year, month))


def find_category(text: str) -> tuple[str, list[tuple[int, int]]]:
    found: dict[str, list[tuple[int, int]]] = {}
    taken: list[tuple[int, int]] = []
    for code, pattern in CATEGORY_RES:
        for m in pattern.finditer(text):
            if any(m.start() < e and s < m.end() for s, e in taken):
                continue
            taken.append(m.span())
            if EXCLUDED_AFTER.search(text[m.end():]):
                continue
            if JOINED_BEFORE.search(text[:m.start()]):
                return "", []
            found.setdefault(code, []).append(m.span())
    for code, pattern in PURPOSE_RES:
        if m := pattern.search(text):
            found.setdefault(code, []).append(m.span("why"))
    if len(found) != 1:
        return "", []
    return next(iter(found.items()))


def find_period(text: str, today: date) -> tuple[tuple[date, date] | None, list[tuple[int, int]]]:
    periods, spans = set(), []
    for m in PERIOD_RE.finditer(text):
        if JOINED_WHEN_BEFORE.search(text[:m.start()]):
            return None, []
        if m["in_bin"] and not m["to_bin"] and not BIN_BEFORE.search(text[:m.start()]):
            continue
        if YEAR_BEFORE.search(text[:m.start()]) or PERIOD_EXCLUDED.search(text[m.end():]):
            continue
        if period := period_of(m, today):
            periods.add(period)
            end = max(m.end(g) for g in m.groupdict() if m[g] and g not in ("to_bin", "in_bin"))
            tail = re.match(rf"\s*[월일]?{WHEN_AT}", text[end:])
            spans.append((m.start(), end + tail.end()))
    if len(periods) != 1:
        return None, []
    return next(iter(periods)), spans


def has_topic(text: str, spans: list[tuple[int, int]]) -> bool:
    chars = list(text)
    for s, e in spans:
        chars[s:e] = " " * (e - s)
    rest = re.sub(rf"({SAVED})\s*({THING})?", r" ", "".join(chars))
    rest = re.sub(r"[?!.,~…ㅋㅎㅠㅜ\"'“”‘’]+", " ", rest)
    tokens = [t for t in rest.split() if not GENERIC.match(t)]
    return any(not re.fullmatch(rf"(?:{BIN}|쪽)?(?:에다가|에다|에서|에는|에|애|으로|로|의|은|는|만|한|된)?", t) for t in tokens)


def read_scope(question: str, today: date) -> Scope:
    text = unicodedata.normalize("NFC", question).strip()
    category, category_spans = find_category(text)
    period, period_spans = find_period(text, today)
    start, end = period or (None, None)
    return Scope(category, start, end, not has_topic(text, category_spans + period_spans))
