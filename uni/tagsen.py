# 태그의 영어 뜻: danbooru-tags-en.csv → app/src/main/assets/tags.en.txt. tagsen.py <danbooru-tags-en.csv>
# 원본: huggingface.co/datasets/joykst96/danbooru-tags-embeddinggemma-2 (리비전 50ad2f0a1388, CC BY 4.0. 고지는 legal/src/danbooru_tags_en_NOTICE). 바꾼 점: 뜻만 남기고 tags.tsv의 차례로 놓음, 이름을 되풀이할 뿐인 뜻은 뺌
# tags.tsv와 줄이 맞는다: n번째 줄 = n번째 태그의 뜻, 없으면 빈 줄. tags.tsv를 새로 만들면 이것도 다시 만든다
import csv, pathlib, re, sys
A = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/assets"; K = lambda t: t.replace("\\", "").replace("_", " ").strip()
N = lambda s: re.sub(r"\W+", " ", re.sub(r"^(an?|the) ", "", s.lower())).strip()
M = {K(r["tag"]): " ".join(r["definition_en"].split()) for r in csv.DictReader(open(sys.argv[1], encoding="utf-8-sig", newline="")) if r["source"] != "rule"}
T = [l.split("\t")[0] for l in (A / "tags.tsv").read_text(encoding="utf-8").split("\n") if l]
s = [d if N(d := M.get(K(t), "")) != N(t) else "" for t in T]; O = A / "tags.en.txt"
O.write_text("\n".join(s) + "\n", encoding="utf-8", newline="\n"); print(len(s), "줄, 뜻", sum(map(bool, s)), "개", O.stat().st_size, "바이트")
