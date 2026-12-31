# Anima Phone

[Anima](https://huggingface.co/circlestone-labs/Anima) 2B 모델로 애니메이션풍 그림을 **폰 안에서** 만드는 안드로이드 앱입니다. 계산은 스냅드래곤 NPU로 하고, 프롬프트와 그림을 서버로 보내지 않습니다. 인터넷은 모델을 받을 때와 와카아카 와일드카드를 불러올 때만 씁니다.

CircleStone Labs가 만들거나 승인한 것이 아닌 비공식 앱입니다.

*An unofficial Android app that runs the Anima 2B image model on-device on the Snapdragon 8 Gen 2 NPU. The app UI is in Korean.*

## 되는 폰

**Snapdragon 8 Gen 2** 폰의 안드로이드 13 이상. Galaxy S23+에서만 시험했습니다. 모델이 이 칩의 NPU에 맞춰 컴파일되어 있어 다른 칩에서는 돌지 않습니다. 다른 스냅드래곤이나 다른 Anima 모델로 옮겨 보려면 [PORTING.md](PORTING.md)를 보세요.

## 설치

1. [Releases](../../releases)에서 APK를 받아 설치합니다.
2. 앱에서 모델을 받습니다. 처음 받는 판은 약 4.7GB, 그다음 판부터는 약 2.6GB입니다. 파일은 [Hugging Face](https://huggingface.co/joykst96/anima-2b-snapdragon-8gen2)에 있습니다.

## 기능

- **모델**: Anima Turbo 0.2, 1.1, 1.2, 1.2b. 8스텝.
- **크기**: 1024급(약 26초)과 512급(약 13초), 비율 1:1 · 2:3 · 3:2 · 9:16 · 16:9. 시간은 Galaxy S23+에서 잰 값이고, LoRA나 참조 그림을 쓰거나 글이 255토큰을 넘으면 더 걸립니다.
- **부정 프롬프트**: NegPiP 방식.
- **참조 그림**: SnapRef. 캐릭터, 스타일, 캐릭터+스타일, 두 캐릭터. 3장까지.
- **LoRA**: Anima 2B용 safetensors 파일을 그대로 넣습니다. adaln 층까지 학습한 LoRA도 됩니다.
- **태그 자동완성**: Danbooru 태그 18만 개를 영어나 한글로 찾습니다. 후보를 옆으로 밀면 일반, 캐릭터, 작품, 작가로 나눠 봅니다.
- **와일드카드**: `{smile|frown}`처럼 적으면 생성할 때마다 하나를 고릅니다. 설정에 [와카아카](https://wakaaka.baepoyong.com) 유저 아이디를 넣으면 그 유저의 와일드카드를 `${이름}`으로 불러 씁니다. 같은 글과 시드면 와카아카 ComfyUI 노드의 Wakaaka Text와 같은 글이 나옵니다. 프롬프트는 폰 안에서 펼치고, 서버에는 유저 아이디와 와일드카드 ID만 보냅니다. 한 번 받은 것은 인터넷이 없어도 씁니다.
- **여러 장 만들기**: 생성 단추 옆에서 장수(20장까지)를 고르면 차례로 그립니다. 장마다 시드가 다르고 와일드카드도 새로 뽑습니다. 시드를 고정했으면 1씩 늘립니다. 그리는 동안 "다른 그림 추가"로 다음에 그릴 것을 대기열에 넣을 수 있습니다. 앱이 종료되면 기다리던 그림은 사라집니다.
- **버전 확인**: 설정에서 "지금 확인"을 누르면 GitHub에서 최신 버전 번호를 읽어 새 버전이 나왔는지 알려 줍니다. 누르지 않으면 접속하지 않습니다. 설치는 [Releases](../../releases)에서 직접 합니다.
- 스텝마다 미리보기, 이전 결과 보기와 다시 쓰기, 갤러리 저장과 공유.
- **DeX**: 창을 넓히면 설정과 그림이 나란히 놓입니다. `Ctrl+Enter`는 생성, `Esc`는 뒤로, 자동완성은 `↑` `↓`와 `Enter`로 고릅니다. 크게 보기에서는 `←` `→`로 넘기고 휠로 확대합니다.

그리는 동안에는 화면을 켜 두어야 합니다. 화면을 끄거나 다른 앱으로 가면 시스템이 앱을 종료할 수 있습니다.

## 직접 빌드하기

준비물과 순서는 [MAINTENANCE.md](MAINTENANCE.md)에 있습니다.

## 라이선스

- **이 저장소의 코드**: MIT. 다른 곳에서 가져온 부분은 [LICENSE](LICENSE)에 적었습니다.
- **모델과 그 변환본**: [CircleStone Labs Non-Commercial License](https://huggingface.co/circlestone-labs/Anima/blob/main/LICENSE.md). **비상업 용도로만** 쓸 수 있습니다. NVIDIA Open Model License도 적용됩니다. Built on NVIDIA Cosmos.
- **태그 자료**(`app/src/main/assets/tags.tsv`): mengod-hf의 [danbooru-tags-kr](https://huggingface.co/datasets/mengod-hf/danbooru-tags-kr)(CC BY 4.0)에서 설명을 빼고 많이 쓰인 순으로 정렬했습니다. 상위 자료의 고지는 `app/src/main/assets/licenses/danbooru-tags-kr.txt`에 있습니다.
- **APK에 든 라이브러리**: ONNX Runtime(MIT), Qualcomm AI Engine Direct(Qualcomm 라이선스). 퀄컴 라이브러리는 이 저장소에 없습니다.

전문은 앱의 라이선스 화면과 `app/src/main/assets/licenses/`에 있습니다. 모델 가중치는 이 저장소에 없습니다.

## 고마운 것들

CircleStone Labs · Comfy Org(Anima), NVIDIA(Cosmos), Alibaba(Qwen3, Qwen-Image VAE), [sorryhyun](https://github.com/sorryhyun/ComfyUI-Spectrum-KSampler)(SPEED, 픽셀 디코더), [ruwwww](https://github.com/ruwwww/ComfyUI-SPEED)(SPEED), [ArcAnima](https://github.com/ArcAnima/SnapRef)(SnapRef), [hako-mikan](https://github.com/hako-mikan/sd-webui-negpip)(NegPiP), [mengod-hf](https://huggingface.co/datasets/mengod-hf/danbooru-tags-kr)(한글 태그), ComfyUI, ONNX Runtime.
