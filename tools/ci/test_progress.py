#!/usr/bin/env python3
"""개선 기록 집계(progress_report.py) 단위 테스트. 가짜 홈 폴더로 돌고 GitHub·AI를 부르지 않는다."""
import json
import os
import sys
import tempfile
import unittest
from datetime import date

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
import progress_report as pr  # noqa: E402


def write_session(home, project, lines):
    d = os.path.join(home, ".claude", "projects", project)
    os.makedirs(d, exist_ok=True)
    with open(os.path.join(d, "s.jsonl"), "w", encoding="utf-8") as f:
        for l in lines:
            f.write(json.dumps(l, ensure_ascii=False) + "\n")


def user(text, ts):
    return {"type": "user", "timestamp": ts, "message": {"content": text}}


def answer(text, ts, skill=False):
    content = ([{"type": "tool_use", "name": "Skill", "input": {}}] if skill else []) + [{"type": "text", "text": text}]
    return {"type": "assistant", "timestamp": ts, "message": {"content": content}}


class ProgressTest(unittest.TestCase):

    def test_counts_corrections_english_and_skips_kit_and_temp_sessions(self):
        with tempfile.TemporaryDirectory() as home:
            write_session(home, "-Users-a-shop", [
                user("주문 API 리뷰해줘", "2026-12-22T01:00:00Z"),
                answer("🍀 팀 스킬 **코드 리뷰** · 문제 2개", "2026-12-22T01:01:00Z", skill=True),
                user("아니 그건 아니야 다시 봐", "2026-12-22T01:02:00Z"),
                answer("Here is the updated review. " * 6, "2026-12-22T01:03:00Z"),
                user("이어서 결제도", "2026-12-22T01:04:00Z"),
                answer("🍀 팀 스킬 **코드 리뷰** · 결제 확인", "2026-12-22T01:05:00Z"),
            ])
            write_session(home, "-private-var-folders-x-T-kit", [user("[시나리오 요청] 채점", "2026-12-22T01:00:00Z")])
            write_session(home, "-Users-a-review", [user("이번 푸시의 커밋들을 리뷰해 줘", "2026-12-22T01:00:00Z")])
            weeks, days = pr.collect(home, date(2026, 12, 1))
        row = weeks["2026-12-21"]
        self.assertEqual(1, row["sessions"], "임시 폴더 대화와 키트가 띄운 대화는 뺌")
        self.assertEqual((1, 1), (row["skill_sessions"], row["corrected_sessions"]))
        self.assertEqual(1, row["english"])
        self.assertEqual(1, row["head_without_skill"], "머리말은 있는데 그 차례에 스킬을 안 부른 답")
        self.assertEqual({"2026-12-22": 1}, days["english"])

    def test_english_ignores_code_and_short_answers(self):
        self.assertFalse(pr.is_english("빌드 통과했어요.\n```\nBUILD SUCCESSFUL in 12s " * 10 + "\n```"))
        self.assertFalse(pr.is_english("OK, done."))
        self.assertTrue(pr.is_english("The build passed and all tests are green now. Nothing else changed in the code, and nothing was pushed yet."))

    def test_before_after_splits_on_fix_day_and_merge_adds_other_pc(self):
        days = {"2026-12-20": 3, "2026-12-24": 2, "2026-12-25": 1, "2026-11-01": 9}
        self.assertEqual((5, 1), pr.before_after(days, "2026-12-25"), "28일보다 오래된 것은 빼고, 고친 날 당일은 뒤로")
        weeks, d = pr.merge({"2026-12-21": pr.empty_week()}, {"english": {"2026-12-24": 2}},
                            {"weeks": {"2026-12-21": {"english": 4}}, "days": {"english": {"2026-12-24": 4}}})
        self.assertEqual(4, weeks["2026-12-21"]["english"])
        self.assertEqual({"2026-12-24": 6}, d["english"])


if __name__ == "__main__":
    unittest.main()
