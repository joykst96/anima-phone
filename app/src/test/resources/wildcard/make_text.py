"""bundles.json과 text.json을 만든다: ComfyUI 노드(comfyui-wakaaka)의 Wakaaka Text가 내는 결과. 앱의 Template이 글자까지 같아야 한다.

그 저장소의 예시 묶음은 해시 자리에 와일드카드 ID를 그대로 적은 것이라, 실제 서버처럼 내용의 해시로 바꿔 쓴다.

uv run --no-project python -I make_text.py <comfyui-wakaaka 폴더>
"""
import json
import random
import sys
from pathlib import Path

HERE = Path(__file__).parent
sys.path.insert(0, sys.argv[1])
from wakaaka_node.expander import Expander  # noqa: E402
from wakaaka_node import text as T  # noqa: E402
from wakaaka_node.jcs import content_hash  # noqa: E402

bundles = {}
for b in json.loads((Path(sys.argv[1]) / "tests/data/bundles.json").read_text("utf-8")).values():
    real = {h: content_hash(doc) for h, doc in b["docs"].items()}
    wid = next(w for w, h in b["lock"].items() if h == b["root"])
    bundles[wid] = {"format": 1, "root": real[b["root"]], "lock": {w: real[h] for w, h in b["lock"].items()}, "docs": {real[h]: d for h, d in b["docs"].items()}}
(HERE / "bundles.json").write_text(json.dumps(bundles, ensure_ascii=False, separators=(",", ":")) + "\n", "utf-8", newline="\n")
ids = list(bundles)
refs = json.dumps({"refs": {f"이름 {i}": w for i, w in enumerate(ids)}, "lock": {}})


def fill(text, seed):
    stored, _, used, expands = T.to_stored(text, refs, None)
    lock, docs = {}, {"root": {"schema": 1, "items": [{"id": "t", "text": stored}]}}
    for w in used:
        lock.update(bundles[w]["lock"])
        docs.update(bundles[w]["docs"])
    out = Expander({"format": 1, "root": "root", "lock": lock, "docs": docs}, T.LIMITS).expand(seed)
    assert expands, text
    return T.tidy(out)


fixed = [
    "1girl, {smile|frown|grin}, \\{literal\\}, a\\|b", "{a|b}  ,c,,d ,  e", "#c\n\\#x, {a|b}\n\\#y ,z\n# {broken",
    "{|a|b}, , x\t y \r\n  ,{1*p|3*q|0*r}", "{a,b|c , d},{ }", "({long|short} hair:1.2), \\(x\\)", "${이름 0}\n${ 이름 1 }",
    "{${이름 1}|${이름 2}|{x|${이름 3}}}, ${w:%s}" % ids[2], "a\u3000,{b|c}\u00a0, d", "{한글|머리}😀 ,{👍|👎}",
]
rnd = random.Random(20261224)
parts = ["1girl", ",", ", ", " ,", " ", "  ", "\t", "\n", "\n#", "\n\\#", "\r\n", "{a|b}", "{2*x|y,|}", "{0*n|긴 머리|(b:1.1)}", "\\{", "\\\\", "\\|", "|", "$", "\\$",
         "${이름 0}", "${이름 1}", "${이름 2}", "${이름 3}", "{${이름 1}|{c|d}}", "é", "😀"]
made = [t for t in ("".join(rnd.choices(parts, k=rnd.randint(2, 12))) + "{a|b|c}" for _ in range(170))]
cases = []
for text in fixed + made:
    if text.split("\n")[-1].startswith("#") or T.strip_comment_lines(text).startswith("#"):
        continue
    try:
        fill(text, 0)
    except T.FillError:  # "$"와 "{"가 붙어 틀린 참조가 된 것
        continue
    for seed in ([0, 1, 7, 4294967295] if text in fixed else [rnd.randrange(1 << 32)]):
        cases.append({"text": text, "seed": seed, "out": fill(text, seed)})
strip = [{"in": t, "out": T.strip_comment_lines(t)} for t in fixed + made[:40] + ["", "#", "\\#a", "#a\n\\#b", "a\n#c\nb", " #a\n#b"]]
data = {"names": {f"이름 {i}": w for i, w in enumerate(ids)}, "strip": strip, "cases": cases}
(HERE / "text.json").write_text(json.dumps(data, ensure_ascii=False, indent=0) + "\n", "utf-8", newline="\n")
print(len(cases), "cases")
