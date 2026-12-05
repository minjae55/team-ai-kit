"""JUnit 결과 XML에서 실패한 테스트를 찾아 GitHub 주석(::error)으로 출력한다 (CI 전용)."""
import glob
import os
import sys
import xml.etree.ElementTree as ET

count = 0
for path in sorted(glob.glob(os.path.join(sys.argv[1], "*.xml"))):
    for case in ET.parse(path).getroot().iter("testcase"):
        for bad in list(case.findall("failure")) + list(case.findall("error")):
            count += 1
            text = (bad.get("message") or "") + "\n" + (bad.text or "")
            lines = [l for l in text.splitlines() if l.strip()][:12]
            body = "%0A".join(l.replace("%", "%25").replace("\r", "") for l in lines)
            print("::error title=%s::%s" % (case.get("name"), body))
            print("\n".join(lines))
print("실패한 테스트 %d개" % count)
