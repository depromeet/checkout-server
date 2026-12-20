"""category_eval.py에서 키 없이 돌릴 수 있는 부분(프롬프트, 응답 검사, 임베딩 재료, 채점, 판정)의 시험. 네트워크를 쓰지 않는다.

    python3 -m unittest -v test_category_eval.py
"""

import json
import unittest
from pathlib import Path

import category_eval as ce
import eval as ev

CONFIG = ev.load_config()
ROOT = Path(__file__).resolve().parent.parent.parent
ANALYZER = ROOT / "infra" / "src" / "main" / "kotlin" / "com" / "depromeet" / "checkout" / "infra" / "external" / "llm" / "LlmItemAnalyzer.kt"
CATEGORY_KT = ROOT / "core" / "src" / "main" / "kotlin" / "com" / "depromeet" / "checkout" / "core" / "item" / "Category.kt"


def link(id="L01", category="맛집·장소", platform="naver_blog", memo=""):
    return ev.Link(id=id, platform=platform, url="https://example.com", memo=memo, label_category=category,
                   label_keywords=[])


def item(id="L01"):
    return {"id": id, "url": "https://example.com", "title": "제목", "author": "", "description": "", "body": "본문",
            "memo": ""}


class OperationalParityTest(unittest.TestCase):
    """범용 조건(B)이 운영 분석기와 같은 문장을 쓰는지. 운영 코드가 바뀌면 여기서 걸린다."""

    def test_summary_and_keyword_sentences_match_analyzer(self):
        source = ANALYZER.read_text(encoding="utf-8")
        self.assertIn(f'"summary: {ce.OPERATIONAL_SUMMARY}"', source)
        self.assertIn(f'"keywords: {ce.OPERATIONAL_KEYWORDS}"', source)

    def test_category_hints_match_operational_enum(self):
        source = CATEGORY_KT.read_text(encoding="utf-8")
        for c in ce.categories(CONFIG):
            self.assertIn(f'"{c["name"]}",', source)
            self.assertIn(f'"{c["hint"]}"', source)

    def test_every_category_has_a_template(self):
        for c in ce.categories(CONFIG):
            self.assertTrue(ce.template_of(CONFIG, c["name"])["fields"])

    def test_other_template_is_the_generic_summary(self):
        (f,) = ce.template_of(CONFIG, "기타")["fields"]
        self.assertEqual(ce.OPERATIONAL_SUMMARY, f["instruction"])


class ModelChoiceTest(unittest.TestCase):
    def test_run_falls_back_when_primary_key_is_missing(self):
        self.assertEqual("gemini-3.5-flash-lite", ce.pick_model(CONFIG, None, environ={"GEMINI_API_KEY": "x"})["id"])
        self.assertEqual("claude-haiku-5-5", ce.pick_model(CONFIG, None, environ={"ANTHROPIC_API_KEY": "x"})["id"])

    def test_later_steps_pick_the_model_that_has_results(self):
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            self.assertEqual("gemini-3.5-flash-lite", ce.result_model(CONFIG, None, out_root=root)["id"])
            (root / "claude-haiku-5-5").mkdir()
            self.assertEqual("claude-haiku-5-5", ce.result_model(CONFIG, None, out_root=root)["id"])
            self.assertEqual("gemini-3.5-flash-lite", ce.result_model(CONFIG, "gemini-3.5-flash-lite", out_root=root)["id"])


class PromptTest(unittest.TestCase):
    def test_b_asks_generic_summary(self):
        p = ce.prompt_b(CONFIG)
        self.assertIn(ce.OPERATIONAL_SUMMARY, p)
        self.assertIn("category:", p)

    def test_template_prompt_names_category_and_fields(self):
        p = ce.prompt_template(CONFIG, "레시피·생활", with_keywords=False)
        self.assertIn("카테고리는 레시피·생활", p)
        self.assertIn("steps: 핵심 단계 최대 3개", p)
        self.assertNotIn("keywords:", p)
        self.assertIn("keywords:", ce.prompt_template(CONFIG, "레시피·생활", with_keywords=True))

    def test_a2_pred_lists_all_templates(self):
        p = ce.prompt_a2_pred(CONFIG)
        for t in ce.settings(CONFIG)["summary_templates"]:
            self.assertIn(f"summary.{t['id']}", p)


class ParseTest(unittest.TestCase):
    def test_b(self):
        out, reason = ce.parse_output(ce.B, {"category": "기타", "keywords": ["가"], "summary": "요약"}, CONFIG)
        self.assertEqual("", reason)
        self.assertEqual({"summary": "요약"}, out["fields"])
        self.assertIsNone(out["template"])

    def test_rejects_unknown_category(self):
        _, reason = ce.parse_output(ce.B, {"category": "없음", "keywords": [], "summary": ""}, CONFIG)
        self.assertIn("카테고리 밖", reason)

    def test_template_field_type_is_checked(self):
        bad = {"summary": {"what": "방법", "steps": "단계"}}
        _, reason = ce.parse_output(ce.A1_ORACLE, bad, CONFIG, "레시피·생활")
        self.assertIn("steps", reason)

    def test_a2_pred_takes_chosen_template_and_flags_other_filled(self):
        summary = {t["id"]: {f["key"]: [] if f["kind"] == "list" else "" for f in t["fields"]}
                   for t in ce.settings(CONFIG)["summary_templates"]}
        summary["place"]["intro"] = "카페"
        summary["product"]["what"] = "머그컵"
        data = {"category": "맛집·장소", "keywords": ["카페"], "summary": summary}
        out, reason = ce.parse_output(ce.A2_PRED, data, CONFIG)
        self.assertEqual("", reason)
        self.assertEqual("카페", out["fields"]["intro"])
        self.assertTrue(out["other_templates_filled"])

    def test_schema_for_a2_pred_requires_every_template(self):
        s = ce.schema_for(ce.A2_PRED, CONFIG)
        ids = {t["id"] for t in ce.settings(CONFIG)["summary_templates"]}
        self.assertEqual(ids, set(s["properties"]["summary"]["required"]))


class TextTest(unittest.TestCase):
    def test_template_text_joins_filled_fields_without_labels(self):
        t = ce.template_of(CONFIG, "레시피·생활")
        text = ce.summary_text({"what": "김치찌개 끓이는 법", "steps": ["김치 볶기", " ", "물 붓기"]}, t)
        self.assertEqual("김치찌개 끓이는 법\n김치 볶기, 물 붓기", text)

    def test_generic_text_is_summary(self):
        self.assertEqual("요약", ce.summary_text({"summary": " 요약 "}, None))

    def test_document_text_matches_operational_format(self):
        self.assertEqual("요약\n주제어: 가, 나\n메모: 메모", ce.document_text("요약", ["가", "나"], "메모"))
        self.assertEqual("요약", ce.document_text("요약", [], ""))
        self.assertEqual("메모: 메모", ce.document_text("", ["가"], "메모").split("\n")[-1])

    def test_keywords_are_deduped_and_capped_like_operational(self):
        self.assertEqual("요약\n주제어: 가, 나, 다, 라, 마",
                         ce.document_text("요약", [" 가", "가", "나", "", "다", "라", "마", "바"], ""))

    def test_a1_keywords_come_from_stage1_at_scoring(self):
        stage1 = {"output": {"keywords": ["새 주제어"]}}
        self.assertEqual(["새 주제어"], ce.doc_keywords(ce.A1_PRED, {"keywords": None}, stage1))
        self.assertEqual([], ce.doc_keywords(ce.A1_ORACLE, {"keywords": ["옛"]}, None))
        self.assertEqual(["가"], ce.doc_keywords(ce.B, {"keywords": ["가"]}, stage1))

    def test_document_without_summary_or_memo_is_not_embedded(self):
        self.assertIsNone(ce.document_text("  ", ["가"], ""))

    def test_embed_input_uses_title_or_none(self):
        self.assertEqual("title: 제목 | text: 글", ce.embed_input("제목", "글"))
        self.assertEqual("title: none | text: 글", ce.embed_input(" ", "글"))

    def test_over_max_items(self):
        t = ce.template_of(CONFIG, "업무·학습")
        self.assertEqual(1, ce.over_max_items({"points": ["a", "b", "c", "d"], "use": ""}, t))
        self.assertEqual(0, ce.over_max_items({"points": ["a", "b", "c"], "use": ""}, t))


class RunTest(unittest.TestCase):
    def fake(self, responses):
        calls = []

        def call(model, system, user, schema):
            calls.append(system)
            return json.dumps(responses.pop(0), ensure_ascii=False), 10, 5
        return call, calls

    def test_a1_pred_uses_stage1_category_and_keywords(self):
        stage1 = {"output": {"category": "레시피·생활", "keywords": ["김치찌개"]}}
        call, calls = self.fake([{"summary": {"what": "찌개", "steps": []}}])
        row = ce.run_item(ce.A1_PRED, {"id": "m"}, item(), link(category="맛집·장소"), stage1, CONFIG, call=call)
        self.assertEqual("레시피·생활", row["given_category"])
        self.assertIn("카테고리는 레시피·생활", calls[0])
        self.assertEqual(["김치찌개"], row["output"]["keywords"])

    def test_a1_oracle_uses_label_category(self):
        stage1 = {"output": {"category": "레시피·생활", "keywords": ["가"]}}
        fields = {f["key"]: "" for f in ce.template_of(CONFIG, "맛집·장소")["fields"]}
        call, calls = self.fake([{"summary": fields}])
        row = ce.run_item(ce.A1_ORACLE, {"id": "m"}, item(), link(category="맛집·장소"), stage1, CONFIG, call=call)
        self.assertEqual("맛집·장소", row["given_category"])

    def test_a1_pred_without_stage1_is_skipped(self):
        call, calls = self.fake([])
        row = ce.run_item(ce.A1_PRED, {"id": "m"}, item(), link(), None, CONFIG, call=call)
        self.assertIn("skipped", row)
        self.assertEqual([], calls)

    def test_format_error_is_recorded(self):
        def call(model, system, user, schema):
            return "not json", 1, 1
        row = ce.run_item(ce.B, {"id": "m"}, item(), link(), None, CONFIG, call=call)
        self.assertEqual("JSON 아님", row["format_error"])

    def test_retryable_error_waits_and_retries(self):
        answers = [RuntimeError("429 rate_limit"), '{"category": "기타", "keywords": [], "summary": "s"}']

        def call(model, system, user, schema):
            a = answers.pop(0)
            if isinstance(a, Exception):
                raise a
            return a, 1, 1
        slept = []
        row = ce.run_item(ce.B, {"id": "m"}, item(), link(), None, CONFIG, call=call, sleep=slept.append)
        self.assertIn("output", row)
        self.assertEqual(1, len(slept))


class JudgeTest(unittest.TestCase):
    def test_only_filled_fields_are_judged(self):
        t = ce.template_of(CONFIG, "제품·쇼핑")
        user, schema, keys = ce.judge_request(item(), {"what": "머그컵", "features": "", "price": "1만원"}, t)
        self.assertEqual(["what", "price"], keys)
        self.assertIn("price (가격대): 1만원", user)
        self.assertEqual({"what", "price"}, set(schema["required"]))

    def test_nothing_filled_is_not_judged(self):
        self.assertIsNone(ce.judge_request(item(), {"summary": ""}, None))


class ScoreTest(unittest.TestCase):
    def test_missing_gold_counts_as_miss(self):
        s = ce.score_query([("L02", 0.9), ("L03", 0.8)], ["L01", "L03"])
        self.assertTrue(s.hit)
        self.assertEqual(1, s.gold_in_top)
        self.assertEqual(2, s.first_rank)
        none = ce.score_query([("L02", 0.9)], ["L01"])
        self.assertFalse(none.hit)
        self.assertIsNone(none.first_rank)

    def test_search_threshold_and_hits_after(self):
        docs = {"L01": [1.0, 0.0], "L02": [0.0, 1.0]}
        queries = [ce.Query("Q1", "relevant", "", "", ["L01"]), ce.Query("N1", "irrelevant", "", "", [])]
        qv = {"Q1": [1.0, 0.1], "N1": [0.6, 0.8]}
        r = ce.search(docs, qv, queries, ce.B, "chat", "without")
        self.assertAlmostEqual(0.8, r.threshold)
        self.assertEqual(1, r.hits)
        self.assertEqual(1, r.hits_after)
        self.assertEqual(1.0, r.recall)

    def result(self, recall_hits, hits_after):
        """정답 1개짜리 질문 4개. recall_hits개는 상위 5에, hits_after개는 T(0.5)를 넘는다."""
        rel = {}
        for n in range(4):
            sims = [0.9] if n < hits_after else ([0.4] if n < recall_hits else [])
            rel[f"Q{n}"] = ce.QScore(bool(sims), len(sims), 1, 1 if sims else 9, sims, [])
        return ce.SearchResult("x", "chat", "without", 0.5, rel, {}, 10)

    def test_verdict_rules(self):
        b = self.result(2, 2)
        self.assertEqual("이점 있음", ce.verdict(b, self.result(3, 2), (0, 10), (0, 10)))  # 재현율 +25%p
        self.assertEqual("검색은 낫지만 헛채움이 늘어 이점 없음", ce.verdict(b, self.result(3, 2), (0, 10), (1, 10)))
        self.assertEqual("차이 없음", ce.verdict(b, self.result(2, 2), (0, 10), (0, 10)))
        self.assertEqual("범용이 나음", ce.verdict(b, self.result(1, 1), (0, 10), (0, 10)))

    def test_hits_after_margin_is_three_questions(self):
        b = self.result(4, 0)
        self.assertEqual("차이 없음", ce.verdict(b, self.result(4, 2), (0, 1), (0, 1)))
        self.assertEqual("이점 있음", ce.verdict(b, self.result(4, 3), (0, 1), (0, 1)))

    def test_overall(self):
        self.assertEqual("고정 카테고리에 이점 있음", ce.overall("이점 있음", "이점 있음"))
        self.assertEqual("oracle만 이김", ce.overall("차이 없음", "이점 있음"))
        self.assertEqual("차이 없음", ce.overall("차이 없음", "차이 없음"))
        self.assertEqual("범용이 나음", ce.overall("범용이 나음", "차이 없음"))


class HallucTest(unittest.TestCase):
    def test_counts_use_the_same_pool_as_search_verdict(self):
        links = {"L01": link("L01"), "L45": link("L45", platform="instagram")}
        judged = {"L01": {"supported": {"a": False}}, "L45": {"supported": {"summary": True}},
                  "L02x": {"skipped": "요약 없음"}}
        links["L02x"] = link("L02x")
        self.assertEqual((1, 1), ce.halluc_counts(judged, links, "without"))
        self.assertEqual((1, 2), ce.halluc_counts(judged, links, "with"))


class CostTest(unittest.TestCase):
    def test_a1_cost_sums_both_calls(self):
        model = {"price_per_mtok": {"input": 1.0, "output": 2.0}}
        rows = {ce.A1_STAGE1: {"L01": {"input_tokens": 100, "output_tokens": 10, "latency_s": 1.0}},
                ce.A1_PRED: {"L01": {"input_tokens": 200, "output_tokens": 20, "latency_s": 2.0}}}
        st = ce.per_item_cost(rows, model, ce.A1_PRED)
        self.assertEqual(300, st["input"])
        self.assertEqual(3.0, st["latency_mean"])
        self.assertAlmostEqual((300 * 1 + 30 * 2) / 1_000_000 * 1000, st["per_1000"])


class QueriesTest(unittest.TestCase):
    def test_committed_query_set_is_valid(self):
        queries = ce.load_queries()
        ce.check_queries(queries, {l.id: l for l in ev.load_links()})
        self.assertGreaterEqual(len(queries), 30)
        self.assertEqual(len(queries), len({q.id for q in queries}))

    def test_memo_level_gold_is_rejected(self):
        with self.assertRaises(ValueError):
            ce.check_queries([ce.Query("Q", "relevant", "", "", ["L45"])], {"L45": link("L45", platform="instagram")})


class ReviewTest(unittest.TestCase):
    def test_blind_review_hides_condition_and_keeps_key(self):
        texts = {c: {"L01": f"요약-{c}"} for c in ce.SUMMARIES}
        review, key = ce.blind_review([item()], texts)
        self.assertEqual(5, len(review))
        self.assertNotIn("cond", review[0])
        by_code = {k["code"]: k["cond"] for k in key}
        for r in review:
            self.assertEqual(f"요약-{by_code[r['code']]}", r["summary"])
        self.assertEqual(review, ce.blind_review([item()], texts)[0])  # 같은 시드면 같은 순서


if __name__ == "__main__":
    unittest.main()
