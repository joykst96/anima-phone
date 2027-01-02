# 빌드와 구조

[English](MAINTENANCE.en.md)

다른 칩이나 다른 모델로 옮기는 방법은 [PORTING.md](PORTING.md)에 있습니다.

- [준비](#준비) · [빌드](#빌드) · [자주 막히는 곳](#자주-막히는-곳) · [폴더](#폴더) · [모델 파일](#모델-파일) · [버전 확인과 릴리즈](#버전-확인과-릴리즈) · [화면의 글과 언어](#화면의-글과-언어) · [태그 자료와 라이선스 고지](#태그-자료와-라이선스-고지)

Windows 11에서 빌드하고 확인했습니다. 다른 운영체제에서는 해 보지 않았습니다.

## 준비

### 1. 도구

- **JDK 25**. `JAVA_HOME`을 설치한 폴더로 설정합니다. 25.0.5.1에서 확인했습니다.
- **Android SDK**: Platform 37.1, Build-Tools 37.0.0. Android Studio의 SDK Manager에서 받습니다. 폰에 설치할 때 쓰는 `adb`는 함께 받는 Platform-Tools에 있습니다. 그 폴더를 `PATH`에 넣으세요.
- **bash**: 엔진을 빌드하는 스크립트에 씁니다. Windows에서는 Git Bash면 됩니다.

Gradle은 따로 깔지 않아도 됩니다. `gradlew`가 9.9.4를 받습니다.

### 2. SDK 위치

`app/local.properties` 파일을 만들고 한 줄을 적습니다. Windows에서는 역슬래시 대신 `/`를 쓰면 됩니다.

```properties
sdk.dir=C:/Users/이름/AppData/Local/Android/Sdk
```

### 3. 라이브러리와 NDK

저장소 맨 위에 `pkg/` 폴더를 만들고 아래 세 가지를 풉니다. `.aar`은 zip 파일이라 그대로 압축을 풀면 됩니다. `pkg/`는 Git이 추적하지 않습니다.

| 받을 것 | 크기 | 풀 곳 |
|---|---|---|
| [onnxruntime-android-qnn 1.29.0](https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android-qnn/1.29.0/onnxruntime-android-qnn-1.29.0.aar) | 9MB | `pkg/ort-android/` |
| [qnn-runtime 2.53.0](https://repo1.maven.org/maven2/com/qualcomm/qti/qnn-runtime/2.53.0/qnn-runtime-2.53.0.aar) | 84MB | `pkg/qnn-runtime-2.53/` |
| [Android NDK r27c](https://github.com/android/ndk/releases/tag/r27c) | 780MB | `pkg/ndk/` |

qnn-runtime은 퀄컴의 라이선스를 따릅니다. 쓰기 전에 안에 든 `LICENSE.pdf`를 읽으세요. 라이브러리만 따로 배포하는 것은 허락되지 않습니다.

풀고 나면 다음 파일과 폴더가 있어야 합니다.

```
pkg/ort-android/headers/onnxruntime_cxx_api.h
pkg/ort-android/jni/arm64-v8a/libonnxruntime.so
pkg/qnn-runtime-2.53/jni/arm64-v8a/libQnnHtp.so
pkg/ndk/android-ndk-r27c/toolchains/
```

## 빌드

저장소 맨 위에서 엔진을 먼저 만들고, 그다음에 앱을 만듭니다. 앱 빌드가 엔진과 라이브러리를 모아 APK에 넣습니다.

```sh
REL=1 bash runner/build.sh engine finder
cd app
./gradlew assembleRelease
```

APK는 저장소의 `app/build/outputs/apk/release/anima-phone-release.apk`에 생깁니다. 위에서 옮겨 간 `app/` 폴더에서 그대로 이어 설치합니다.

```sh
adb install -r build/outputs/apk/release/anima-phone-release.apk
```

단위 테스트와 린트 검사(같은 폴더에서):

```sh
./gradlew testDebugUnitTest lintDebug
```

- GitHub에서도 PR을 올리거나 `main`에 푸시할 때 같은 테스트와 검사를 돌립니다(`.github/workflows/check.yml`). 통과해야 `main`에 들어갑니다. APK 빌드와 NPU로 그림을 만드는 일은 거기서 확인하지 않습니다.
- 릴리즈 빌드도 그 PC의 디버그 키로 서명합니다.
- `REL=1`을 붙이면 엔진을 더 빠른 컴파일 옵션(`-O3`, 부동소수점 계산 순서 바꾸기 허용 등)으로 빌드합니다. 결과가 기본값(`-O2`)과 비트까지 같지는 않습니다. 엔진을 고치고 전과 비교할 때는 두 쪽을 같은 옵션으로 빌드하세요.

## 자주 막히는 곳

- **앱은 빌드됐는데 생성이 안 된다**: 엔진이나 `pkg/`의 라이브러리가 없어도 앱 빌드는 멈추지 않고 경고만 냅니다. APK의 `lib/arm64-v8a/`에 `libanima_engine.so`, `libanima_finder.so`, `libonnxruntime.so`와 `libQnn*.so` 네 개가 모두 있는지 보세요.
- **"앱이 설치되지 않음" 또는 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`**: 다른 키로 서명한 앱이 이미 깔려 있습니다. Releases의 APK와 직접 빌드한 APK도 키가 다릅니다. 지우고 설치해야 하고, 그러면 받은 모델과 앱 안의 이전 결과도 지워집니다. 남길 그림은 먼저 갤러리에 저장하세요.
- **NPU가 없는 기기에서 화면만 보고 싶다**: `BackendProvider.kt`의 `NpuBackend(context)`를 `FakeBackend(context)`로 잠시 바꿉니다. 시험용 그림이 디버그 빌드에만 들어 있어 릴리즈 빌드에서는 되지 않습니다.

## 폴더

- `app/` 안드로이드 앱(Kotlin, Compose). 아래 폴더는 `app/src/main/java/app/anima/phone/`에 있습니다
  - `backend/` 엔진 실행, 모델 다운로드와 파일 검사
  - `ui/` 화면
  - `gen/` 그림 생성과 모델 다운로드의 진행, 대기열, 포그라운드 서비스. NPU가 한 번에 한 장만 그려서 여러 장은 `GenerationController`가 차례로 넘깁니다
  - `data/` 저장, 태그 검색, 라이선스 자료, 버전 확인
  - `wildcard/` 와카아카 와일드카드의 문법, 글로 바꾸기, 다운로드. 규칙은 와카아카의 명세를 따르며, 고치면 `WildcardConformanceTest`를 돌립니다(`app/src/test/resources/wildcard/SOURCE.md`)
- `runner/` 그림 한 장을 만드는 엔진(C++ 실행 파일). 앱이 그림마다 새로 띄우고 표준 입출력으로 명령과 진행 상황을 주고받습니다. 형식은 `engine.cpp` 첫머리에, 앱 없이 돌리는 방법은 [PORTING.md](PORTING.md#앱-없이-엔진만-돌리기)에 있습니다. `finder.cpp`는 인페인트 화면에서 누른 물건을 찾고(SAM 2.1) 구도 제어에 쓸 그림의 깊이를 재는(Depth Anything V2) 프로그램입니다. CPU에서 돕니다.
- `legal/` 앱에 넣는 라이선스 고지와 그것을 만드는 스크립트
- `uni/tags.py`, `uni/tagsen.py` 태그 자료와 영어 뜻 변환
- `docs/` README의 그림. 그림마다 한국어와 영어가 따로 있습니다

디버그 빌드의 `ProbeActivity`는 엔진과 모델 다운로드를 adb로 시험하는 화면입니다. 릴리즈 빌드에는 없습니다.

주석에 나오는 `uni/`, `text/`의 다른 스크립트는 모델을 변환하고 시험할 때 쓴 것으로, 이 저장소에는 없습니다.

## 모델 파일

- 판 = 모델 하나(Turbo 0.2, 1.1 …)입니다. `assets/`는 `app/src/main/assets/`입니다.
- 앱은 `assets/model_source.txt`에 적힌 주소에서 모델 파일을 받고, `assets/models.tsv`의 크기와 SHA-256으로 검사합니다.
- 주소에 커밋이 적혀 있어, 모델 저장소를 고쳐도 이미 배포한 앱은 그 버전에 맞는 파일을 받습니다. 모델을 바꾸면 두 파일을 함께 고쳐야 합니다.
- 모델을 바꿀 때는 새 파일을 먼저 올리고, 그 커밋을 `model_source.txt`에 적은 뒤 앱을 냅니다. 순서가 바뀌면 새 앱이 모델을 받지 못합니다. 옛 커밋은 이미 배포한 앱이 쓰므로 지우지 마세요.
- 업데이트한 앱은 새 목록과 견주어 없거나 달라진 파일만 받습니다. 컴파일된 블록이 바뀌면 판마다 약 3GB를 다시 받습니다. 정확한 크기는 `models.tsv`에서 바뀐 파일을 더해 릴리즈 글에 적으세요. 다시 받지 않은 판의 옛 파일은 앱의 "남은 파일 지우기"로 지웁니다.
- 0.2판의 파일은 모델 폴더 맨 위에, 나머지 판의 파일은 `turbo-v1.1/` 같은 폴더에 있습니다. 맨 위의 파일이 0.2판 것인지 모든 판이 함께 쓰는 것인지는 이름으로 구분합니다(`ModelStore.kt`의 `OWN`). 판마다 다른 파일을 새로 만들면 여기에도 넣으세요.
- 그래프를 만들고 컴파일하는 방법은 [PORTING.md](PORTING.md#변환-순서)에 있습니다.
- 구도 제어와 인페인트의 모델은 `lite/`(약 141MB)에 있고 `models.tsv`에 들어 있습니다. 목록에 `lite/any.bin`이 없으면 구도 제어가, `lite/inpaint.bin`이 없으면 인페인트가 화면에 보이지 않습니다. 희소 어텐션도 목록의 그 판에 `ps0_1024.onnx`가 있을 때만 보입니다. `pl0_1024.onnx`가 없는 판에서는 구도 제어나 인페인트를 쓰는 동안 SPEED를 끌 수 없습니다.
- 포즈 편집(`ui/PoseScreen.kt`, `ui/PoseEditor.kt`, `backend/Pose3d.kt`)은 웹 아니마(웹 브라우저에서 Anima를 돌리는 앱)의 편집기를 옮긴 것입니다. 만든 포즈는 그림이 아니라 관절과 카메라를 적은 `.pose` 파일로 두고, 그릴 때마다 필요한 크기로 그립니다. 3D 인체 모형은 `assets/pose/`에 있는 MHR(Apache 2.0)입니다.
- 물건 찾는 모델(약 166MB, 목록은 `assets/objects.tsv`)은 같은 주소에서 처음 쓸 때 따로 받아 `files/extra`에 둡니다.
- 그림을 만드는 모델은 앱의 `files/models`에 있습니다. 앱을 지우면 받은 파일도 모두 지워집니다.

## 버전 확인과 릴리즈

설정의 "지금 확인"은 GitHub에서 최신 릴리즈의 태그를 읽어 앱의 `versionName`과 견줍니다(`data/UpdateCheck.kt`). 누를 때만 접속합니다.

- **포크해서 배포한다면** `UpdateCheck.kt`의 `PATH`(확인하는 주소)와 `PAGE`(여는 페이지)를 둘 다 자기 저장소로 바꾸세요. 그대로 두면 이 저장소의 앱을 새 버전으로 안내하는데, 서명한 키가 달라 덮어 설치되지도 않습니다.
- GitHub 릴리즈로 배포하지 않는다면 `SettingsScreen.kt`의 `Version(vm)`을 빼고, 그것을 찾는 시험(`UpdateTest.kt`, `EnglishTest.kt`)도 고치세요. 공개된 릴리즈가 없으면 늘 "확인하지 못했습니다"가 나옵니다.
- 새 버전을 낼 때는 `app/build.gradle.kts`의 `versionCode`와 `versionName`을 올리고, 릴리즈 태그에도 `versionName`과 같은 번호를 씁니다(`0.4`면 `v0.4`). 번호가 다르면 최신 앱에서도 새 버전이 있다고 나올 수 있습니다.
- 태그와 `versionName`은 점으로 나눈 숫자 네 개까지로 적습니다(태그 앞의 `v`는 됩니다). 숫자 하나는 여섯 자리까지입니다. `v0.4-beta` 같은 태그는 읽지 못하고, `versionName`에 글자를 붙이면 잘못 견줍니다.
- 초안과 시험판(pre-release)은 알리지 않습니다.

## 화면의 글과 언어

- 글은 `app/src/main/res/values/strings.xml`(영어)과 `values-ko/strings.xml`(한국어)에 있습니다. 한쪽에만 넣거나 `%1$s` 같은 자리가 서로 다르면 `lintDebug`가 실패합니다. 한국어가 아닌 폰에서는 영어로 보이고, 앱의 설정에서 언어를 따로 고를 수 있습니다.
- 백엔드와 대기열 같은 화면 밖의 코드는 문장 대신 `Msg`를 넘기고, 화면에 보일 때 폰의 언어로 바꿉니다.
- 모델, 속도, 참조 방식의 이름은 id로 찾습니다(`backend/Names.kt`).
- 엔진은 실패한 까닭을 한국어로 알리고, 앱이 같은 한국어 문구를 찾아 폰의 언어로 보여 줍니다. 엔진의 글을 고치거나 더하면 두 `strings.xml`과 `backend/EngineWords.kt`도 고칩니다. `WordsTest`가 빠진 것을 찾습니다. 글의 수가 달라지면 그 시험에 적힌 개수도 고칩니다.
- 언어를 더하려면 `values-<언어>/strings.xml`을 만들고 그 안의 `language`에 언어 코드를 적습니다. `res/xml/locales_config.xml`과 `build.gradle.kts`의 `localeFilters`에도 넣습니다. 라이선스 목록은 `legal/build.py`가 `index.<언어>.json`을 만들게 고치고, `LicenseTest.kt`에서 제외하는 이름에도 더합니다.
- 시험용 가짜 백엔드의 상황 이름과 일부 오류 글은 개발할 때만 보여서 한국어로만 있습니다.
- 문서도 짝이 있습니다(`README.md`와 `README.en.md` 등). 한쪽을 고치면 다른 쪽도 고치세요.

## 태그 자료와 라이선스 고지

만들어진 결과가 저장소에 있으니, 내용을 바꿀 때만 필요합니다.

- `uni/tags.py`: [danbooru-tags-kr](https://huggingface.co/datasets/mengod-hf/danbooru-tags-kr)의 CSV를 `assets/tags.tsv`로 바꿉니다. `python uni/tags.py 원본.csv`
- `uni/tagsen.py`: [danbooru-tags-embeddinggemma-2](https://huggingface.co/datasets/joykst96/danbooru-tags-embeddinggemma-2)의 영어 뜻을 `assets/tags.en.txt`로 바꿉니다. 각 줄이 `tags.tsv`의 같은 줄에 있는 태그의 뜻이고, 뜻이 없으면 빈 줄입니다. 그래서 빈 줄을 지우면 안 되고, `tags.py`를 돌린 뒤에는 이것도 다시 돌려야 합니다. `python uni/tagsen.py danbooru-tags-en.csv`
- `legal/build.py`: `legal/src/`의 원문으로 `assets/licenses/`를 만듭니다. 라이브러리나 자료를 더하면 여기에도 적습니다. `pypdf`가 필요합니다. `uv run --no-project --with pypdf python -X utf8 legal/build.py`
