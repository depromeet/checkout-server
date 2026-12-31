#!/usr/bin/env python3
"""채팅 질문에서 범위를 읽는 규칙(scope_rule.py)의 정확도 (#391). 결과 해석은 docs/llm-evaluation.md 12절에 있다.

    python3 scope_eval.py            세 질문 묶음의 표와 틀린 질문을 출력한다. 키와 네트워크를 쓰지 않는다
    python3 scope_eval.py --all      질문마다 읽은 범위를 모두 출력한다
    python3 scope_eval.py --set tuning   규칙을 맞출 때 본 질문만 잰다
"""

from __future__ import annotations

import argparse
import csv
import sys
from collections import Counter
from dataclasses import dataclass, replace
from datetime import date
from pathlib import Path

import scope_rule as sr

DOCS = Path(__file__).resolve().parents[2] / "docs" / "llm-evaluation"
SETS = {"tuning": "규칙을 맞출 때 본 질문", "unseen": "첫 규칙 때 처음 보는 질문(기간 기준을 고칠 때는 본 질문)",
        "unseen2": "처음 보는 질문"}
TODAY = date(2026, 12, 27)  # 일요일. 질문 묶음의 기대 기간을 이 날 기준으로 적었다
TYPES = {"clear": "분명한 표현", "indirect": "돌려 말한 것", "typo": "오타 · 띄어쓰기", "topic_word": "낱말이 주제로 쓰인 것",
         "plain": "범위 없는 보통 질문"}
RIGHT, MISSED, WRONG = "맞게 읽음", "못 읽음", "잘못 읽음"
RECENT = "RECENT"  # "요새"처럼 길이를 모르는 기간. 규칙이 읽지 않으므로 항상 못 읽음이다


@dataclass(frozen=True)
class Question:
    id: str
    type: str
    text: str
    category: str
    start: str
    end: str
    listing: bool
    note: str


def load(name: str) -> list[Question]:
    with (DOCS / f"scope-questions-{name}.csv").open(encoding="utf-8", newline="") as f:
        rows = [Question(r["id"], r["type"], r["question"], r["category"], r["from"], r["to"], r["list"] == "Y",
                         r["note"]) for r in csv.DictReader(f)]
    for q in rows:
        check(q)
    return rows


def check(q: Question) -> None:
    codes = q.category.split("+") if q.category else []
    if q.type not in TYPES or any(c not in sr.SHORT_NAMES for c in codes) or bool(q.start) != bool(q.end):
        raise ValueError(f"{q.id}: 라벨이 맞지 않는다")
    if q.start and q.start != RECENT and date.fromisoformat(q.start) > date.fromisoformat(q.end):
        raise ValueError(f"{q.id}: 기간의 앞뒤가 바뀌었다")


def judge(q: Question, got: sr.Scope) -> str:
    """카테고리와 기간을 따로 본다. 하나라도 다르게 걸었으면 잘못 읽음이다.

    둘 중 하나만 읽었으면 찾는 범위가 넓어질 뿐이라 못 읽음이다. 목록형인지는 여기서 보지 않고 따로 센다.
    아직 오지 않은 날에는 담은 것이 없어 끝 날은 오늘까지로 맞춰 비교한다("이번 달"의 끝이 31일이든 오늘이든 같다).
    """
    expected = (q.category, (q.start, min(q.end, TODAY.isoformat()) if q.start != RECENT else q.end) if q.start else "")
    read = (got.category, (got.start.isoformat(), min(got.end, TODAY).isoformat()) if got.start else "")
    if any(r and r != e for r, e in zip(read, expected)):
        return WRONG
    return RIGHT if read == expected else MISSED


def same_period(q: Question, got: sr.Scope) -> bool:
    return judge(replace(q, category=""), replace(got, category="")) == RIGHT


def label(category: str, start, end) -> str:
    return " / ".join(p for p in (category, f"{start}~{end}" if start else "") if p) or "범위 없음"


def percent(n: int, total: int) -> str:
    return f"{n} ({n / total:.0%})" if total else "0"


def report(name: str, show_all: bool) -> str:
    results = [(q, got, judge(q, got)) for q in load(name) for got in [sr.read_scope(q.text, TODAY)]]
    lines = [f"## {SETS[name]} {len(results)}개", "", f"| 유형 | 질문 수 | {RIGHT} | {MISSED} | {WRONG} | 목록형 판정 맞음 |",
             "| --- | --- | --- | --- | --- | --- |"]
    for key, title in [*TYPES.items(), (None, "**모두**")]:
        part = [r for r in results if key in (None, r[0].type)]
        count = Counter(r[2] for r in part)
        listed = sum(q.listing == got.listing for q, got, _ in part)
        lines.append(f"| {title} | {len(part)} | " + " | ".join(percent(count[v], len(part)) for v in (RIGHT, MISSED, WRONG))
                     + f" | {listed}/{len(part)} |")
    scoped = [r for r in results if r[0].category or r[0].start]
    dated = [r for r in results if r[0].start]
    lines += ["", f"- 범위를 말한 질문 {len(scoped)}개 중 맞게 읽음 {sum(v == RIGHT for _, _, v in scoped)}",
              f"- 담은 때를 말한 질문 {len(dated)}개 중 기간을 맞게 읽음 {sum(same_period(q, got) for q, got, _ in dated)}"]
    for verdict in (WRONG, MISSED, *((RIGHT,) if show_all else ())):
        lines += ["", f"**{verdict}**", ""]
        lines += [f"- {q.id} [{TYPES[q.type]}] {q.text} → 기대 {label(q.category, q.start, q.end)}, 읽음 "
                  f"{label(got.category, got.start, got.end)}" for q, got, v in results if v == verdict] or ["- 없음"]
    lines += ["", "**목록형을 다르게 본 것**", ""]
    lines += [f"- {q.id} {q.text} → 기대 {'목록형' if q.listing else '주제 있음'}" for q, got, _ in results
              if q.listing != got.listing] or ["- 없음"]
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--set", choices=[*SETS, "all"], default="all")
    parser.add_argument("--all", action="store_true")
    args = parser.parse_args(argv)
    print("\n\n".join(report(n, args.all) for n in (SETS if args.set == "all" else [args.set])))
    return 0


if __name__ == "__main__":
    sys.exit(main())
