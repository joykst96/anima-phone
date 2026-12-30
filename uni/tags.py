# 태그 자동완성 자료: danbooru-tags-kr CSV → app/src/main/assets/tags.tsv. tags.py <원본.csv>
# 원본: huggingface.co/datasets/mengod-hf/danbooru-tags-kr (2026-12-25판, 리비전 79298beee924, CC BY 4.0. 상위 자료의 고지는 legal/src/danbooru_tags_kr_LICENSE). 바꾼 점: 설명을 빼고 키워드만 남김, 많이 쓰인 순으로 정렬
# 한 줄 = 태그 \t 분류(0 일반 1 작가 3 작품 4 캐릭터 5 메타) \t 쓰인 수 \t 키워드(", "로 구분). 괄호의 \ 는 넣을 때 앱이 붙인다
import csv, pathlib, sys
O = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/assets/tags.tsv"; M = "<키워드>"; out = {}
for r in csv.reader(open(sys.argv[1], encoding="utf-8-sig", newline="")):
    if len(r) != 4 or not r[2].strip().isdigit(): continue
    t = r[0].replace("\\(", "(").replace("\\)", ")").replace("_", " ").strip() if not set(r[0]) <= set("_^:;<>=@.o0-") else r[0]; d = " ".join(r[3].split()); k = d[d.rfind(M) + len(M):].strip() if M in d else ""
    out.setdefault(t, (int(r[2]), "\t".join((t, r[1], r[2].strip(), k[:-1].rstrip() if k.endswith(".") else k))))
s = [x[1] for x in sorted(out.values(), key=lambda x: -x[0])]; assert all(l.count("\t") == 3 for l in s)
O.write_text("\n".join(s) + "\n", encoding="utf-8", newline="\n"); print(len(s), "개", O.stat().st_size, "바이트")
