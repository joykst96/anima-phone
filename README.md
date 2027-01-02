<h1>
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/title.dark.svg">
  <img src="docs/title.light.svg" alt="Anima Phone" width="400">
</picture>
</h1>

[English](README.en.md)

[Anima](https://huggingface.co/circlestone-labs/Anima) 2B 모델로 애니메이션풍 그림을 **폰 안에서** 만드는 안드로이드 앱입니다. 계산은 스냅드래곤 NPU로 하고, 프롬프트와 그림을 서버로 보내지 않습니다. 인터넷은 모델을 받거나, 와카아카 와일드카드를 불러오거나, 새 버전을 확인할 때만 씁니다.

CircleStone Labs가 만들거나 승인한 것이 아닌 비공식 앱입니다.

## 지원하는 폰

**Snapdragon 8 Gen 2**가 들어 있고 안드로이드 13 이상인 폰. Galaxy S23+에서만 시험했습니다.

더 새로운 스냅드래곤 8 시리즈(8 Gen 3, 8 Elite 등)에서는 같은 모델을 **호환 모드**로 돌립니다. 시험하지 않아 안 될 수 있습니다. 8s Gen 3와 8 Gen 2보다 오래된 칩, 스냅드래곤이 아닌 칩에서는 돌지 않습니다. 안 되는 기기나 다른 Anima 모델로 직접 옮기려면 [PORTING.md](PORTING.md)를 보세요.

## 설치

1. [Releases](../../releases)에서 APK를 받아 설치합니다.
2. 앱에서 모델을 받습니다. 처음에는 약 5.5GB, 다른 모델을 더 받을 때는 하나에 약 3GB입니다. 인페인트에서 물건을 눌러 선택할 때 쓰는 모델(약 166MB)은 처음 쓸 때 앱의 안내에 따라 따로 받습니다. 파일은 [Hugging Face](https://huggingface.co/joykst96/anima-2b-snapdragon-8gen2)에 있습니다.

앱은 한국어와 영어로 되어 있습니다. 처음에는 폰의 언어를 따르고, 앱의 설정에서 바꿀 수 있습니다.

## 기능

- **모델**: Anima Turbo 0.2, 1.1, 1.2, 1.2b. 8스텝.
- **크기**: 1024급(약 25초)과 512급(약 12초), 비율 1:1 · 2:3 · 3:2 · 9:16 · 16:9. 1:1이면 1024×1024와 512×512입니다. 시간은 Galaxy S23+에서 쟀습니다. LoRA, 참조 그림, 구도 제어, 인페인트를 쓰거나 프롬프트가 아주 길면(부정 프롬프트까지 합쳐 255토큰이 넘으면) 더 걸립니다.
- **SPEED**: 1024급을 가로와 세로가 절반인 크기로 시작해, 마지막 3스텝만 고른 크기로 그립니다(약 25초). 끄면 8스텝을 모두 고른 크기로 그립니다(약 38초).
- **희소 어텐션**: 가까운 곳은 모두 보고 먼 곳은 띄엄띄엄 봅니다. 1024급이 SPEED를 켰을 때 약 3초, 껐을 때 약 8초 빨라집니다. 그림의 세부가 조금 달라집니다. SPEED를 끄고 구도 제어나 인페인트를 쓸 때는 적용되지 않습니다.
- **부정 프롬프트**: 그림에 나오지 않았으면 하는 것을 적습니다. NegPiP 방식입니다.
- **참조 그림**: 그림을 3장까지 넣고, 그림마다 캐릭터, 스타일, 캐릭터+스타일 가운데 무엇을 따라 할지 고릅니다. 서로 다른 두 사람을 그릴 때는 "두 캐릭터"를 켭니다. 이때 캐릭터 참조는 2장까지입니다. SnapRef를 씁니다.
- **구도 제어**: 그림 한 장의 구도나 자세를 따라 그립니다(흑백, 선화, 깊이, 포즈 그림). 비율이 다른 그림은 자를 위치를 고르거나 여백을 넣어 맞춥니다. 포즈는 앱 안의 2D·3D 편집기로 만들 수 있습니다.
- **인페인트**: 마스크로 칠한 곳만 다시 그립니다. "자동 선택"으로 그림 속 물건을 누르면 그 모양대로 칠해집니다. 거친 스케치에서 시작할 수도 있습니다.
- **LoRA**: 그림체나 캐릭터를 더하는 작은 파일입니다. Anima 2B용 LoRA(safetensors)를 그대로 넣습니다. adaLN 층까지 학습한 것도 됩니다. 함께 쓰는 LoRA의 랭크는 합쳐서 64까지, "두 캐릭터"를 켜면 32까지입니다.
- **태그 자동완성**: Danbooru 태그 18만 개를 영어나 한국어로 찾습니다. 후보를 옆으로 밀면 일반, 캐릭터, 작품, 작가로 나눠 봅니다. 영어 화면에서는 뜻이 있는 태그에 짧은 설명이 붙습니다. 생성할 때 겹치거나 끝에 남은 쉼표를 정리합니다.
- **와일드카드**: `{smile|frown}`처럼 적으면 생성할 때마다 하나를 고릅니다. 설정에 [와카아카](https://wakaaka.baepoyong.com) 유저 아이디를 넣으면 그 유저의 와일드카드를 `${이름}`으로 불러 씁니다. 프롬프트와 시드가 같으면 ComfyUI의 Wakaaka Text 노드와 같은 글로 바뀝니다. 와일드카드를 글로 바꾸는 일은 폰 안에서 하고, 서버에는 유저 아이디와 와일드카드 ID만 보냅니다. 한 번 받은 것은 인터넷이 없어도 씁니다.
- **여러 장 만들기**: 생성 단추 옆에서 장수(20장까지)를 고르면 차례로 그립니다. 장마다 시드가 다르고 와일드카드도 새로 뽑습니다. 시드를 고정했으면 1씩 늘립니다. 그리는 동안 "다른 그림 추가"를 눌러 설정을 고친 뒤 "대기열에 추가"를 누르면 이어서 그립니다. 앱이 종료되면 대기열에 남은 것은 사라집니다.
- **버전 확인**: 설정에서 "지금 확인"을 누르면 GitHub에서 최신 버전 번호를 읽어 새 버전이 나왔는지 알려 줍니다. 누르지 않으면 새 버전을 확인하러 접속하지 않습니다. 설치는 [Releases](../../releases)에서 직접 합니다.
- 스텝마다 미리보기, 이전 결과 보기와 다시 쓰기, 갤러리 저장과 공유.
- **DeX**: 창을 넓히면 설정과 그림이 나란히 놓입니다. `Ctrl+Enter`는 생성, `Esc`는 뒤로, 자동완성은 `↑` `↓`와 `Enter`로 고릅니다. 크게 보기에서는 `←` `→`로 넘기고 휠로 확대합니다. 글은 마우스로 드래그해 선택할 수 있습니다.

그리는 동안에는 화면을 켜 두어야 합니다. 화면을 끄거나 다른 앱으로 가면 시스템이 앱을 종료할 수 있습니다.

## 그림을 만드는 방법

### 1. 그래프를 넷으로 나눕니다

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/graph-split.dark.svg">
  <img src="docs/graph-split.light.svg" alt="28레이어가 이어진 그래프 하나는 약 3.7GB로 프로세스당 NPU 한도 3.47GB를 넘습니다. 8비트로 줄이고 7레이어씩 그래프 네 개로 나눠 작업 프로세스 둘이 두 개씩 올립니다. 프로세스마다 약 1.5GB입니다. 네 그래프를 차례로 지나면 1스텝입니다.">
</picture>

NPU는 칩 안에서 AI 계산을 맡는 장치이고, 그래프는 모델의 계산을 NPU용으로 컴파일한 것입니다. 프로세스 하나가 쓸 수 있는 NPU 메모리에는 한도가 있어서, 폰의 램이 남아 있어도 그보다 큰 그래프는 올라가지 않습니다.

### 2. 쓰임이 다른 그래프를 함께 넣습니다

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/graph-kinds.dark.svg">
  <img src="docs/graph-kinds.light.svg" alt="통합 그래프에는 LoRA, 참조 그림, LLLite를 끼울 수 있습니다. 경량 그래프는 끼울 수 없는 대신 빠릅니다. 희소 어텐션 그래프는 가까운 곳은 모두, 먼 곳은 띄엄띄엄 보아 큰 그림을 더 빨리 그립니다. 통합과 경량은 512용과 1024용이, 희소 어텐션은 1024용만 있고, 모두 8비트 가중치 한 벌을 함께 씁니다.">
</picture>

프롬프트와 부정 프롬프트를 합쳐 255토큰이 넘으면 LoRA나 참조 그림이 없어도 통합 그래프를 씁니다. LLLite는 구도 제어와 인페인트에 쓰는 작은 추가 모델입니다. 희소 어텐션은 앱에서 켜고 끕니다.

### 3. 상황에 맞게 조립합니다

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/graph-assembly.dark.svg">
  <img src="docs/graph-assembly.light.svg" alt="8스텝에 걸리는 시간. SPEED를 켠 1024급은 작은 그래프로 5스텝, 전환 약 2.5초, 큰 그래프로 3스텝을 그려 16.6초입니다. 희소 어텐션을 켜면 13.9초, LoRA나 참조 그림을 쓰면 21.3초, SPEED를 끄면 29.6초, 512급은 4.8초입니다.">
</picture>

메모리를 아끼려고 지금 쓰는 그래프만 올려 두므로, 다른 그래프로 바꿀 때마다 시간이 듭니다. 작게 시작해 크게 끝내는 방식이 SPEED입니다. 그림의 시간은 Galaxy S23+에서 잰 8스텝만의 시간입니다. 중간에 그래프를 바꾸는 시간은 들어 있고, 프롬프트 읽기, 처음에 모델 올리기, 마무리(디코드)는 뺐습니다.

그래프의 입출력과 만드는 방법은 [PORTING.md](PORTING.md)에 있습니다.

## 직접 빌드하기

준비물과 순서는 [MAINTENANCE.md](MAINTENANCE.md)에 있습니다.

## 라이선스

- **이 저장소의 코드**: MIT. 다른 곳에서 가져온 부분은 [LICENSE](LICENSE)에 적었습니다.
- **모델과 그 변환본**: [CircleStone Labs Non-Commercial License](https://huggingface.co/circlestone-labs/Anima/blob/main/LICENSE.md). **비상업 용도로만** 쓸 수 있습니다. NVIDIA Open Model License도 적용됩니다. Built on NVIDIA Cosmos.
- **태그 자료**(`app/src/main/assets/tags.tsv`): mengod-hf의 [danbooru-tags-kr](https://huggingface.co/datasets/mengod-hf/danbooru-tags-kr)(CC BY 4.0)에서 설명을 빼고 많이 쓰인 순으로 정렬했습니다. 원본 자료의 라이선스 고지는 `app/src/main/assets/licenses/danbooru-tags-kr.txt`에 있습니다. 영어 화면에 보이는 태그의 뜻(`tags.en.txt`)은 [danbooru-tags-embeddinggemma-2](https://huggingface.co/datasets/joykst96/danbooru-tags-embeddinggemma-2)(CC BY 4.0)에서 가져왔습니다. 기계 번역이라 이름이 틀린 것이 있을 수 있습니다.
- **APK에 든 라이브러리**: ONNX Runtime(MIT), Qualcomm AI Engine Direct(Qualcomm 라이선스). 퀄컴 라이브러리는 이 저장소에 없습니다.

전문은 앱의 라이선스 화면과 `app/src/main/assets/licenses/`에 있습니다. 모델 가중치는 이 저장소에 없습니다.

## 고마운 것들

CircleStone Labs · Comfy Org(Anima), [kohya-ss](https://huggingface.co/kohya-ss/Anima-LLLite) · [toyxyz](https://huggingface.co/toyxyz/Anima_ControlNet-LLLite)(LLLite), [Depth Anything](https://huggingface.co/depth-anything/Depth-Anything-V2-Small)(깊이), Meta(SAM 2.1), NVIDIA(Cosmos), Alibaba(Qwen3, Qwen-Image VAE), [sorryhyun](https://github.com/sorryhyun/ComfyUI-Spectrum-KSampler)(SPEED, 픽셀 디코더), [ruwwww](https://github.com/ruwwww/ComfyUI-SPEED)(SPEED), [ArcAnima](https://github.com/ArcAnima/SnapRef)(SnapRef), [hako-mikan](https://github.com/hako-mikan/sd-webui-negpip)(NegPiP), [mengod-hf](https://huggingface.co/datasets/mengod-hf/danbooru-tags-kr)(한글 태그), ComfyUI, ONNX Runtime.
