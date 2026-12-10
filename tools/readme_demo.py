#!/usr/bin/env python3
"""README용 데모 그림: eval 결과(out/evals/*.json)의 실제 AI 답변을 터미널 모양 SVG로 만든다.
답변은 바꾸지 않고, 처음 N줄(🍀 줄 + 3줄 요약)만 잘라 줄바꿈만 한다. 줄이 차례로 나타나는 움직임을 넣는다.

사용: python3 tools/readme_demo.py <결과.json> <시나리오 키 접두사> <요청 문장> <저장할 svg> [줄 수 | 줄 번호 목록 예: 0,1,2,14,15]
줄 번호 목록이면 그 줄만 쓰고, 건너뛴 곳에 "…"를 넣는다 (빈 줄은 세지 않음)
"""
import html
import json
import re
import sys
import unicodedata

COLS = 96          # 한 줄 최대 폭 (한글은 2칸)
CW = 8.2           # 반각 한 칸 너비(px)
LH = 22            # 줄 높이
PAD = 22
BG, FG, DIM, CODE, BOLD, PROMPT = "#1e1f29", "#d7dae0", "#7f8494", "#7ee0c3", "#ffffff", "#f5c26b"


def width(s):
    return sum(2 if unicodedata.east_asian_width(c) in "WF" else 1 for c in s)


def wrap(line, cols=COLS):
    """표시 폭 기준 줄바꿈 (단어 단위, 들여쓰기 유지)"""
    if width(line) <= cols:
        return [line]
    indent = "   " if re.match(r"^\d\. ", line) else ""
    out, cur = [], ""
    for word in re.split(r"(\s+)", line):
        if width(cur + word) > cols and cur.strip():
            out.append(cur.rstrip())
            cur = indent + word.lstrip()
        else:
            cur += word
    if cur.strip():
        out.append(cur.rstrip())
    return out


def spans(text):
    """`코드`와 **굵게**를 tspan 으로"""
    parts = re.split(r"(`[^`]+`|\*\*[^*]+\*\*)", text)
    out = []
    for p in parts:
        if not p:
            continue
        if p.startswith("`"):
            out.append(f'<tspan fill="{CODE}">{html.escape(p[1:-1])}</tspan>')
        elif p.startswith("**"):
            out.append(f'<tspan fill="{BOLD}" font-weight="700">{html.escape(p[2:-2])}</tspan>')
        else:
            out.append(html.escape(p))
    return "".join(out)


def main():
    src, key, prompt, dst = sys.argv[1:5]
    pick = sys.argv[5] if len(sys.argv) > 5 else "5"
    data = json.load(open(src, encoding="utf-8"))
    runs = data["runs"]
    run = next(v[0] for k, v in runs.items() if k.startswith(key) and "|with|" in k)
    all_lines = [l for l in run["answer"].splitlines() if l.strip()]
    if "," in pick:
        idx = [int(x) for x in pick.split(",")]
        answer = []
        for n, i in enumerate(idx):
            if n and i != idx[n - 1] + 1:
                answer.append("…")
            answer.append(all_lines[i])
    else:
        answer = all_lines[:int(pick)]
    lines = [("prompt", l) for l in wrap("> " + prompt)] + [("blank", "")]
    for a in answer:
        lines += [("text", l) for l in wrap(a)]
    lines += [("blank", ""), ("dim", "(실제 eval 답변 일부 · evals/" + data["skill"] + "/scenarios/" + run["case"] + ")")]
    w = int(COLS * CW + PAD * 2)
    h = 44 + len(lines) * LH + PAD
    rows = []
    for i, (kind, text) in enumerate(lines):
        y = 44 + PAD + i * LH
        delay = 0.3 + i * 0.35
        color = {"prompt": PROMPT, "dim": DIM}.get(kind, FG)
        body = html.escape(text) if kind != "text" else spans(text)
        rows.append(f'<text x="{PAD}" y="{y}" fill="{color}" style="animation-delay:{delay:.2f}s">{body}</text>')
    svg = f'''<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" viewBox="0 0 {w} {h}" role="img" aria-label="팀 스킬 답변 예시">
<style>
text {{ font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, "D2Coding", "Malgun Gothic", "Apple SD Gothic Neo", monospace; font-size: 14px; white-space: pre; opacity: 0; animation: show .25s ease-out forwards; }}
@keyframes show {{ to {{ opacity: 1; }} }}
@media (prefers-reduced-motion: reduce) {{ text {{ animation: none; opacity: 1; }} }}
</style>
<rect width="{w}" height="{h}" rx="10" fill="{BG}"/>
<circle cx="20" cy="20" r="6" fill="#ff5f57"/><circle cx="40" cy="20" r="6" fill="#febc2e"/><circle cx="60" cy="20" r="6" fill="#28c840"/>
<text x="{w // 2}" y="25" fill="{DIM}" text-anchor="middle" style="opacity:1;animation:none">Claude Code + team-ai-kit</text>
{chr(10).join(rows)}
</svg>
'''
    open(dst, "w", encoding="utf-8").write(svg)
    print(dst, f"{len(lines)}줄")


if __name__ == "__main__":
    main()
