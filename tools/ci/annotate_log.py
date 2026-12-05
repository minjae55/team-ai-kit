"""설치 기록 파일의 마지막 줄들을 GitHub 주석(::error)으로 남긴다 (CI 전용, 로그는 로그인해야 보여서).
PowerShell 5는 UTF-16으로 저장하므로 인코딩을 가려서 읽는다."""
import sys

path, title = sys.argv[1], sys.argv[2]
try:
    raw = open(path, "rb").read()
except OSError:
    print("::error title=%s::기록 파일이 없습니다: %s" % (title, path))
    sys.exit(0)
text = None
if raw[:2] in (b"\xff\xfe", b"\xfe\xff") or raw[1:2] == b"\x00":
    text = raw.decode("utf-16", "replace")
else:
    for enc in ("utf-8", "cp949"):
        try:
            text = raw.decode(enc)
            break
        except UnicodeDecodeError:
            pass
    if text is None:
        text = raw.decode("utf-8", "replace")
lines = [l.rstrip() for l in text.replace("\r", "").split("\n") if l.strip()][-25:]
print("\n".join(lines))
body = "%0A".join(l.replace("%", "%25") for l in lines)
print("::error title=%s::%s" % (title, body))
