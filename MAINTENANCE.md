# 빌드와 구조

다른 칩이나 다른 모델로 옮기는 방법은 [PORTING.md](PORTING.md)에 있습니다.

- [준비](#준비) · [빌드](#빌드) · [자주 막히는 곳](#자주-막히는-곳) · [폴더](#폴더) · [모델 파일](#모델-파일) · [태그 자료와 라이선스 고지](#태그-자료와-라이선스-고지)

Windows 11에서 빌드하고 확인했습니다. 다른 운영체제에서는 해 보지 않았습니다.

## 준비

### 1. 도구

- **JDK 25**. `JAVA_HOME`이 가리키게 합니다. 25.0.5.1에서 확인했습니다.
- **Android SDK**: Platform 37.1, Build-Tools 37.0.0. Android Studio의 SDK Manager에서 받습니다.
- **bash**: 엔진을 빌드하는 스크립트에 씁니다. Windows에서는 Git Bash면 됩니다.

Gradle은 따로 깔지 않아도 됩니다. `gradlew`가 9.9.4를 받습니다.

### 2. SDK 위치

`app/local.properties` 파일을 만들고 한 줄을 적습니다. Windows에서는 역슬래시 대신 `/`를 쓰면 됩니다.

```properties
sdk.dir=C:/Users/이름/AppData/Local/Android/Sdk
```

### 3. 라이브러리와 NDK

저장소 맨 위에 `pkg/` 폴더를 만들고 아래 세 가지를 풉니다. `.aar`은 zip 파일이라 그대로 압축을 풀면 됩니다. `pkg/`는 git에서 빠집니다.

| 받을 것 | 크기 | 풀 곳 |
|---|---|---|
| [onnxruntime-android-qnn 1.29.0](https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android-qnn/1.29.0/onnxruntime-android-qnn-1.29.0.aar) | 9MB | `pkg/ort-android/` |
| [qnn-runtime 2.53.0](https://repo1.maven.org/maven2/com/qualcomm/qti/qnn-runtime/2.53.0/qnn-runtime-2.53.0.aar) | 84MB | `pkg/qnn-runtime-2.53/` |
| [Android NDK r27c](https://github.com/android/ndk/releases/tag/r27c) | 780MB | `pkg/ndk/` |

qnn-runtime은 퀄컴의 라이선스를 따릅니다. 쓰기 전에 안에 든 `LICENSE.pdf`를 읽으세요. 라이브러리만 따로 배포하는 것은 허락되지 않습니다.

풀고 나면 이 파일들이 있어야 합니다.

```
pkg/ort-android/headers/onnxruntime_cxx_api.h
pkg/ort-android/jni/arm64-v8a/libonnxruntime.so
pkg/qnn-runtime-2.53/jni/arm64-v8a/libQnnHtp.so
pkg/ndk/android-ndk-r27c/toolchains/
```

## 빌드

저장소 맨 위에서 엔진을 먼저 만들고, 그다음에 앱을 만듭니다. 앱 빌드가 엔진과 라이브러리를 모아 APK에 넣습니다.

```sh
REL=1 bash runner/build.sh engine
cd app
./gradlew assembleRelease
```

APK는 `app/build/outputs/apk/release/anima-phone-release.apk`에 생깁니다. 폰에 설치하려면:

```sh
adb install -r build/outputs/apk/release/anima-phone-release.apk
```

시험과 검사:

```sh
./gradlew testDebugUnitTest lintDebug
```

- 깃허브에서도 PR과 `main`마다 같은 시험과 검사를 돌리고(`.github/workflows/check.yml`), 통과해야 `main`에 들어갑니다. APK 빌드와 NPU 생성은 거기서 확인하지 않습니다.
- 릴리즈 빌드도 그 PC의 디버그 키로 서명합니다.
- `REL=1`은 빠른 수학 옵션입니다. 결과가 기본값(`-O2`)과 비트까지 같지는 않습니다. 엔진을 고치고 전과 비교할 때는 두 쪽을 같은 옵션으로 빌드하세요.

## 자주 막히는 곳

- **앱은 빌드됐는데 생성이 안 된다**: 엔진이나 `pkg/`의 라이브러리가 없어도 앱 빌드는 멈추지 않고 경고만 냅니다. APK의 `lib/arm64-v8a/`에 `libanima_engine.so`, `libonnxruntime.so`, `libQnn*.so` 네 개가 있는지 보세요.
- **"앱이 설치되지 않음" 또는 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`**: 다른 키로 서명한 앱이 이미 깔려 있습니다. Releases의 APK와 직접 빌드한 APK도 키가 다릅니다. 지우고 설치해야 하고, 그러면 받은 모델도 지워집니다.
- **NPU가 없는 기기에서 화면만 보고 싶다**: `BackendProvider.kt`에서 `FakeBackend`를 고릅니다. 디버그 빌드에서만 됩니다.

## 폴더

- `app/` 안드로이드 앱(Kotlin, Compose)
  - `backend/` 엔진 실행, 모델 받기와 검사
  - `ui/` 화면
  - `gen/` 생성과 받기의 흐름, 대기열, 포그라운드 서비스. NPU가 한 번에 한 장만 그려서 여러 장은 `GenerationController`가 차례로 넘깁니다
  - `data/` 저장, 태그 검색, 라이선스 자료, 버전 확인
  - `wildcard/` 와카아카 와일드카드의 문법, 전개, 받기. 규칙은 와카아카의 명세를 따르며, 고치면 `WildcardConformanceTest`를 돌립니다(`app/src/test/resources/wildcard/SOURCE.md`)
- `runner/` 그림 한 장을 만드는 엔진(C++ 실행 파일). 앱이 그림마다 새로 띄우고 표준 입출력으로 이야기합니다. 형식은 `engine.cpp` 첫머리에 있습니다.
- `legal/` 앱에 넣는 라이선스 고지와 그것을 만드는 스크립트
- `uni/tags.py` 태그 자료 변환

디버그 빌드의 `ProbeActivity`는 adb에서 엔진과 모델 받기를 시험하는 화면입니다. 릴리즈 빌드에는 없습니다.

주석에 나오는 `uni/`, `text/`의 다른 스크립트는 모델을 변환하고 시험할 때 쓴 것으로, 이 저장소에는 없습니다.

## 모델 파일

- 앱은 `assets/model_source.txt`의 주소에서 받고, `assets/models.tsv`의 크기와 SHA-256으로 검사합니다.
- 주소에 커밋이 적혀 있어, 모델 저장소를 고쳐도 이미 나간 앱은 자기에게 맞는 파일을 받습니다. 모델을 바꾸면 두 파일을 함께 고쳐야 합니다.
- 모델을 바꿀 때는 새 파일을 먼저 올리고, 그 커밋을 `model_source.txt`에 적은 뒤 앱을 냅니다. 순서가 바뀌면 새 앱이 모델을 받지 못합니다. 옛 커밋은 이미 나간 앱이 쓰므로 지우지 마세요.
- 업데이트한 앱은 SHA-256이 달라진 파일만 다시 받습니다. 컴파일된 블록이 바뀌면 판마다 약 2.5GB이니 릴리즈 글에 적으세요. 다시 받지 않은 판의 옛 파일은 앱의 "남은 파일 지우기"로 지웁니다.
- 그래프를 만들고 컴파일하는 방법은 [PORTING.md](PORTING.md#변환-순서)에 있습니다.
- 받은 파일은 앱의 `files/models`에 있습니다. 앱을 지우면 함께 지워집니다.

## 버전 확인과 릴리즈

설정의 "지금 확인"은 GitHub에서 최신 릴리즈의 태그를 읽어 앱의 `versionName`과 견줍니다(`data/UpdateCheck.kt`). 누를 때만 접속합니다.

- **포크해서 배포한다면** `UpdateCheck.kt`의 `PATH`(확인하는 주소)와 `PAGE`(여는 페이지)를 둘 다 자기 저장소로 바꾸세요. 그대로 두면 이 저장소의 앱을 새 버전으로 안내하는데, 서명한 키가 달라 덮어 설치되지도 않습니다.
- GitHub 릴리즈로 배포하지 않는다면 `SettingsScreen.kt`의 `Version(vm)`을 빼세요. 공개된 릴리즈가 없으면 늘 "확인하지 못했습니다"가 나옵니다.
- 새 버전을 낼 때는 `app/build.gradle.kts`의 `versionCode`와 `versionName`을 올리고, 태그를 `versionName`과 같은 번호로 짓습니다(`0.4`면 `v0.4`). 번호가 다르면 최신 앱에서도 새 버전이 있다고 나올 수 있습니다.
- 태그와 `versionName`에는 숫자와 점만 씁니다(태그 앞의 `v`는 됩니다). `v0.4-beta` 같은 태그는 읽지 못하고, `versionName`에 글자를 붙이면 잘못 견줍니다.
- 초안과 시험판(pre-release)은 알리지 않습니다.

## 화면의 글과 언어

- 글은 `app/src/main/res/values/strings.xml`(영어)과 `values-ko/strings.xml`(한국어)에 있습니다. 한쪽에만 넣거나 `%1$s` 같은 자리가 서로 다르면 `lintDebug`가 실패합니다. 한국어가 아닌 폰에서는 영어로 보입니다.
- 화면 밖(백엔드, 대기열)에서는 문장 대신 `Msg`를 넘기고, 보일 때 그 언어의 글로 바꿉니다.
- 모델, 속도, 참조 방식의 이름은 id로 찾습니다(`backend/Names.kt`).
- 엔진은 실패한 까닭을 한국어로 알리고, 앱이 같은 한국어 문구를 찾아 옮깁니다. 엔진의 글을 고치거나 더하면 두 `strings.xml`과 `backend/EngineWords.kt`도 고칩니다. `WordsTest`가 빠진 것을 찾습니다.
- 언어를 더하면 `values-<언어>/`, `res/xml/locales_config.xml`, `build.gradle.kts`의 `localeFilters`, 라이선스 목록(`legal/build.py`)에 넣습니다.
- 시험용 가짜 백엔드의 글은 개발할 때만 보여서 한국어로만 있습니다.

## 태그 자료와 라이선스 고지

만들어진 결과가 저장소에 있으니, 내용을 바꿀 때만 필요합니다.

- `uni/tags.py`: [danbooru-tags-kr](https://huggingface.co/datasets/mengod-hf/danbooru-tags-kr)의 CSV를 `assets/tags.tsv`로 바꿉니다. `python uni/tags.py 원본.csv`
- `legal/build.py`: `legal/src/`의 원문으로 `assets/licenses/`를 만듭니다. 라이브러리나 자료를 더하면 여기에도 적습니다.
