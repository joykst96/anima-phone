# Building and structure

[한국어](MAINTENANCE.md)

To move the app to another chip or another model, see [PORTING.en.md](PORTING.en.md).

- [Setup](#setup) · [Build](#build) · [Common problems](#common-problems) · [Folders](#folders) · [Model files](#model-files) · [Version check and releases](#version-check-and-releases) · [Text and languages](#text-and-languages) · [Tag data and license notices](#tag-data-and-license-notices)

Built and tested on Windows 11. Other operating systems have not been tried.

Comments in the code and the engine's messages are in Korean.

## Setup

### 1. Tools

- **JDK 25**, with `JAVA_HOME` pointing to it. Tested with 25.0.5.1.
- **Android SDK**: Platform 37.1 and Build-Tools 37.0.0, from the SDK Manager in Android Studio. `adb`, which installs the app on a phone, comes with Platform-Tools. Add that folder to your `PATH`.
- **bash**, for the script that builds the engine. On Windows, Git Bash is enough.

You do not need to install Gradle. `gradlew` downloads 9.9.4.

### 2. SDK location

Create `app/local.properties` with one line. On Windows, use `/` instead of backslashes.

```properties
sdk.dir=C:/Users/you/AppData/Local/Android/Sdk
```

### 3. Libraries and NDK

Create a `pkg/` folder at the top of the repository and unpack these three into it. An `.aar` is a zip file, so you can extract it directly. Git ignores `pkg/`.

| Download | Size | Unpack to |
|---|---|---|
| [onnxruntime-android-qnn 1.29.0](https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android-qnn/1.29.0/onnxruntime-android-qnn-1.29.0.aar) | 9 MB | `pkg/ort-android/` |
| [qnn-runtime 2.53.0](https://repo1.maven.org/maven2/com/qualcomm/qti/qnn-runtime/2.53.0/qnn-runtime-2.53.0.aar) | 84 MB | `pkg/qnn-runtime-2.53/` |
| [Android NDK r27c](https://github.com/android/ndk/releases/tag/r27c) | 780 MB | `pkg/ndk/` |

qnn-runtime is under Qualcomm's license. Read the `LICENSE.pdf` inside before using it. You may not distribute the libraries on their own.

After unpacking, these files and folder should exist:

```
pkg/ort-android/headers/onnxruntime_cxx_api.h
pkg/ort-android/jni/arm64-v8a/libonnxruntime.so
pkg/qnn-runtime-2.53/jni/arm64-v8a/libQnnHtp.so
pkg/ndk/android-ndk-r27c/toolchains/
```

## Build

From the top of the repository, build the engine first and then the app. The app build collects the engine and libraries into the APK.

```sh
REL=1 bash runner/build.sh engine finder
cd app
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/anima-phone-release.apk` in the repository. To install it on a phone, continue in the same `app/` folder:

```sh
adb install -r build/outputs/apk/release/anima-phone-release.apk
```

Unit tests and lint, in the same folder:

```sh
./gradlew testDebugUnitTest lintDebug
```

- GitHub runs the same tests and checks on every pull request and every push to `main` (`.github/workflows/check.yml`), and they must pass before a change goes into `main`. Building the APK and generating on the NPU are not checked there.
- Release builds are also signed with the debug key of the PC that builds them.
- `REL=1` builds the engine with faster compiler options (`-O3`, reordering of floating-point math, and so on). The result is not bit-identical to the default (`-O2`). When you change the engine and compare it with the previous one, build both with the same options.

## Common problems

- **The app builds but cannot generate**: if the engine or the libraries in `pkg/` are missing, the app build only prints a warning and goes on. Check that `lib/arm64-v8a/` in the APK contains `libanima_engine.so`, `libanima_finder.so`, `libonnxruntime.so` and all four `libQnn*.so` files.
- **"App not installed" or `INSTALL_FAILED_UPDATE_INCOMPATIBLE`**: an app signed with a different key is already installed. The APK from Releases and one you build yourself also have different keys. You have to uninstall first, which also deletes the downloaded models and past results in the app. Save any images you want to keep to the gallery first.
- **You only want to see the screens on a device without the NPU**: temporarily change `NpuBackend(context)` to `FakeBackend(context)` in `BackendProvider.kt`. Its test images are only in debug builds, so it does not work in release builds.

## Folders

- `app/`: the Android app (Kotlin, Compose). The folders below are in `app/src/main/java/app/anima/phone/`
  - `backend/`: running the engine, downloading and checking models
  - `ui/`: screens
  - `gen/`: progress of image generation and model downloads, the queue, and the foreground service. The NPU draws one image at a time, so `GenerationController` submits jobs one by one
  - `data/`: storage, tag search, license data, version check
  - `wildcard/`: the syntax, expansion and download of Wakaaka wildcards. The rules follow Wakaaka's specification; run `WildcardConformanceTest` after any change (`app/src/test/resources/wildcard/SOURCE.md`)
- `runner/`: the engine that makes one image (a C++ executable). The app starts a new one for every image and exchanges commands and progress with it over standard input and output. The format is at the top of `engine.cpp`, and [PORTING.en.md](PORTING.en.md#running-the-engine-without-the-app) shows how to run it without the app. `finder.cpp` is the program that finds the object you tap on the Inpaint screen (SAM 2.1) and measures depth for Composition (Depth Anything V2). It runs on the CPU.
- `legal/`: the license notices that go into the app, and the script that builds them
- `uni/tags.py`, `uni/tagsen.py`: convert the tag data and the English meanings
- `docs/`: the figures in the README, each in Korean and English

`ProbeActivity` in debug builds is a screen for testing the engine and model downloads from adb. Release builds do not have it.

Other scripts in `uni/` and `text/` mentioned in comments were used to convert and test the models. They are not in this repository.

## Model files

- A *model* here means one checkpoint (Turbo 0.2, 1.1 …). `assets/` means `app/src/main/assets/`.
- The app downloads from the address in `assets/model_source.txt` and checks each file against the size and SHA-256 in `assets/models.tsv`.
- The address contains a commit, so released apps keep getting the files that match them even after the model repository changes. When you change a model, change both files together.
- To change a model, upload the new files first, write that commit in `model_source.txt`, and only then release the app. In the wrong order, the new app cannot download its models. Do not delete old commits, because released apps still use them.
- An updated app compares its files with the new list and downloads only those that are missing or changed. If the compiled blocks change, each model needs about 3 GB downloaded again. Add up the changed files in `models.tsv` and give the exact size in the release notes. Old files of models that were not downloaded again can be removed with the "Delete leftovers" button in the app.
- Files for Turbo 0.2 are at the top of the model folder; those of the other models are in folders such as `turbo-v1.1/`. Whether a file at the top belongs to 0.2 or is shared by all models is decided by its name (`OWN` in `ModelStore.kt`). If you add a new kind of file that differs per model, add it there too.
- See [PORTING.en.md](PORTING.en.md#conversion-steps) for how to build and compile the graphs.
- The models for Composition and Inpaint are in `lite/` (about 141 MB) and listed in `models.tsv`. Without `lite/any.bin` in the list, Composition is not shown; without `lite/inpaint.bin`, Inpaint is not shown. Likewise, sparse attention is shown only if the list has `ps0_1024.onnx` for that model. For a model without `pl0_1024.onnx`, SPEED cannot be turned off while Composition or Inpaint is in use.
- The pose editor (`ui/PoseScreen.kt`, `ui/PoseEditor.kt`, `backend/Pose3d.kt`) is ported from Web Anima, an app that runs Anima in a web browser. A pose is stored not as an image but as a `.pose` file with the joints and camera, and is drawn at the size needed each time. The 3D editor uses the MHR body model (Apache 2.0) in `assets/pose/`.
- The model that finds objects (about 166 MB, listed in `assets/objects.tsv`) is downloaded from the same address the first time it is used, into `files/extra`.
- The models that make images are in the app's `files/models`. Uninstalling the app deletes all downloaded files.

## Version check and releases

"Check now" in Settings reads the tag of the latest GitHub release and compares it with the app's `versionName` (`data/UpdateCheck.kt`). It connects only when tapped.

- **If you distribute a fork**, change both `PATH` (the address it checks) and `PAGE` (the page it opens) in `UpdateCheck.kt` to your own repository. Otherwise it offers this repository's app as the new version, and since the signing key differs, that app cannot even be installed over yours.
- If you do not distribute through GitHub releases, remove `Version(vm)` from `SettingsScreen.kt`, and update the tests that look for it (`UpdateTest.kt`, `EnglishTest.kt`). With no public release, it always says it could not check.
- For a new version, raise `versionCode` and `versionName` in `app/build.gradle.kts`, and give the tag the same number as `versionName` (`v0.4` for `0.4`). If they differ, the latest app may claim that a newer version exists.
- Write tags and `versionName` as up to four numbers separated by dots (a leading `v` in the tag is fine). Each number can have up to six digits. A tag like `v0.4-beta` cannot be read, and letters in `versionName` make the comparison wrong.
- Drafts and pre-releases are not announced.

## Text and languages

- The app's text is in `app/src/main/res/values/strings.xml` (English) and `values-ko/strings.xml` (Korean). `lintDebug` fails if a string is in only one of them or if placeholders such as `%1$s` differ. Phones in any language other than Korean show English, and users can pick another language in the app's Settings.
- Code outside the screens (backend, queue) passes a `Msg` instead of a sentence, and it is turned into the right language when shown.
- Names of models, speeds and reference modes are looked up by id (`backend/Names.kt`).
- The engine reports errors in Korean, and the app finds the same Korean phrase and translates it. If you change or add engine messages, also update both `strings.xml` files and `backend/EngineWords.kt`. `WordsTest` finds what is missing. If the number of messages changes, update the count in that test too.
- To add a language, create `values-<language>/strings.xml` and put the language code in its `language` entry. Add it to `res/xml/locales_config.xml` and to `localeFilters` in `build.gradle.kts`. For the license list, make `legal/build.py` write `index.<language>.json` and add that name to the exclusions in `LicenseTest.kt`.
- Scenario names and some error messages in the fake backend for testing are only in Korean, since they are seen only during development.
- The documents also come in pairs (`README.md` and `README.en.md`, and so on). When you change one, change the other.

## Tag data and license notices

The generated results are in the repository, so you need this only when changing their content.

- `uni/tags.py` turns the CSV of [danbooru-tags-kr](https://huggingface.co/datasets/mengod-hf/danbooru-tags-kr) into `assets/tags.tsv`. `python uni/tags.py original.csv`
- `uni/tagsen.py` turns the English meanings of [danbooru-tags-embeddinggemma-2](https://huggingface.co/datasets/joykst96/danbooru-tags-embeddinggemma-2) into `assets/tags.en.txt`. Each line is the meaning of the tag on the same line of `tags.tsv`, or blank if there is none. So do not remove blank lines, and run it again after `tags.py`. `python uni/tagsen.py danbooru-tags-en.csv`
- `legal/build.py` builds `assets/licenses/` from the originals in `legal/src/`. If you add a library or data, add it here too. It needs `pypdf`: `uv run --no-project --with pypdf python -X utf8 legal/build.py`
