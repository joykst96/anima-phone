# 라이선스 고지를 앱(assets/licenses)과 허깅페이스 업로드 폴더(work/hf)에 같은 내용으로 만든다. build.py [hf]
# 원문: legal/src(2026-12-23에 받음. danbooru-tags-kr은 2026-12-30, 리비전 79298beee924. danbooru-tags-en은 2027-01-02, 리비전 50ad2f0a1388). 고지 본문: legal/NOTICE-model.txt. hf를 주면 models.tsv와 objects.tsv의 파일을 해시로 찾아 하드링크로 모은다
import hashlib, json, os, pathlib, re, shutil, sys
import pypdf
R = pathlib.Path(__file__).resolve().parent.parent; S = R / "legal/src"; A = R / "app/src/main/assets/licenses"
rd = lambda p: (S / p).read_text(encoding="utf-8", errors="replace").replace("\r\n", "\n").strip() + "\n"
nv = "\n".join(p.extract_text() for p in pypdf.PdfReader(S / "nvidia.pdf").pages)
nv = re.sub(r"[ \t]+\n", "\n", nv).strip() + "\n"
assert "Built on NVIDIA Cosmos" in re.sub(r"\s+", " ", nv) and "Licensed by NVIDIA Corporation" in re.sub(r"\s+", " ", nv)
T = {"circlestone-1.2.txt": rd("anima_LICENSE.md"), "circlestone-1.0.txt": rd("turbolora_LICENSE.md"), "nvidia-open-model.txt": nv, "apache-2.0.txt": rd("snapref_LICENSE"),
     "snapref-notice.txt": rd("snapref3_NOTICE.txt"), "pixel-decoder-notice.txt": rd("pixel_NOTICE.md"),
     "speed-mit.txt": rd("speed_LICENSE"), "danbooru-tags-kr.txt": rd("danbooru_tags_kr_LICENSE"), "danbooru-tags-en.txt": rd("danbooru_tags_en_NOTICE"), "onnxruntime-mit.txt": rd("ort_LICENSE"), "onnxruntime-third-party.txt": rd("ort_ThirdPartyNotices.txt"), "qualcomm-notice.txt": rd("qnn_NOTICE.txt"), "mhr-notice.txt": rd("mhr_NOTICE.txt")}
notice = (R / "legal/NOTICE-model.txt").read_text(encoding="utf-8")
CS = "CircleStone 비상업 라이선스"; e = lambda name, by, lic, change, url, *f: dict(name=name, by=by, license=lic, change=change, url=url, files=list(f))
index = dict(
    summary="이 앱은 Anima 모델을 고쳐서 쓰는 비공식 앱입니다. CircleStone Labs가 만들거나 승인한 것이 아닙니다. 모델은 비상업 용도로만 쓸 수 있습니다. 만든 그림은 라이선스가 정한 범위에서 상업적으로도 쓸 수 있습니다.",
    credit="Built on NVIDIA Cosmos", notice="notice.txt",
    models=[
        e("Anima base v1.0", "CircleStone Labs", CS + " v1.2, NVIDIA Open Model License", "int8로 줄이고 NPU용으로 변환", "https://huggingface.co/circlestone-labs/Anima", "circlestone-1.2.txt", "nvidia-open-model.txt"),
        e("Anima Turbo LoRA v0.2", "CircleStone Labs", CS + " v1.0", "Anima에 합침", "https://huggingface.co/circlestone-labs/Anima-Official-LoRAs", "circlestone-1.0.txt"),
        e("Anima Turbo v1.1, v1.2, v1.2b", "CircleStone Labs", CS + " v1.2, NVIDIA Open Model License", "int8로 줄이고 NPU용으로 변환", "https://huggingface.co/circlestone-labs/Anima", "circlestone-1.2.txt", "nvidia-open-model.txt"),
        e("Anima Pixel Decoder", "sorryhyun", CS + " v1.2", "NPU용으로 변환", "https://huggingface.co/sorryhyun/anima-pixel-decoder", "pixel-decoder-notice.txt", "circlestone-1.2.txt"),
        e("SnapRef v3", "ArcAnima", "가중치 " + CS + " v1.2, 코드 Apache 2.0", "합치고 int8로 줄임", "https://github.com/ArcAnima/SnapRef", "snapref-notice.txt", "circlestone-1.2.txt", "apache-2.0.txt"),
        e("Qwen3-0.6B-Base", "Alibaba Cloud", "Apache 2.0", "ONNX로 변환하고 int8로 줄임", "https://huggingface.co/Qwen/Qwen3-0.6B-Base", "apache-2.0.txt"),
        e("T5 토크나이저", "Google", "Apache 2.0", "낱말 표를 한 파일로 묶음", "https://huggingface.co/google-t5/t5-base", "apache-2.0.txt"),
        e("Qwen-Image VAE", "Alibaba Cloud", "Apache 2.0", "ONNX와 NPU용으로 변환", "https://huggingface.co/Qwen/Qwen-Image", "apache-2.0.txt"),
        e("SAM 2.1 Hiera Base+", "Meta", "Apache 2.0", "ONNX로 변환하고 가중치를 fp16으로 줄임", "https://huggingface.co/facebook/sam2.1-hiera-base-plus", "apache-2.0.txt"),
        e("Anima LLLite (any-test-like v2, inpainting v2)", "kohya-ss", CS + " v1.2", "NPU용으로 변환", "https://huggingface.co/kohya-ss/Anima-LLLite", "circlestone-1.2.txt"),
        e("Anima ControlNet-LLLite (3dpose outline)", "toyxyz", CS + " v1.2", "NPU용으로 변환", "https://huggingface.co/toyxyz/Anima_ControlNet-LLLite", "circlestone-1.2.txt"),
        e("Depth Anything V2 Small", "Depth Anything", "Apache 2.0", "ONNX로 변환", "https://huggingface.co/depth-anything/Depth-Anything-V2-Small", "apache-2.0.txt")],
    software=[
        e("ONNX Runtime", "Microsoft", "MIT", "", "https://github.com/microsoft/onnxruntime", "onnxruntime-mit.txt", "onnxruntime-third-party.txt"),
        e("Qualcomm AI Engine Direct", "Qualcomm Technologies, Inc.", "Qualcomm 독점 라이선스", "", "https://www.qualcomm.com/developer/software/qualcomm-ai-engine-direct-sdk", "qualcomm-notice.txt"),
        e("Android Jetpack (Compose 등)", "The Android Open Source Project", "Apache 2.0", "", "https://developer.android.com/jetpack", "apache-2.0.txt"),
        e("SPEED(ComfyUI-Spectrum-KSampler, ComfyUI-SPEED)", "sorryhyun, A. Izzuddin Al Faruq", "MIT", "C++로 옮김", "https://github.com/sorryhyun/ComfyUI-Spectrum-KSampler", "speed-mit.txt"),
        e("danbooru-tags-kr (태그 자동완성 자료)", "mengod-hf", "CC BY 4.0(상위 자료는 전문 참고)", "2026-12-25판에서 설명을 빼고 키워드만 남겨 많이 쓰인 순으로 정렬", "https://huggingface.co/datasets/mengod-hf/danbooru-tags-kr", "danbooru-tags-kr.txt"),
        e("danbooru-tags-embeddinggemma-2 (영어 태그 뜻)", "joykst96", "CC BY 4.0(상위 자료는 전문 참고)", "영어 뜻만 남기고, 이름을 되풀이할 뿐인 뜻은 뺌", "https://huggingface.co/datasets/joykst96/danbooru-tags-embeddinggemma-2", "danbooru-tags-en.txt"),
        e("MHR(Momentum Human Rig)", "Meta", "Apache 2.0", "포즈 편집에 쓸 네 체형만 가벼운 모형으로 줄임", "https://github.com/facebookresearch/MHR", "mhr-notice.txt", "apache-2.0.txt"),
        e("Kotlin, kotlinx.coroutines", "JetBrains", "Apache 2.0", "", "https://github.com/Kotlin", "apache-2.0.txt")],
    thanks=[dict(name="NegPiP", by="hako-mikan", text="부정 프롬프트 방식의 아이디어", url="https://github.com/hako-mikan/sd-webui-negpip")])
titles = {"notice.txt": "모델 고지", "circlestone-1.2.txt": "CircleStone Labs Non-Commercial License v1.2", "circlestone-1.0.txt": "CircleStone Labs Non-Commercial License v1.0", "nvidia-open-model.txt": "NVIDIA Open Model License Agreement",
          "apache-2.0.txt": "Apache License 2.0", "snapref-notice.txt": "SnapRef v3 NOTICE", "pixel-decoder-notice.txt": "Anima Pixel Decoder NOTICE", "speed-mit.txt": "SPEED License (MIT)", "danbooru-tags-kr.txt": "danbooru-tags-kr License and Attribution", "danbooru-tags-en.txt": "danbooru-tags-embeddinggemma-2 NOTICE", "onnxruntime-mit.txt": "ONNX Runtime License (MIT)", "onnxruntime-third-party.txt": "ONNX Runtime Third Party Notices", "qualcomm-notice.txt": "Qualcomm NOTICE", "mhr-notice.txt": "MHR NOTICE"}
EN = {  # 영어 화면의 글(index.en.json). 전문은 두 언어에서 같은 파일을 쓴다
    index["summary"]: "This is an unofficial app that uses modified Anima models. It is not made or endorsed by CircleStone Labs. The models are for non-commercial use only. Images you generate may also be used commercially, within the limits of the license.",
    CS + " v1.2, NVIDIA Open Model License": "CircleStone Non-Commercial License v1.2, NVIDIA Open Model License",
    CS + " v1.0": "CircleStone Non-Commercial License v1.0", CS + " v1.2": "CircleStone Non-Commercial License v1.2",
    "가중치 " + CS + " v1.2, 코드 Apache 2.0": "CircleStone Non-Commercial License v1.2 (weights), Apache 2.0 (code)",
    "int8로 줄이고 NPU용으로 변환": "Quantized to int8 and converted for the NPU", "Anima에 합침": "Merged into Anima", "NPU용으로 변환": "Converted for the NPU",
    "합치고 int8로 줄임": "Merged and quantized to int8", "ONNX로 변환하고 int8로 줄임": "Converted to ONNX and quantized to int8", "ONNX와 NPU용으로 변환": "Converted to ONNX and for the NPU", "ONNX로 변환": "Converted to ONNX", "ONNX로 변환하고 가중치를 fp16으로 줄임": "Converted to ONNX and reduced the weights to fp16",
    "T5 토크나이저": "T5 tokenizer", "낱말 표를 한 파일로 묶음": "Packed the vocabulary into one file", "Qualcomm 독점 라이선스": "Qualcomm proprietary license",
    "Android Jetpack (Compose 등)": "Android Jetpack (Compose and others)", "C++로 옮김": "Ported to C++",
    "danbooru-tags-embeddinggemma-2 (영어 태그 뜻)": "danbooru-tags-embeddinggemma-2 (English tag meanings)", "영어 뜻만 남기고, 이름을 되풀이할 뿐인 뜻은 뺌": "Kept only the English definitions and removed those that just repeat the tag name",
    "danbooru-tags-kr (태그 자동완성 자료)": "danbooru-tags-kr (tag suggestion data)", "CC BY 4.0(상위 자료는 전문 참고)": "CC BY 4.0 (see the full text for upstream sources)",
    "2026-12-25판에서 설명을 빼고 키워드만 남겨 많이 쓰인 순으로 정렬": "From the 2026-12-25 edition: removed the descriptions, kept only the keywords and sorted by usage",
    "MHR(Momentum Human Rig)": "MHR (Momentum Human Rig)", "포즈 편집에 쓸 네 체형만 가벼운 모형으로 줄임": "Reduced to a light mesh with the four body types used for pose editing",
    "부정 프롬프트 방식의 아이디어": "The idea behind the negative prompt method", "모델 고지": "Model notices"}
used = {"notice.txt"} | {f for g in ("models", "software") for x in index[g] for f in x["files"]}; assert used == set(titles) == set(T) | {"notice.txt"}
index["titles"] = titles
def en(x): return {k: en(v) for k, v in x.items()} if isinstance(x, dict) else [en(v) for v in x] if isinstance(x, list) else EN.get(x, x)
english = json.dumps(en(index), ensure_ascii=False, indent=1) + "\n"; assert not re.search("[가-힣]", english), re.findall('.*[가-힣].*', english)
shutil.rmtree(A, ignore_errors=True); A.mkdir(parents=True); w = lambda p, t: p.write_text(t, encoding="utf-8", newline="\n")
for k, v in {**T, "notice.txt": notice}.items(): w(A / k, v)
w(A / "index.json", json.dumps(index, ensure_ascii=False, indent=1) + "\n"); w(A / "index.en.json", english); print("앱:", len(list(A.iterdir())), "개,", sum(f.stat().st_size for f in A.iterdir()) // 1024, "KB")
if sys.argv[1:] == ["hf"]:
    H = R / "work/hf"; shutil.rmtree(H, ignore_errors=True); H.mkdir(parents=True); by = {}
    for d in ("work", "text"):
        for f in (R / d).rglob("*"):
            if f.is_file() and "hf" not in f.parts: by.setdefault(f.stat().st_size, []).append(f)
    sha = lambda f: hashlib.file_digest(open(f, "rb"), "sha256").hexdigest(); bad = []
    for h, n, p in (l.split("\t") for l in "".join((R / "app/src/main/assets" / t).read_text() for t in ("models.tsv", "objects.tsv")).split("\n") if l):
        f = next((c for c in by.get(int(n), []) if sha(c) == h), None)
        if not f: bad.append(p); continue
        (H / p).parent.mkdir(exist_ok=True); os.link(f, H / p)
    print("PC에 없는 파일:", bad)
    w(H / "NOTICE.txt", notice); w(H / "LICENSE.md", T["circlestone-1.2.txt"]); (H / "licenses").mkdir()
    for k in ("circlestone-1.0.txt", "nvidia-open-model.txt", "apache-2.0.txt", "snapref-notice.txt", "pixel-decoder-notice.txt"): w(H / "licenses" / k, T[k])
    w(H / "README.md", (R / "legal/README-hf.md").read_text(encoding="utf-8"))
    print("HF:", sum(1 for f in H.rglob("*") if f.is_file()), "개,", round(sum(f.stat().st_size for f in H.rglob("*") if f.is_file()) / 1e9, 2), "GB")
