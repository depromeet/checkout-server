#!/usr/bin/env python3
"""카테고리별 요약 템플릿과 범용 요약의 검색 정확도 비교 (#288).

같은 링크 50개를 다섯 가지 방식으로 요약하고, 운영 임베딩 재료 형식으로 임베딩해 질문 33개로 검색한다.
범용 요약(B)은 커스텀 카테고리가 받게 될 요약이다. 결과 해석, 판정 기준, 실행 방법은 docs/llm-evaluation.md 11절에 있다.

    python3 category_eval.py keys                 필요한 키 환경변수가 있는지 확인. 값은 출력하지 않는다
    python3 category_eval.py run   [--model ID]   요약을 만든다. out/category/<모델>/<조건>.jsonl. 끝난 행은 다시 부르지 않는다
    python3 category_eval.py judge [--model ID]   요약 칸마다 원문에 근거가 있는지 LLM이 판정한다 (보조 지표)
    python3 category_eval.py embed [--model ID]   임베딩을 받아 .cache/embeddings/에 저장 (GEMINI_API_KEY)
    python3 category_eval.py score [--model ID]   표 출력, 판정, out/category/<모델>/에 리뷰 CSV 저장

입력은 eval.py fetch가 만든 .cache/<링크>.json을 쓴다. 없으면 먼저 `python3 eval.py fetch`를 실행한다.
API 키는 환경변수로만 읽고, 값은 출력하지 않는다.
"""

from __future__ import annotations

import argparse
import csv
import json
import os
import random
import statistics
import sys
import time
from dataclasses import dataclass, field
from pathlib import Path

import embed_eval as ee
import eval as ev

QUERIES_CSV = ev.ROOT / "docs" / "llm-evaluation" / "category-queries.csv"
OUT_ROOT = ev.OUT_DIR / "category"

# 조건. A1은 1차(카테고리·주제어)를 oracle과 predicted가 함께 쓴다.
B = "b"
A1_STAGE1 = "a1-stage1"
A1_ORACLE = "a1-oracle"
A1_PRED = "a1-pred"
A2_ORACLE = "a2-oracle"
A2_PRED = "a2-pred"
SUMMARIES = (B, A1_ORACLE, A1_PRED, A2_ORACLE, A2_PRED)  # 요약 하나를 만드는 조건
CALLS = (B, A1_STAGE1, A1_ORACLE, A1_PRED, A2_ORACLE, A2_PRED)  # 호출 단위
NAMES = {B: "B 범용", A1_ORACLE: "A1 2단계 · 정답 카테고리", A1_PRED: "A1 2단계 · 모델 카테고리",
         A2_ORACLE: "A2 1회 · 정답 카테고리", A2_PRED: "A2 1회 · 모델 카테고리", A1_STAGE1: "A1 1차"}
POOLS = ("with", "without")  # 내용 없는 저장물(링크 + 메모 수준)을 넣음 / 뺌
POOL_NAMES = {"with": "넣음", "without": "뺌"}
DECISION_POOL = "without"  # 운영은 요약·메모가 없는 저장물을 임베딩하지 않으므로 뺀 쪽으로 판정한다
TOP_K = ee.TOP_K

# 판정 기준 (docs/llm-evaluation.md 11절, 실행 전에 확정)
RECALL_MARGIN = 0.05
HITS_AFTER_MARGIN = 3

OPERATIONAL_SUMMARY = "무엇에 관한 링크인지 두 문장 이내. 정보가 부족하면 아는 만큼만 쓰고 지어내지 않는다."
OPERATIONAL_KEYWORDS = "나중에 검색할 때 쓸 핵심 주제어 3~5개. 고유명사(가게, 장소, 제품, 사람 이름)를 우선한다."
HEADER = "사용자가 나중에 다시 쓰려고 저장한 링크를 정리한다. 주어진 정보만 근거로 아래를 한국어로 만든다.\n"


# ---------- 설정 ----------

def settings(config: dict) -> dict:
    return config["category_eval"]


def categories(config: dict) -> list[dict]:
    return settings(config)["operational_categories"]


def template_of(config: dict, category: str) -> dict:
    for t in settings(config)["summary_templates"]:
        if t["category"] == category:
            return t
    raise ValueError(f"템플릿 없는 카테고리: {category}")


def model_config(config: dict, model_id: str) -> dict:
    for m in config["models"]:
        if m["id"] == model_id:
            return m
    raise SystemExit(f"config.json에 없는 모델: {model_id}")


def pick_model(config: dict, wanted: str | None, environ=os.environ) -> dict:
    """지정이 없으면 기본 모델, 그 키가 없으면 대체 모델. 키 값은 비었는지만 본다."""
    s = settings(config)
    if wanted:
        return model_config(config, wanted)
    primary = model_config(config, s["model"])
    if environ.get(primary["key_env"]):
        return primary
    return model_config(config, s["fallback_model"])


def result_model(config: dict, wanted: str | None, out_root: Path | None = None) -> dict:
    """judge · embed · score가 읽을 요약 모델. 키가 아니라 결과가 있는지로 고른다(임베딩만 할 때는 요약 키를 넘기지 않으므로)."""
    s = settings(config)
    if wanted:
        return model_config(config, wanted)
    root = out_root or OUT_ROOT
    primary = model_config(config, s["model"])
    return primary if (root / primary["id"]).exists() else model_config(config, s["fallback_model"])


def pick_judge(config: dict, environ=os.environ) -> dict:
    s = settings(config)
    judge = model_config(config, s["judge_model"])
    return judge if environ.get(judge["key_env"]) else model_config(config, s["judge_fallback_model"])


# ---------- 프롬프트 ----------

def category_block(config: dict) -> str:
    cats = "\n".join(f"- {c['name']}: {c['hint']}" for c in categories(config))
    return ("category: 다음 중 하나만 고른다. 형식(영상·이미지)이나 주제가 아니라, 저장한 사람이 나중에 이 링크로 할 일"
            "(가 보기, 사기, 생활에서 따라 하기, 일·공부에 쓰기, 참고하기, 혜택 쓰기)로 고른다. "
            "할 일 없이 읽거나 보고 끝나는 것만 콘텐츠·아티클로 고른다. 제목보다 실제 내용을 따른다.\n" + cats + "\n")


def field_lines(template: dict) -> str:
    return "\n".join(f"  - {f['key']}: {f['instruction']}" for f in template["fields"])


EMPTY_RULE = "주어진 정보에 근거가 없는 칸은 빈 값으로 두고 추측하지 않는다."


def prompt_b(config: dict) -> str:
    return (HEADER + category_block(config) + f"summary: {OPERATIONAL_SUMMARY}\n" + f"keywords: {OPERATIONAL_KEYWORDS}")


def prompt_a1_stage1(config: dict) -> str:
    return HEADER + category_block(config) + f"keywords: {OPERATIONAL_KEYWORDS}"


def prompt_template(config: dict, category: str, with_keywords: bool) -> str:
    """카테고리를 알려 주고 그 템플릿으로 요약한다. A1 2차(주제어 없음)와 A2 정답 카테고리(주제어 있음)."""
    t = template_of(config, category)
    text = HEADER + f"이 링크의 카테고리는 {category}이다.\n"
    if with_keywords:
        text += f"keywords: {OPERATIONAL_KEYWORDS}\n"
    return text + f"summary: 아래 칸을 채운다. {EMPTY_RULE}\n" + field_lines(t)


def prompt_a2_pred(config: dict) -> str:
    lines = []
    for t in settings(config)["summary_templates"]:
        lines.append(f"- {t['category']} → summary.{t['id']}\n" + field_lines(t))
    return (HEADER + category_block(config) + f"keywords: {OPERATIONAL_KEYWORDS}\n"
            f"summary: 고른 category의 칸만 채우고 다른 카테고리의 칸은 모두 빈 값으로 둔다. {EMPTY_RULE}\n"
            + "\n".join(lines))


# ---------- 응답 스키마와 검사 ----------

def field_schema(f: dict) -> dict:
    return {"type": "array", "items": {"type": "string"}} if f["kind"] == "list" else {"type": "string"}


def template_schema(t: dict) -> dict:
    return {"type": "object", "properties": {f["key"]: field_schema(f) for f in t["fields"]},
            "required": [f["key"] for f in t["fields"]], "additionalProperties": False}


def keywords_schema() -> dict:
    return {"type": "array", "items": {"type": "string"}}


def obj(props: dict) -> dict:
    return {"type": "object", "properties": props, "required": list(props), "additionalProperties": False}


def schema_for(cond: str, config: dict, category: str | None = None) -> dict:
    names = [c["name"] for c in categories(config)]
    cat = {"type": "string", "enum": names}
    if cond == B:
        return obj({"category": cat, "keywords": keywords_schema(), "summary": {"type": "string"}})
    if cond == A1_STAGE1:
        return obj({"category": cat, "keywords": keywords_schema()})
    if cond in (A1_ORACLE, A1_PRED):
        return obj({"summary": template_schema(template_of(config, category))})
    if cond == A2_ORACLE:
        return obj({"keywords": keywords_schema(), "summary": template_schema(template_of(config, category))})
    if cond == A2_PRED:
        all_t = {t["id"]: template_schema(t) for t in settings(config)["summary_templates"]}
        return obj({"category": cat, "keywords": keywords_schema(), "summary": obj(all_t)})
    raise ValueError(cond)


def check_fields(values: object, t: dict) -> str:
    if not isinstance(values, dict):
        return "summary가 객체가 아님"
    for f in t["fields"]:
        v = values.get(f["key"])
        if f["kind"] == "list":
            if not isinstance(v, list) or not all(isinstance(x, str) for x in v):
                return f"summary.{f['key']} 목록 아님"
        elif not isinstance(v, str):
            return f"summary.{f['key']} 문자열 아님"
    return ""


def check_keywords(data: dict) -> str:
    kw = data.get("keywords")
    if not isinstance(kw, list) or not all(isinstance(k, str) for k in kw):
        return "keywords 목록 아님"
    return ""


def parse_output(cond: str, data: object, config: dict, category: str | None = None) -> tuple[dict | None, str]:
    """(정리한 결과, 형식 오류 이유). 결과는 category, keywords, fields(칸 → 값), template(카테고리 이름 또는 None)."""
    if not isinstance(data, dict):
        return None, "객체가 아님"
    names = {c["name"] for c in categories(config)}
    if cond in (B, A1_STAGE1, A2_PRED) and data.get("category") not in names:
        return None, f"카테고리 밖: {data.get('category')!r}"
    if cond not in (A1_ORACLE, A1_PRED):  # A1 2차는 주제어를 받지 않는다
        reason = check_keywords(data)
        if reason:
            return None, reason
    if cond == B:
        if not isinstance(data.get("summary"), str):
            return None, "summary 문자열 아님"
        return {"category": data["category"], "keywords": data["keywords"], "fields": {"summary": data["summary"]},
                "template": None}, ""
    if cond == A1_STAGE1:
        return {"category": data["category"], "keywords": data["keywords"], "fields": {}, "template": None}, ""
    if cond == A2_PRED:
        chosen = data["category"]
        t = template_of(config, chosen)
        summary = data.get("summary")
        if not isinstance(summary, dict):
            return None, "summary가 객체가 아님"
        reason = check_fields(summary.get(t["id"]), t)
        if reason:
            return None, reason
        others_filled = any(has_value(v) for tid, vals in summary.items() if tid != t["id"] and isinstance(vals, dict)
                            for v in vals.values())
        return {"category": chosen, "keywords": data["keywords"], "fields": summary[t["id"]], "template": chosen,
                "other_templates_filled": others_filled}, ""
    t = template_of(config, category)
    reason = check_fields(data.get("summary"), t)
    if reason:
        return None, reason
    return {"category": category, "keywords": data.get("keywords"), "fields": data["summary"], "template": category}, ""


def has_value(v: object) -> bool:
    if isinstance(v, list):
        return any(isinstance(x, str) and x.strip() for x in v)
    return isinstance(v, str) and bool(v.strip())


def over_max_items(fields: dict, t: dict | None) -> int:
    """목록 칸이 최대 개수를 넘은 수. 형식 오류로 치지 않고 모양 지표로 센다."""
    if not t:
        return 0
    return sum(1 for f in t["fields"] if f["kind"] == "list" and f.get("max_items")
               and len([x for x in fields.get(f["key"], []) if x.strip()]) > f["max_items"])


# ---------- 임베딩 재료 ----------

def summary_text(fields: dict, t: dict | None) -> str:
    """요약 글. 범용은 그대로, 템플릿은 빈 칸을 빼고 칸 값을 줄바꿈으로 이어 붙인다(칸 이름은 넣지 않는다)."""
    if t is None:
        return (fields.get("summary") or "").strip()
    parts = []
    for f in t["fields"]:
        v = fields.get(f["key"])
        if f["kind"] == "list":
            items = [x.strip() for x in v or [] if x.strip()]
            if items:
                parts.append(", ".join(items))
        elif isinstance(v, str) and v.strip():
            parts.append(v.strip())
    return "\n".join(parts)


MAX_KEYWORDS = 5  # 운영 LlmItemAnalyzer.MAX_KEYWORDS


def operational_keywords(keywords: list[str]) -> list[str]:
    """운영이 저장하는 주제어: 앞뒤 공백을 지우고, 빈 값을 빼고, 중복을 빼고, 앞에서 5개."""
    return list(dict.fromkeys(k.strip() for k in keywords if k.strip()))[:MAX_KEYWORDS]


def document_text(summary: str, keywords: list[str], memo: str) -> str | None:
    """운영 EmbedJobHandler.documentText와 같은 형식. 요약도 메모도 없으면 임베딩하지 않는다."""
    summary, memo = summary.strip(), memo.strip()
    if not summary and not memo:
        return None
    kws = operational_keywords(keywords)
    lines = [summary] if summary else []
    if kws:
        lines.append("주제어: " + ", ".join(kws))
    if memo:
        lines.append(f"메모: {memo}")
    return "\n".join(lines)


def embed_input(title: str, text: str) -> str:
    """운영 GeminiEmbeddingClient의 문서 형식."""
    return f"title: {title.strip() or 'none'} | text: {text}"


# ---------- 호출 ----------

def call_once(model: dict, system: str, user: str, schema: dict, call=ev.call_model) -> dict:
    started = time.monotonic()
    try:
        text, tin, tout = call(model, system, user, schema)
    except Exception as e:  # noqa: BLE001 - 한 건의 실패는 기록하고 다음으로 간다
        return {"api_error": f"{type(e).__name__}: {e}", "latency_s": round(time.monotonic() - started, 2)}
    return {"raw": text, "input_tokens": tin, "output_tokens": tout, "latency_s": round(time.monotonic() - started, 2)}


def call_with_retry(model: dict, system: str, user: str, schema: dict, call=ev.call_model, sleep=time.sleep,
                    max_retries: int = 5) -> dict:
    res = call_once(model, system, user, schema, call=call)
    for _ in range(max_retries):
        error = res.get("api_error", "")
        if not ev.is_retryable(error):
            break
        wait = ev.retry_delay_s(error)
        print(f"{model['id']} {error[:40]}…, {wait:.0f}초 뒤 다시 부른다")
        sleep(wait)
        res = call_once(model, system, user, schema, call=call)
    return res


def request_for(cond: str, item: dict, link: ev.Link, stage1: dict | None, config: dict) -> tuple[str, dict, str] | None:
    """(시스템 프롬프트, 스키마, 넣은 카테고리). A1 모델 카테고리는 1차 결과가 없으면 None."""
    if cond == B:
        return prompt_b(config), schema_for(B, config), ""
    if cond == A1_STAGE1:
        return prompt_a1_stage1(config), schema_for(A1_STAGE1, config), ""
    if cond == A2_PRED:
        return prompt_a2_pred(config), schema_for(A2_PRED, config), ""
    if cond in (A1_ORACLE, A2_ORACLE):
        category = link.label_category
    else:  # A1_PRED
        if not stage1 or not stage1.get("output"):
            return None
        category = stage1["output"]["category"]
    with_kw = cond == A2_ORACLE
    return prompt_template(config, category, with_kw), schema_for(cond, config, category), category


def run_item(cond: str, model: dict, item: dict, link: ev.Link, stage1: dict | None, config: dict,
             call=ev.call_model, sleep=time.sleep) -> dict:
    row = {"id": item["id"], "cond": cond, "model": model["id"]}
    req = request_for(cond, item, link, stage1, config)
    if req is None:
        row["skipped"] = "A1 1차 결과 없음"
        return row
    system, schema, category = req
    if category:
        row["given_category"] = category
    row.update(call_with_retry(model, system, ev.user_prompt(item), schema, call=call, sleep=sleep))
    if "raw" not in row:
        return row
    try:
        data = json.loads(row["raw"])
    except json.JSONDecodeError:
        row["format_error"] = "JSON 아님"
        return row
    out, reason = parse_output(cond, data, config, category or None)
    if reason:
        row["format_error"] = reason
    else:
        if cond in (A1_ORACLE, A1_PRED) and stage1 and stage1.get("output"):
            out["keywords"] = stage1["output"]["keywords"]  # A1의 주제어는 1차에서 뽑는다
        row["output"] = out
    return row


# ---------- 파일 ----------

def out_dir(model_id: str) -> Path:
    return OUT_ROOT / model_id


def read_rows(path: Path) -> dict[str, dict]:
    if not path.exists():
        return {}
    rows = [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]
    return {r["id"]: r for r in rows}


def write_rows(path: Path, rows: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows), encoding="utf-8")


def load_items() -> list[dict]:
    return [json.loads((ev.CACHE_DIR / f"{l.id}.json").read_text(encoding="utf-8")) for l in ev.load_links()
            if (ev.CACHE_DIR / f"{l.id}.json").exists()]


def is_done(row: dict | None) -> bool:
    return bool(row) and not row.get("api_error") and not row.get("skipped")


# ---------- 요약 품질 판정 (LLM, 보조) ----------

JUDGE_PROMPT = (
    "링크 요약을 검수한다. '원문'은 요약을 만든 모델이 받은 정보 전부다. 요약의 칸마다, 칸에 쓴 내용이 원문에 "
    "근거가 있는지 판정한다. 원문에 없는 사실(이름, 장소, 가격, 기간, 단계, 수치 등)을 하나라도 덧붙였으면 "
    "supported=false다. 원문 내용을 줄이거나 바꿔 말한 것, '알 수 없다'처럼 정보가 없다고 밝힌 것은 supported=true다."
)


def judge_request(item: dict, fields: dict, t: dict | None) -> tuple[str, dict, list[str]] | None:
    """(사용자 프롬프트, 스키마, 판정할 칸). 채운 칸만 본다. 채운 칸이 없으면 None."""
    keys = [k for k, v in fields.items() if has_value(v)]
    if not keys:
        return None
    labels = {f["key"]: f["label"] for f in t["fields"]} if t else {"summary": "요약"}
    shown = "\n".join(f"- {k} ({labels.get(k, k)}): {', '.join(v) if isinstance(v, list) else v}"
                      for k, v in fields.items() if k in keys)
    user = f"원문:\n{ev.user_prompt(item)}\n\n요약의 칸:\n{shown}"
    schema = obj({k: obj({"supported": {"type": "boolean"}}) for k in keys})
    return user, schema, keys


# ---------- 채점 ----------

@dataclass
class Query:
    id: str
    kind: str
    keyword_query: str
    chat_query: str
    gold_ids: list[str]

    def text(self, style: str) -> str:
        return self.keyword_query if style == "keyword" else self.chat_query


def load_queries(path: Path = QUERIES_CSV) -> list[Query]:
    with path.open(encoding="utf-8", newline="") as f:
        return [Query(r["id"], r["kind"], r["keyword_query"].strip(), r["chat_query"].strip(),
                      ev.split_keywords(r["gold_ids"])) for r in csv.DictReader(f)]


def check_queries(queries: list[Query], links: dict[str, ev.Link]) -> None:
    """정답은 내용을 받는 수준(자동 정리 · 부분 자동)의 링크만 쓴다. 9절과 같은 규칙이다."""
    for q in queries:
        if q.kind not in ("relevant", "irrelevant"):
            raise ValueError(f"{q.id}: 모르는 종류 {q.kind}")
        if (q.kind == "relevant") != bool(q.gold_ids):
            raise ValueError(f"{q.id}: 정답 있음 질문에만 정답을 적는다")
        for g in q.gold_ids:
            if g not in links:
                raise ValueError(f"{q.id}: 링크 세트에 없는 정답 {g}")
            if links[g].level == "memo":
                raise ValueError(f"{q.id}: 링크 + 메모 수준은 정답에 넣지 않는다 ({g})")


@dataclass
class QScore:
    hit: bool
    gold_in_top: int
    gold_total: int
    first_rank: int | None  # 정답이 검색 대상에 하나도 없으면 None
    gold_top_sims: list[float]
    top: list[tuple[str, float]]


def score_query(ranking: list[tuple[str, float]], gold_ids: list[str], k: int = TOP_K) -> QScore:
    """9절 채점과 같다. 다만 요약이 없어 검색 대상에서 빠진 정답은 못 찾은 것으로 친다."""
    ranks = {i: n for n, (i, _) in enumerate(ranking, start=1)}
    top = ranking[:k]
    gold_top_sims = [s for i, s in top if i in gold_ids]
    present = [ranks[g] for g in gold_ids if g in ranks]
    return QScore(bool(gold_top_sims), len(gold_top_sims), len(gold_ids), min(present) if present else None,
                  gold_top_sims, top)


@dataclass
class SearchResult:
    cond: str
    style: str
    pool: str
    threshold: float
    relevant: dict[str, QScore]
    irrelevant: dict[str, list[tuple[str, float]]]
    pool_size: int

    @property
    def hits(self) -> int:
        return sum(s.hit for s in self.relevant.values())

    @property
    def hits_after(self) -> int:
        return sum(any(x > self.threshold for x in s.gold_top_sims) for s in self.relevant.values())

    @property
    def recall(self) -> float:
        return sum(s.gold_in_top / s.gold_total for s in self.relevant.values()) / len(self.relevant)

    @property
    def gold_above(self) -> tuple[int, int]:
        return (sum(sum(x > self.threshold for x in s.gold_top_sims) for s in self.relevant.values()),
                sum(s.gold_total for s in self.relevant.values()))


def search(doc_vecs: dict[str, list[float]], query_vecs: dict[str, list[float]], queries: list[Query], cond: str,
           style: str, pool: str) -> SearchResult:
    relevant, irrelevant = {}, {}
    for q in queries:
        ranking = ee.rank(query_vecs[q.id], doc_vecs)
        if q.kind == "relevant":
            relevant[q.id] = score_query(ranking, q.gold_ids)
        else:
            irrelevant[q.id] = ranking
    threshold = max(r[0][1] for r in irrelevant.values())
    return SearchResult(cond, style, pool, threshold, relevant, irrelevant, len(doc_vecs))


def verdict(b: SearchResult, a: SearchResult, b_halluc: tuple[int, int], a_halluc: tuple[int, int]) -> str:
    """A가 B보다 나은지. 11절 판정 기준. 헛채움은 (헛채움 저장물 수, 판정한 저장물 수)."""
    recall_diff = a.recall - b.recall
    after_diff = a.hits_after - b.hits_after
    better = recall_diff >= RECALL_MARGIN or after_diff >= HITS_AFTER_MARGIN
    worse = -recall_diff >= RECALL_MARGIN or -after_diff >= HITS_AFTER_MARGIN
    no_more_halluc = rate(*a_halluc) <= rate(*b_halluc)
    if better and no_more_halluc:
        return "이점 있음"
    if better:
        return "검색은 낫지만 헛채움이 늘어 이점 없음"
    if worse:
        return "범용이 나음"
    return "차이 없음"


def overall(pred: str, oracle: str) -> str:
    if pred == "이점 있음":
        return "고정 카테고리에 이점 있음"
    if oracle == "이점 있음":
        return "oracle만 이김"
    if pred == "범용이 나음":
        return "범용이 나음"
    return "차이 없음"


def rate(n: int, d: int) -> float:
    return n / d if d else 0.0


def query_category(q: Query, links: dict[str, ev.Link]) -> str:
    cats = {links[g].label_category for g in q.gold_ids}
    return cats.pop() if len(cats) == 1 else "여러 카테고리"


# ---------- 비용 ----------

def per_item_cost(rows_by_cond: dict[str, dict[str, dict]], model: dict, cond: str) -> dict:
    """저장물 1개당 입력·출력 토큰, 지연(평균·p95), 1,000건당 비용. A1은 1차와 2차의 합."""
    parts = [A1_STAGE1, cond] if cond in (A1_ORACLE, A1_PRED) else [cond]
    ids = set.intersection(*[{i for i, r in rows_by_cond.get(p, {}).items() if "input_tokens" in r} for p in parts])
    if not ids:
        return {"n": 0}
    tin = [sum(rows_by_cond[p][i]["input_tokens"] for p in parts) for i in ids]
    tout = [sum(rows_by_cond[p][i]["output_tokens"] for p in parts) for i in ids]
    lat = sorted(sum(rows_by_cond[p][i]["latency_s"] for p in parts) for i in ids)
    cost = ev.cost_usd(model, sum(tin), sum(tout))
    return {"n": len(ids), "input": statistics.mean(tin), "output": statistics.mean(tout),
            "latency_mean": statistics.mean(lat), "latency_p95": lat[min(len(lat) - 1, int(len(lat) * 0.95))],
            "per_1000": None if cost is None else cost / len(ids) * 1000}


# ---------- 사람 평가용 리뷰 ----------

def blind_review(items: list[dict], texts: dict[str, dict[str, str]], seed: int = 288) -> tuple[list[dict], list[dict]]:
    """(리뷰 행, 조건 대응표). 저장물마다 조건 순서를 섞고 X1~X5로 가린다."""
    rng = random.Random(seed)
    review, key = [], []
    for item in items:
        conds = [c for c in SUMMARIES if texts.get(c, {}).get(item["id"])]
        rng.shuffle(conds)
        for n, c in enumerate(conds, start=1):
            code = f"X{n}"
            review.append({"id": item["id"], "title": item.get("title", ""), "url": item["url"], "code": code,
                           "summary": texts[c][item["id"]], "usefulness_1_5": "", "note": ""})
            key.append({"id": item["id"], "code": code, "cond": c})
    return review, key


# ---------- 명령 ----------

def needed_keys(model: dict, judge: dict) -> list[str]:
    return sorted({model["key_env"], judge["key_env"], ee.KEY_ENV})


def cmd_keys(args, config) -> int:
    model, judge = pick_model(config, args.model), pick_judge(config)
    print(f"요약 모델: {model['id']}, 판정 모델: {judge['id']}, 임베딩: {ee.MODEL}")
    missing = [k for k in needed_keys(model, judge) if not os.environ.get(k)]
    if missing:
        print("비어 있는 환경변수: " + ", ".join(missing))
        return 2
    print("필요한 키 환경변수가 모두 있다")
    return 0


def cmd_run(args, config) -> int:
    model = pick_model(config, args.model)
    if not os.environ.get(model["key_env"]):
        print(f"{model['key_env']}가 비어 있어 실행하지 않는다")
        return 2
    if model["id"] != settings(config)["model"]:
        print(f"기본 모델({settings(config)['model']}) 대신 {model['id']}로 돌린다. 11절 결과에 적는다")
    items = load_items()
    if not items:
        print("입력이 없다. 먼저 `python3 eval.py fetch`를 실행한다.")
        return 2
    links = {l.id: l for l in ev.load_links()}
    d = out_dir(model["id"])
    done = {c: read_rows(d / f"{c}.jsonl") for c in CALLS}
    for cond in CALLS:  # A1 1차가 A1 모델 카테고리보다 먼저 돈다
        rows = []
        for item in items:
            prev = done[cond].get(item["id"])
            if is_done(prev):
                rows.append(prev)
                continue
            row = run_item(cond, model, item, links[item["id"]], done[A1_STAGE1].get(item["id"]), config)
            rows.append(row)
            done[cond][item["id"]] = row
            print(f"{model['id']} {cond} {item['id']} "
                  f"{row.get('api_error') or row.get('format_error') or row.get('skipped') or 'ok'}")
            write_rows(d / f"{cond}.jsonl", rows + [r for i, r in done[cond].items() if i not in {x['id'] for x in rows}])
        write_rows(d / f"{cond}.jsonl", rows)
    return 0


def cmd_judge(args, config) -> int:
    model = result_model(config, args.model)
    judge = pick_judge(config)
    if not os.environ.get(judge["key_env"]):
        print(f"{judge['key_env']}가 비어 있어 실행하지 않는다")
        return 2
    items = {i["id"]: i for i in load_items()}
    d = out_dir(model["id"])
    for cond in SUMMARIES:
        rows = read_rows(d / f"{cond}.jsonl")
        path = d / f"judge-{cond}.jsonl"
        done = read_rows(path)
        result = []
        for lid, row in rows.items():
            if is_done(done.get(lid)) and done[lid].get("source_raw") == row.get("raw"):
                result.append(done[lid])
                continue
            out = row.get("output")
            entry = {"id": lid, "cond": cond, "judge": judge["id"], "source_raw": row.get("raw")}
            req = judge_request(items[lid], out["fields"], template_or_none(config, out)) if out else None
            if req is None:
                entry["skipped"] = "채운 칸 없음" if out else "요약 없음"
                result.append(entry)
                continue
            user, schema, keys = req
            res = call_with_retry(judge, JUDGE_PROMPT, user, schema)
            entry.update(res)
            if "raw" in res:
                try:
                    data = json.loads(res["raw"])
                    entry["supported"] = {k: bool(data[k]["supported"]) for k in keys}
                except (json.JSONDecodeError, KeyError, TypeError):
                    entry["format_error"] = "판정 형식 오류"
            result.append(entry)
            print(f"judge {cond} {lid} {entry.get('api_error') or entry.get('format_error') or 'ok'}")
            write_rows(path, result)
        write_rows(path, result)
    return 0


def template_or_none(config: dict, out: dict) -> dict | None:
    return template_of(config, out["template"]) if out.get("template") else None


def build_docs(config: dict, model_id: str) -> tuple[dict[str, dict[str, str]], dict[str, dict[str, dict]]]:
    """(조건 → 링크 → 임베딩 입력, 조건 → 링크 → 결과 행)."""
    items = {i["id"]: i for i in load_items()}
    links = {l.id: l for l in ev.load_links()}
    d = out_dir(model_id)
    rows_by_cond = {c: read_rows(d / f"{c}.jsonl") for c in CALLS}
    docs = {}
    for cond in SUMMARIES:
        docs[cond] = {}
        for lid, row in rows_by_cond[cond].items():
            out = row.get("output")
            if not out:
                continue
            keywords = doc_keywords(cond, out, rows_by_cond[A1_STAGE1].get(lid))
            text = document_text(summary_text(out["fields"], template_or_none(config, out)), keywords, links[lid].memo)
            if text is not None:
                docs[cond][lid] = embed_input(items[lid].get("title", ""), text)
    return docs, rows_by_cond


def doc_keywords(cond: str, out: dict, stage1: dict | None) -> list[str]:
    """임베딩에 쓸 주제어. A1은 채점할 때 1차 결과에서 읽는다(1차만 다시 돌린 경우에도 맞게)."""
    if cond in (A1_ORACLE, A1_PRED):
        return (stage1 or {}).get("output", {}).get("keywords") or []
    return out.get("keywords") or []


def halluc_counts(judged: dict[str, dict], links: dict[str, ev.Link], pool: str) -> tuple[int, int]:
    """(헛채움 저장물 수, 판정한 저장물 수). 검색 판정과 같은 검색 대상(pool)으로 센다."""
    js = [j for lid, j in judged.items() if "supported" in j and (pool == "with" or links[lid].level != "memo")]
    return sum(not all(j["supported"].values()) for j in js), len(js)


def query_inputs(queries: list[Query]) -> dict[tuple[str, str], str]:
    return {(q.id, s): f"task: search result | query: {q.text(s)}" for q in queries for s in ee.STYLES}


def cmd_embed(args, config) -> int:
    if ee.require_key() != 0:
        return 2
    model = result_model(config, args.model)
    docs, _ = build_docs(config, model["id"])
    texts = [t for c in SUMMARIES for t in docs[c].values()] + list(query_inputs(load_queries()).values())
    cache = ee.EmbeddingCache(ee.EMBED_CACHE_DIR, ee.MODEL, settings(config)["embedding_dim"])
    before = cache.load()
    new = [t for t in dict.fromkeys(texts) if t not in before]
    cache.embed(texts, ee.with_retry(ee.gemini_embed))
    print(f"문장 {len(set(texts))}개, 새로 받은 것 {len(new)}개")
    return 0


def pct(n: int, d: int) -> str:
    return f"{n / d * 100:.0f}% ({n}/{d})" if d else "—"


def cmd_score(args, config) -> int:
    model = result_model(config, args.model)
    links = {l.id: l for l in ev.load_links()}
    queries = load_queries()
    check_queries(queries, links)
    docs, rows_by_cond = build_docs(config, model["id"])
    if not any(docs.values()):
        print("결과가 없다. run을 먼저 실행한다")
        return 2
    vecs = ee.EmbeddingCache(ee.EMBED_CACHE_DIR, ee.MODEL, settings(config)["embedding_dim"]).load()
    qin = query_inputs(queries)
    missing = [t for c in SUMMARIES for t in docs[c].values() if t not in vecs] + [t for t in qin.values() if t not in vecs]
    if missing:
        print(f"임베딩이 {len(missing)}개 없다. embed를 먼저 실행한다")
        return 2
    d = out_dir(model["id"])
    judged = {c: read_rows(d / f"judge-{c}.jsonl") for c in SUMMARIES}
    items = load_items()
    out = [f"# #288 결과 · 요약 모델 {model['id']} · 임베딩 {ee.MODEL} {settings(config)['embedding_dim']}차원", ""]

    # 형식
    out += ["## 형식과 모양", "", "| 조건 | 성공 | 형식 오류 | API 오류 | 건너뜀 | 요약 길이 평균(자) | 길이 표준편차 | 목록 칸 개수 초과 | 다른 카테고리 칸 채움 |",
            "| --- | --- | --- | --- | --- | --- | --- | --- | --- |"]
    texts_by_cond = {}
    for c in SUMMARIES:
        rows = list(rows_by_cond[c].values())
        ok = [r for r in rows if r.get("output")]
        texts = {r["id"]: summary_text(r["output"]["fields"], template_or_none(config, r["output"])) for r in ok}
        texts_by_cond[c] = texts
        lens = [len(t) for t in texts.values()]
        over = sum(over_max_items(r["output"]["fields"], template_or_none(config, r["output"])) > 0 for r in ok)
        others = sum(bool(r["output"].get("other_templates_filled")) for r in ok)
        out.append(f"| {NAMES[c]} | {len(ok)}/{len(rows)} | {sum(bool(r.get('format_error')) for r in rows)} "
                   f"| {sum(bool(r.get('api_error')) for r in rows)} | {sum(bool(r.get('skipped')) for r in rows)} "
                   f"| {statistics.mean(lens):.0f} | {statistics.pstdev(lens):.0f} | {over} "
                   f"| {others if c == A2_PRED else '—'} |" if lens else f"| {NAMES[c]} | 0/{len(rows)} | | | | | | | |")

    # 분류 정확도 (모델이 고른 조건)
    out += ["", "## 카테고리 정확도 (모델이 고른 카테고리)", "", "| 조건 | 정확도 |", "| --- | --- |"]
    for c in (B, A1_STAGE1, A2_PRED):
        ok = [r for r in rows_by_cond[c].values() if r.get("output")]
        hit = sum(r["output"]["category"] == links[r["id"]].label_category for r in ok)
        out.append(f"| {NAMES[c]} | {pct(hit, len(ok))} |")

    # 검색
    results = {}
    for c in SUMMARIES:
        for pool in POOLS:
            dv = {lid: vecs[t] for lid, t in docs[c].items() if pool == "with" or links[lid].level != "memo"}
            for s in ee.STYLES:
                qv = {q.id: vecs[qin[(q.id, s)]] for q in queries}
                results[(c, s, pool)] = search(dv, qv, queries, c, s, pool)
    n_rel = sum(q.kind == "relevant" for q in queries)
    out += ["", "## 검색 정확도", "",
            f"정답 있음 질문 {n_rel}개, 관련 없음 질문 {len(queries) - n_rel}개. 판정은 내용 없는 저장물을 뺀 쪽 · 채팅 말투로 한다.", "",
            f"| 내용 없는 저장물 | 말투 | 조건 | 적중 (상위 {TOP_K}) | 평균 정답 재현율 | 기준값 T | T 적용 뒤 적중 | T를 넘는 정답 | 검색 대상 수 |",
            "| --- | --- | --- | --- | --- | --- | --- | --- | --- |"]
    for pool in reversed(POOLS):
        for s in reversed(ee.STYLES):
            for c in SUMMARIES:
                r = results[(c, s, pool)]
                ga, gt = r.gold_above
                out.append(f"| {POOL_NAMES[pool]} | {ee.STYLE_NAMES[s]} | {NAMES[c]} | {r.hits}/{n_rel} | {r.recall:.1%} "
                           f"| {r.threshold:.3f} | {r.hits_after}/{n_rel} | {ga}/{gt} | {r.pool_size} |")

    # 헛채움
    halluc = {}
    out += ["", "## 헛채움 (LLM 판정, 보조 지표)", "",
            "저장물 단위: 채운 칸 중 하나라도 원문에 근거가 없으면 헛채움. 사람이 확인하지 않은 LLM 판정이다.", "",
            "| 조건 | 판정 모델 | 헛채움 (판정한 저장물 전체) | 헛채움 (내용 없는 저장물 뺌, 판정에 씀) | 판정 못 함 |",
            "| --- | --- | --- | --- | --- |"]
    for c in SUMMARIES:
        halluc[c] = halluc_counts(judged[c], links, DECISION_POOL)
        failed = sum(1 for j in judged[c].values() if j.get("api_error") or j.get("format_error"))
        judge_ids = sorted({j["judge"] for j in judged[c].values()}) or ["—"]
        out.append(f"| {NAMES[c]} | {', '.join(judge_ids)} | {pct(*halluc_counts(judged[c], links, 'with'))} "
                   f"| {pct(*halluc[c])} | {failed} |")

    out += ["", "## 템플릿 칸별 채움률 · 헛채움률 (LLM 판정)", "",
            "채움률 = 칸을 채운 저장물 / 그 템플릿을 받은 저장물. 헛채움률 = 근거 없음 / 채운 칸.", "",
            "| 조건 | 카테고리 | 칸 | 채움률 | 헛채움률 |", "| --- | --- | --- | --- | --- |"]
    for c in SUMMARIES[1:]:
        for t in settings(config)["summary_templates"]:
            ok = [r for r in rows_by_cond[c].values() if r.get("output") and r["output"]["template"] == t["category"]]
            if not ok:
                continue
            for f in t["fields"]:
                filled = [r for r in ok if has_value(r["output"]["fields"].get(f["key"]))]
                judged_f = [judged[c][r["id"]]["supported"].get(f["key"]) for r in filled
                            if "supported" in judged[c].get(r["id"], {})]
                bad = sum(v is False for v in judged_f)
                out.append(f"| {NAMES[c]} | {t['category']} | {f['label']} | {pct(len(filled), len(ok))} "
                           f"| {pct(bad, len(judged_f))} |")

    # 판정
    out += ["", "## 판정 (B 대비, 내용 없는 저장물 뺌 · 채팅 말투)", "",
            "| 비교 | 재현율 차이 | T 적용 뒤 적중 차이 | 헛채움 (A / B) | 판정 |", "| --- | --- | --- | --- | --- |"]
    verdicts = {}
    b = results[(B, "chat", DECISION_POOL)]
    for c in SUMMARIES[1:]:
        a = results[(c, "chat", DECISION_POOL)]
        v = verdict(b, a, halluc[B], halluc[c])
        verdicts[c] = v
        out.append(f"| {NAMES[c]} | {(a.recall - b.recall) * 100:+.1f}%p | {a.hits_after - b.hits_after:+d} "
                   f"| {pct(*halluc[c])} / {pct(*halluc[B])} | {v} |")
    out += ["", f"- A1: **{overall(verdicts[A1_PRED], verdicts[A1_ORACLE])}**",
            f"- A2: **{overall(verdicts[A2_PRED], verdicts[A2_ORACLE])}**"]

    # 카테고리별
    cat_of = {q.id: query_category(q, links) for q in queries if q.kind == "relevant"}
    cats = sorted(set(cat_of.values()))
    out += ["", "## 질문 카테고리별 정답 재현율 (내용 없는 저장물 뺌 · 채팅 말투)", "",
            "질문 카테고리는 정답 저장물의 정답 카테고리. 정답이 여러 카테고리에 걸치면 '여러 카테고리'.", "",
            "| 카테고리 | 질문 수 | " + " | ".join(NAMES[c] for c in SUMMARIES) + " |",
            "| --- | --- | " + " | ".join("---" for _ in SUMMARIES) + " |"]
    for cat in cats:
        qids = [q for q, cc in cat_of.items() if cc == cat]
        cells = []
        for c in SUMMARIES:
            r = results[(c, "chat", DECISION_POOL)]
            got = sum(r.relevant[q].gold_in_top for q in qids)
            total = sum(r.relevant[q].gold_total for q in qids)
            cells.append(f"{got}/{total}")
        out.append(f"| {cat} | {len(qids)} | " + " | ".join(cells) + " |")

    # 질문별
    out += ["", "## 질문별 정답 재현율 (내용 없는 저장물 뺌 · 채팅 말투)", "",
            "| 질문 | 정답 | " + " | ".join(NAMES[c] for c in SUMMARIES) + " |",
            "| --- | --- | " + " | ".join("---" for _ in SUMMARIES) + " |"]
    common_miss = []
    for q in queries:
        if q.kind != "relevant":
            continue
        cells, missed_all = [], True
        for c in SUMMARIES:
            s = results[(c, "chat", DECISION_POOL)].relevant[q.id]
            cells.append(f"{s.gold_in_top}/{s.gold_total}" + ("" if s.first_rank == 1 else f" ({s.first_rank or '없음'}위)"))
            missed_all &= s.gold_in_top < s.gold_total
        if missed_all:
            common_miss.append(q.id)
        out.append(f"| {q.id} | {', '.join(q.gold_ids)} | " + " | ".join(cells) + " |")
    out += ["", "다섯 조건 모두 정답을 다 찾지 못한 질문: " + (", ".join(common_miss) or "없음")]

    # 비용
    out += ["", f"## 비용 · 지연 ({model['id']}, 저장물 1개당)", "",
            "| 조건 | 호출 수 | 입력 토큰 | 출력 토큰 | 지연 평균(s) | 지연 p95(s) | 1,000건당 비용(USD) |",
            "| --- | --- | --- | --- | --- | --- | --- |"]
    for c in SUMMARIES:
        st = per_item_cost(rows_by_cond, model, c)
        if not st["n"]:
            continue
        calls = 2 if c in (A1_ORACLE, A1_PRED) else 1
        cost = "단가 미확인" if st["per_1000"] is None else f"{st['per_1000']:.3f}"
        out.append(f"| {NAMES[c]} | {calls} | {st['input']:.0f} | {st['output']:.0f} | {st['latency_mean']:.1f} "
                   f"| {st['latency_p95']:.1f} | {cost} |")

    print("\n".join(out))
    d.mkdir(parents=True, exist_ok=True)
    (d / "score.md").write_text("\n".join(out) + "\n", encoding="utf-8")
    review, key = blind_review(items, texts_by_cond)
    for name, rows in (("review.csv", review), ("review-key.csv", key)):
        if rows:
            with (d / name).open("w", encoding="utf-8", newline="") as f:
                w = csv.DictWriter(f, fieldnames=list(rows[0]))
                w.writeheader()
                w.writerows(rows)
    print(f"\n표: {d / 'score.md'}. 사람 평가: review.csv (조건 대응표 review-key.csv는 평가 뒤에 연다)")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="cmd", required=True)
    for name in ("keys", "run", "judge", "embed", "score"):
        p = sub.add_parser(name)
        p.add_argument("--model", help="요약 모델 ID. 없으면 config.json category_eval.model, 키가 없으면 대체 모델")
    args = parser.parse_args(argv)
    config = ev.load_config()
    return {"keys": cmd_keys, "run": cmd_run, "judge": cmd_judge, "embed": cmd_embed,
            "score": cmd_score}[args.cmd](args, config)


if __name__ == "__main__":
    sys.exit(main())
