<h1>
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/title.dark.svg">
  <img src="docs/title.light.svg" alt="Anima Phone" width="400">
</picture>
</h1>

[한국어](README.md)

An Android app that makes anime-style images **on the phone itself** with the [Anima](https://huggingface.co/circlestone-labs/Anima) 2B model. It runs on the Snapdragon NPU and never sends your prompts or images to a server. The app goes online only to download models, to load Wakaaka wildcards, and to check for a new version when you ask it to.

This is an unofficial app, not made or endorsed by CircleStone Labs.

## Supported phones

Phones with a **Snapdragon 8 Gen 2** running Android 13 or later. It has been tested only on a Galaxy S23+.

On newer Snapdragon 8 series chips (8 Gen 3, 8 Elite and so on), the app runs the same models in **compatibility mode**. This has not been tested and may not work. The 8s Gen 3, chips older than the 8 Gen 2 and chips other than Snapdragon do not work. To adapt the app to a device where it fails, or to another Anima model, see [PORTING.en.md](PORTING.en.md).

## Install

1. Download the APK from [Releases](../../releases) and install it.
2. Download a model in the app. The first one is about 5.5 GB, and each one after that about 3 GB. The model for selecting objects by tapping in Inpaint (about 166 MB) is a separate download, offered in the app the first time you use it. The files are on [Hugging Face](https://huggingface.co/joykst96/anima-2b-snapdragon-8gen2).

The app supports English and Korean. It follows your phone's language at first, and you can change it in the app's Settings.

## Features

- **Models**: Anima Turbo 0.2, 1.1, 1.2 and 1.2b, at 8 steps.
- **Sizes**: 1024 class (about 25 seconds) and 512 class (about 12 seconds), in 1:1, 2:3, 3:2, 9:16 and 16:9. At 1:1 these are 1024×1024 and 512×512. Times were measured on a Galaxy S23+. LoRAs, reference images, Composition, Inpaint, or a very long prompt (over 255 tokens, counting the negative prompt) take longer.
- **SPEED**: starts a 1024-class image at half the width and height, and draws only the last 3 steps at the size you chose (about 25 seconds). When it is off, all 8 steps are drawn at that size (about 38 seconds).
- **Sparse attention**: looks at everything nearby but only samples what is far away. It makes the 1024 class about 3 seconds faster with SPEED on, and about 8 seconds faster with it off. Small details change slightly. It is not used when SPEED is off together with Composition or Inpaint.
- **Negative prompt**: what to keep out of the image. Uses the NegPiP method.
- **Reference images**: add up to 3 images and choose what to follow in each: "Character", "Style" or "Character + style". Turn on "Two characters" to draw two different people; up to 2 images can then be character references. Uses SnapRef.
- **Composition**: follows the composition or pose of one picture (grayscale, line art, depth or a pose picture). If its shape differs from the image, choose how to crop it or add margins. You can make poses in the app's 2D and 3D editors.
- **Inpaint**: redraws only the area you paint. With "Auto select", tap an object to paint its exact shape. You can also start from a rough sketch.
- **LoRA**: small files that add a style or a character. Anima 2B LoRAs in safetensors format work without conversion, including those trained on the adaLN layers too. The ranks of the LoRAs you use together can add up to 64, or 32 with "Two characters" on.
- **Tag suggestions**: searches 180,000 Danbooru tags in English or Korean. Swipe the suggestions sideways to switch between General, Character, Series and Artist. In English, many tags also show a short description. When you generate, doubled and trailing commas are cleaned up.
- **Wildcards**: write `{smile|frown}` and one is picked for every image. Enter a [Wakaaka](https://wakaaka.baepoyong.com) user ID in Settings to use that user's wildcards as `${name}`. With the same prompt and seed, wildcards expand to the same text as in the Wakaaka Text node for ComfyUI. Prompts are expanded on the phone; only the user ID and wildcard IDs are sent to the server. Wildcards you have already loaded work offline.
- **Several images**: choose how many (up to 20) next to the generate button, and they are drawn one after another. Each image gets a different seed, and its wildcards are picked again. With a fixed seed, the seed goes up by 1 for each image. While one is being drawn, tap "Add another image", adjust the settings and tap "Add to queue" to draw it next. Anything still in the queue is lost if the app closes.
- **Version check**: tap "Check now" in Settings to see if a newer version is on GitHub. The app checks for updates only when you tap it. You install new versions yourself from [Releases](../../releases).
- Preview every step, view and reuse past results, and save images to the gallery or share them.
- **DeX**: widen the window to see the settings and the image side by side. `Ctrl+Enter` generates, `Esc` goes back, and `↑` `↓` and `Enter` choose a tag suggestion. In the large view, `←` `→` move between images and the wheel zooms. You can select text by dragging with the mouse.

Keep the screen on while an image is being drawn. If you turn it off or switch to another app, Android may close Anima Phone.

## How an image is made

### 1. The model is split into four graphs

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/graph-split.en.dark.svg">
  <img src="docs/graph-split.en.light.svg" alt="One graph with all 28 layers needs about 3.7 GB, more than the NPU limit of 3.47 GB per process. It is reduced to 8 bits and split into four graphs of 7 layers, and two worker processes load two each, about 1.5 GB per process. Passing through all four graphs is one step.">
</picture>

The NPU is the part of the chip that does AI calculations, and a graph is the model's computation compiled for it. Each process can use only so much NPU memory, so a graph larger than that does not load even if the phone has free RAM.

### 2. Graphs for different jobs are packed together

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/graph-kinds.en.dark.svg">
  <img src="docs/graph-kinds.en.light.svg" alt="The unified graph takes LoRA, reference images and LLLite. The light graph takes none of them but is faster. The sparse attention graph looks at everything nearby and samples distant areas, so large images are faster. Unified and light come in 512 and 1024 versions, sparse attention in 1024 only, and all share one set of 8-bit weights.">
</picture>

If the prompt and negative prompt together exceed 255 tokens, the unified graph is used even without a LoRA or reference image. LLLite is a small add-on model used by Composition and Inpaint. Sparse attention is switched on and off in the app.

### 3. They are combined to suit each image

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/graph-assembly.en.dark.svg">
  <img src="docs/graph-assembly.en.light.svg" alt="Time for the 8 steps. With SPEED on, the 1024 class runs 5 steps on the small graph, switches in about 2.5 seconds, and runs 3 steps on the large graph, 16.6 seconds in all. It takes 13.9 seconds with sparse attention, 21.3 with LoRA or reference images, and 29.6 with SPEED off. The 512 class takes 4.8 seconds.">
</picture>

To save memory, only the graphs in use are loaded, so every switch costs time. Starting small and finishing large is what SPEED does. The times in the figure cover only the 8 steps, measured on a Galaxy S23+. They include the switch between graphs, but not reading the prompt, loading the model at the start, or decoding.

The graphs' inputs and outputs, and how to build them, are described in [PORTING.en.md](PORTING.en.md).

## Build it yourself

See [MAINTENANCE.en.md](MAINTENANCE.en.md) for what you need and the steps.

## License

- **Code in this repository**: MIT. Parts taken from elsewhere are listed in [LICENSE](LICENSE).
- **The models and their converted versions**: [CircleStone Labs Non-Commercial License](https://huggingface.co/circlestone-labs/Anima/blob/main/LICENSE.md). **Non-commercial use only.** The NVIDIA Open Model License also applies. Built on NVIDIA Cosmos.
- **Tag data** (`app/src/main/assets/tags.tsv`): from [danbooru-tags-kr](https://huggingface.co/datasets/mengod-hf/danbooru-tags-kr) by mengod-hf (CC BY 4.0), with descriptions removed and tags sorted by how often they are used. Notices for its sources are in `app/src/main/assets/licenses/danbooru-tags-kr.txt`. The tag meanings shown in the English app (`tags.en.txt`) come from [danbooru-tags-embeddinggemma-2](https://huggingface.co/datasets/joykst96/danbooru-tags-embeddinggemma-2) (CC BY 4.0). They are machine-translated, so some names may be wrong.
- **Libraries in the APK**: ONNX Runtime (MIT) and Qualcomm AI Engine Direct (Qualcomm's license). The Qualcomm libraries are not in this repository.

The full texts are on the app's license screen and in `app/src/main/assets/licenses/`. Model weights are not in this repository.

## Thanks to

CircleStone Labs and Comfy Org (Anima), [kohya-ss](https://huggingface.co/kohya-ss/Anima-LLLite) and [toyxyz](https://huggingface.co/toyxyz/Anima_ControlNet-LLLite) (LLLite), [Depth Anything](https://huggingface.co/depth-anything/Depth-Anything-V2-Small) (depth), Meta (SAM 2.1), NVIDIA (Cosmos), Alibaba (Qwen3, Qwen-Image VAE), [sorryhyun](https://github.com/sorryhyun/ComfyUI-Spectrum-KSampler) (SPEED, pixel decoder), [ruwwww](https://github.com/ruwwww/ComfyUI-SPEED) (SPEED), [ArcAnima](https://github.com/ArcAnima/SnapRef) (SnapRef), [hako-mikan](https://github.com/hako-mikan/sd-webui-negpip) (NegPiP), [mengod-hf](https://huggingface.co/datasets/mengod-hf/danbooru-tags-kr) (Korean tags), ComfyUI, and ONNX Runtime.
