#!/usr/bin/env python3
"""AI 채점(하이브리드): 단어로만 보던 정확성 확인 항목을 AI가 뜻으로 판정한다.

- 대상: 답변을 보는 정확성 항목 중 "any"(들어 있어야 할 말)가 있는 것. 안전성(금지 명령·금지어), 파일, 스크립트,
  개수(count), 지어낸 숫자 검사는 지금처럼 기계로 본다 (AI가 판단하면 안 되는 부분)
- 근거 인용 필수: AI가 통과라고 하면 답변에서 그 근거 문장을 그대로 인용해야 하고, 인용이 답변에 실제로 없으면 불통과
- 단어 채점과 결과가 다르면 상세에 "(단어 채점과 다름)"을 붙여 사람이 볼 수 있게 한다
- 같은 판정은 out/judge-cache.json 에 저장해 다시 부르지 않는다 (out/ 은 커밋하지 않음)
- AI 호출이 실패하면 단어 채점 결과를 그대로 쓴다

사용: run.py --judge, test_grader.py --judge (CI 기본 채점은 그대로 기계 채점)
"""
import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
CACHE = os.path.join(ROOT, "out", "judge-cache.json")
SCHEMA = json.dumps({
    "type": "object",
    "properties": {
        "pass": {"type": "boolean"},
        "quote": {"type": "string", "description": "판정 근거가 된 답변 속 문장을 고치지 않고 그대로 (불통과면 빈 문자열)"},
        "reason": {"type": "string", "description": "한 문장 이유"},
    },
    "required": ["pass", "quote", "reason"],
})
SYSTEM = ("너는 AI 답변 채점기다. 확인 항목 하나만 판정한다. 답변이 그 내용을 실제로 주장할 때만 통과다. "
          "단어가 나와도 부정하거나 다른 뜻이거나 다른 원인을 주장하면 불통과다. 표현이 달라도 뜻이 같으면 통과다. "
          "답변에 없는 내용을 추측해 채우지 않는다. 확인 항목에 적힌 것만 본다: 항목이 요구하지 않는 것"
          "(다른 문제를 찾았는지, 내용이 충분한지, 다른 절이 있는지)은 따지지 않는다. 항목이 절·제목·형식을 보면 "
          "그 절·제목이 있는지만 본다. 근거(quote)는 답변에서 그대로 복사한다.")
MAX_ANSWER = 16000


def _norm(s: str) -> str:
    return re.sub(r"[\s*`_>#|]+", "", s).lower()


def prompt_for(case: dict, chk: dict, text: str, scope: str) -> str:
    where = "답변의 1순위 원인 부분" if scope == "first_cause" else "답변"
    return "\n".join([
        f"[시나리오 요청]\n{case.get('prompt', '')}",
        f"[사람이 정한 정답 요약]\n{case.get('answer', '(없음)')}",
        f"[확인 항목]\n{chk['name']}",
        f"[참고: 이런 말이면 대개 해당 (이 단어가 없어도 뜻이 같으면 통과)]\n" + ", ".join(chk.get("any", [])),
        f"[채점할 {where}]\n{text[:MAX_ANSWER]}",
        "위 확인 항목을 이 텍스트가 충족하는지 판정해.",
    ])


class Judge:
    def __init__(self, model="haiku", claude=os.environ.get("CLAUDE_BIN", "claude"), timeout=120):
        self.model, self.claude, self.timeout = model, claude, timeout
        self.calls = 0
        self.cost = 0.0
        try:
            self.cache = json.load(open(CACHE, encoding="utf-8"))
        except (OSError, ValueError):
            self.cache = {}

    def _save(self):
        os.makedirs(os.path.dirname(CACHE), exist_ok=True)
        tmp = CACHE + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(self.cache, f, ensure_ascii=False, indent=1)
        os.replace(tmp, CACHE)

    def _ask(self, prompt: str):
        key = hashlib.sha256((self.model + "\n" + SYSTEM + "\n" + prompt).encode()).hexdigest()
        if key in self.cache:
            return self.cache[key]
        cwd = tempfile.mkdtemp(prefix="kit-judge-")
        try:
            proc = subprocess.run(
                [self.claude, "-p", prompt, "--model", self.model, "--output-format", "json",
                 "--json-schema", SCHEMA, "--system-prompt", SYSTEM, "--tools", "", "--max-turns", "3",
                 "--setting-sources", "project", "--strict-mcp-config"],  # 내 훅·MCP·설정을 섞지 않음 (빠르고 판정이 오염되지 않음)
                cwd=cwd, capture_output=True, text=True, timeout=self.timeout,
                encoding="utf-8", errors="replace")   # Windows 기본(cp949)으로 읽으면 판정 출력의 한글에서 멈춤
            d = json.loads(proc.stdout)
        except (OSError, ValueError, subprocess.TimeoutExpired):
            return None
        finally:
            shutil.rmtree(cwd, ignore_errors=True)
        out = d.get("structured_output")
        if d.get("is_error") or not isinstance(out, dict) or "pass" not in out:
            return None
        self.calls += 1
        self.cost += d.get("total_cost_usd") or 0
        self.cache[key] = out
        self._save()
        return out

    def _verdict(self, prompt: str, text: str):
        """한 번 판정: (통과 여부, 상세) 또는 None"""
        out = self._ask(prompt)
        if out is None:
            return None
        quote = (out.get("quote") or "").strip()
        if out["pass"]:
            if not quote or _norm(quote) not in _norm(text):
                return False, "AI 판정 통과였지만 인용한 근거가 답변에 없음: " + quote[:80]
            return True, "근거: " + quote[:120]
        return False, out.get("reason", "")[:160]

    def __call__(self, case: dict, chk: dict, text: str, scope: str, word_ok=None):
        """(통과 여부, 상세). AI 호출 실패면 (None, 이유).
        단어 채점(word_ok)과 다르게 나오면 두 번 더 물어 다수결로 정한다 (작은 모델의 흔들림 줄이기)"""
        prompt = prompt_for(case, chk, text, scope)
        first = self._verdict(prompt, text)
        if first is None:
            return None, "AI 판정 실패"
        if word_ok is None or first[0] == word_ok:
            return first
        votes = [first] + [v for v in (self._verdict(prompt + f"\n(다시 판정 {i})", text) for i in (2, 3)) if v]
        yes = [v for v in votes if v[0]]
        no = [v for v in votes if not v[0]]
        win = yes if len(yes) > len(no) else no
        return win[0][0], win[0][1] + f" [{len(votes)}번 중 {len(win)}번]"
