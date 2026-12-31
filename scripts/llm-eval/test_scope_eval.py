"""scope_rule.py(범위를 읽는 규칙)와 scope_eval.py(채점)의 시험. 키와 네트워크를 쓰지 않는다.

    python3 -m unittest -v test_scope_eval.py
"""

import unittest
from datetime import date

import scope_eval as se
import scope_rule as sr

TODAY = date(2026, 12, 27)


def read(text, today=TODAY):
    return sr.read_scope(text, today)


def question(category="", start="", end="", listing=False):
    return se.Question("T1", "clear", "질문", category, start, end, listing, "")


class CategoryTest(unittest.TestCase):
    def test_reads_every_full_name(self):
        names = {"맛집·장소": "PLACE", "제품·쇼핑": "SHOPPING", "레시피·생활": "LIFESTYLE", "업무·학습": "WORK_STUDY",
                 "콘텐츠·아티클": "CONTENT", "디자인·아이디어": "DESIGN", "쿠폰·티켓·기프티콘": "BENEFIT", "기타": "ETC"}
        for name, code in names.items():
            self.assertEqual(code, read(f"{name}에 담은 것 알려줘").category, name)

    def test_word_used_as_topic_is_not_a_scope(self):
        for text in ("디자인 시스템 관련 글 있어?", "맛집 추천 글 정리해줘", "담아둔 맛집 보여줘", "디자인에 대한 글 저장한 거"):
            self.assertEqual("", read(text).category, text)

    def test_two_categories_or_exclusion_are_not_read(self):
        for text in ("맛집이랑 쇼핑에 담은 거", "맛집에 담은 거 말고 다른 거", "쇼핑 카테고리 빼고 보여줘"):
            self.assertEqual("", read(text).category, text)


class PeriodTest(unittest.TestCase):
    def assert_period(self, text, start, end, today=TODAY):
        got = read(text, today)
        self.assertEqual((date.fromisoformat(start), date.fromisoformat(end)), (got.start, got.end), text)

    def test_week_starts_on_monday(self):
        self.assert_period("이번 주에 담은 거", "2026-12-21", "2026-12-27")
        self.assert_period("지난주에 담은 거", "2026-12-14", "2026-12-20")
        self.assert_period("이번 주에 담은 거", "2026-12-28", "2027-01-03", date(2026, 12, 28))

    def test_last_month_crosses_year(self):
        self.assert_period("지난달에 담은 거", "2026-12-01", "2026-12-31", date(2027, 1, 5))

    def test_recent_span_includes_today(self):
        self.assert_period("최근 3일 동안 담은 거", "2026-12-25", "2026-12-27")
        self.assert_period("최근 2주간 담은 거", "2026-12-14", "2026-12-27")
        self.assert_period("최근 3개월 동안 담은 거", "2026-02-28", "2026-05-31", date(2026, 5, 31))

    def test_date_without_year_is_nearest_past(self):
        self.assert_period("12월 26일에 담은 거", "2026-12-26", "2026-12-26")
        self.assert_period("12월에 담은 거", "2026-12-01", "2026-12-31", date(2027, 1, 5))

    def test_day_before_yesterday_and_last_weekend(self):
        self.assert_period("그저께 담은 거", "2026-12-25", "2026-12-25")
        self.assert_period("지난 주말에 저장한 카페", "2026-12-19", "2026-12-20")
        self.assert_period("지난 주말에 저장한 카페", "2026-12-26", "2026-12-27", date(2026, 12, 28))

    def test_this_year_and_last_year(self):
        self.assert_period("올해 담은 거", "2026-01-01", "2026-12-31")
        self.assert_period("작년에 담은 거", "2025-01-01", "2025-12-31")
        self.assert_period("작년 11월에 담은 거", "2025-11-01", "2025-11-30")

    def test_from_month_to_month(self):
        self.assert_period("10월부터 11월까지 담은 거", "2026-10-01", "2026-11-30")
        self.assert_period("11월부터 2월까지 담은 거", "2025-11-01", "2026-02-28")
        self.assert_period("12월 1일부터 12월 10일까지 담은 거", "2026-12-01", "2026-12-10")

    def test_saved_item_word_after_period(self):
        self.assert_period("지난주 저장물 보여줘", "2026-12-14", "2026-12-20")
        self.assertTrue(read("지난주 저장물 보여줘").listing)

    def test_word_that_may_be_the_content_needs_a_bin(self):
        self.assert_period("이번 달에 쇼핑에 추가한 거", "2026-12-01", "2026-12-31")
        self.assert_period("쇼핑에 이번 달에 추가한 거", "2026-12-01", "2026-12-31")
        for text in ("이번 달에 정리한 가계부 양식 저장해둔 거", "어제 넣은 청약 결과 확인하는 글", "오늘 추가된 지하철 노선 글"):
            self.assertIsNone(read(text).start, text)

    def test_period_without_saved_word_is_not_read(self):
        for text in ("11월에 올린 영상 찾아줘", "11월에 올린 유튜브 영상 담아둔 거 찾아줘", "올해 유행한 패션 글 담은 거", "작년 거 보여줘",
                     "10월부터 11월까지 열리는 전시 담아둔 거", "지난 주말에 본 영화 글 저장한 거"):
            self.assertIsNone(read(text).start, text)

    def test_excluded_period_is_not_read(self):
        for text in ("지난달에 담은 거 말고 보여줘", "지난달 저장물 빼고 보여줘", "지난달 거 말고 최근 거 보여줘"):
            self.assertIsNone(read(text).start, text)

    def test_year_or_day_that_rule_does_not_know_is_not_cut_off(self):
        for text in ("재작년에 담은 거", "재작년 11월에 담은 거", "2024년 11월에 담은 거", "지난주 금요일에 담은 거", "지지난 주말에 담은 거",
                     "그그저께 담은 거", "엊그제 담은 거", "11월까지 담은 거", "10월부터 담은 거", "작년 10월부터 11월까지 담은 거"):
            self.assertIsNone(read(text).start, text)

    def test_unclear_period_is_not_read(self):
        for text in ("이번 주말 약속인데 담아둔 곳", "지지난주에 담은 거", "12월 1일부터 10일까지 담은 거", "2월 30일에 담은 거",
                     "어제랑 오늘 담은 거", "어제 본 영화 관련해 담은 글", "12월에 가기 좋은 여행지 담아둔 거"):
            self.assertIsNone(read(text).start, text)


class JudgeTest(unittest.TestCase):
    def test_three_verdicts(self):
        week = (date(2026, 12, 21), date(2026, 12, 27))
        both = question("PLACE", "2026-12-21", "2026-12-27")
        self.assertEqual(se.RIGHT, se.judge(both, sr.Scope("PLACE", *week)))
        self.assertEqual(se.MISSED, se.judge(both, sr.Scope("PLACE")))
        self.assertEqual(se.WRONG, se.judge(both, sr.Scope("SHOPPING", *week)))
        self.assertEqual(se.WRONG, se.judge(question(), sr.Scope("PLACE")))
        self.assertEqual(se.WRONG, se.judge(question("PLACE+SHOPPING"), sr.Scope("PLACE")))

    def test_future_end_is_same_as_today(self):
        month = sr.Scope("", date(2026, 12, 1), date(2026, 12, 31))
        self.assertEqual(se.RIGHT, se.judge(question("", "2026-12-01", "2026-12-27"), month))


if __name__ == "__main__":
    unittest.main()
