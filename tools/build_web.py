"""web/index.html 의 지시서 자리를 core AiZip.PROMPT_BODY 로 채워 dist-web/index.html 로 (앱과 같은 지시서)."""
import json, pathlib, re, sys
root = pathlib.Path(__file__).resolve().parent.parent
kt = (root / "core/src/main/kotlin/io/github/aitranslatezip/core/AiZip.kt").read_text(encoding="utf-8")
m = re.search(r'val PROMPT_BODY = """\n(.*?)\n""".trim\(\)', kt, re.S)
if not m: sys.exit("PROMPT_BODY 를 못 찾음")
body = m.group(1).strip()
html = (root / "web/index.html").read_text(encoding="utf-8")
mark = '/*PROMPT_BODY*/""'
if html.count(mark) != 1: sys.exit("web/index.html 에 지시서 자리가 없음")
html = html.replace(mark, json.dumps(body, ensure_ascii=False).replace("</", "<\\/"))
out = root / (sys.argv[1] if len(sys.argv) > 1 else "dist-web")
out.mkdir(parents=True, exist_ok=True)
(out / "index.html").write_text(html, encoding="utf-8")
print("ok", out / "index.html", len(body))
