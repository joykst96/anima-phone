# Porting to another chip or model

[한국어](PORTING.md)

This app and its models were built and tested on **a single phone: a Galaxy S23+ (Snapdragon 8 Gen 2, Hexagon v73)**. This guide is for people and AI coding tools that port them to another Snapdragon phone or another Anima 2B checkpoint. There is no finished conversion tool. Instead, it describes the inputs, outputs and math of the graphs, the format of every file the engine reads, and what to check at each stage. You build the rest from this.

Numbers were measured on the S23+ unless noted. **[Assumed]** marks anything not verified. If this document and the code disagree, the code is right. Comments in the code are in Korean.

- [Before you start](#before-you-start) · [The whole process](#the-whole-process) · [Files to make again](#files-to-make-again)
- Graphs: [Graphs before compiling](#graphs-before-compiling) · [Structures that decide speed and memory](#structures-that-decide-speed-and-memory) · [Quantization](#quantization) · [VAE graphs](#vae-graphs)
- Building: [Conversion steps](#conversion-steps) · [Files the engine reads](#files-the-engine-reads) · [What the engine computes on the CPU](#what-the-engine-computes-on-the-cpu) · [Compiling](#compiling)
- On the phone: [Running the engine without the app](#running-the-engine-without-the-app) · [Checking the result](#checking-the-result) · [Error codes](#error-codes) · [Memory](#memory) · [What to change in the app](#what-to-change-in-the-app)
- [What did not work](#what-did-not-work) · [When you distribute it](#when-you-distribute-it)

## Before you start

**First decide what you are changing.** The amount of work differs a lot.

| What changes | What to do |
|---|---|
| Only the chip | If it is newer than the 8 Gen 2, [try the existing files first](#newer-chips-try-the-existing-files-first). If they fail or are slow, compile the same graphs again for the new chip. Data files such as the modulation values stay as they are. The quantization ranges, however, are not among the published files, so you have to measure them once to assemble the graphs |
| Only the checkpoint, still Anima 2B | Measure the value ranges again, recompute the modulation values, then assemble and compile the graphs. The engine and app stay almost the same |
| A model with a different number of blocks or width | Most numbers here no longer apply. The engine's constants (`runner/core.h`, `runner/prep.h`) must change too |

[Hugging Face](https://huggingface.co/joykst96/anima-2b-snapdragon-8gen2) has the DiT and VAE graphs **already compiled**, and compiled files cannot be converted for another chip. So to compile for a new chip, you need to make the ONNX files yourself by following the [conversion steps](#conversion-steps). The files that run on the CPU, the modulation values and the SnapRef sets can be used from there as they are.

### Newer chips: try the existing files first

Newer NPUs can also run files compiled for v73. Before compiling anything, try the published model files as they are. The app does not block Snapdragon 8 series chips newer than the 8 Gen 2. It runs them in **compatibility mode** (`backend/Chip.kt`). The APK includes the QNN libraries for v73, v75, v79, v81 and v85.

These results come from forks made by others. All of them used the model files of app version 0.4 or earlier, and none were tested here.

| Phone | Result | Fork |
|---|---|---|
| Galaxy S26 Ultra (SM8850, v81) | The v73 files run as they are. About 18.4 s at 1024² and 8 s at 512² | [anima-phone-8elite-gen5](https://github.com/RABPIT66/anima-phone-8elite-gen5/blob/main/PORTING_S26U.md) |
| Galaxy S25 (SM8750, v79) | 0.2, 1.1 and 1.2 use the v73 files as they are. 1.2b and the pixel decoder (`headn`) were compiled again for v79 | [anima-phone-s25](https://github.com/MayoBaguette/anima-phone-s25) |

- The sparse attention, LLLite and VAE (`encn`, `decn`) graphs have not been checked on newer chips **[Assumed: they run the same way]**. If images fail, first turn SPEED on and turn off sparse attention, Composition, Inpaint and reference images to narrow down which graph fails.
- On Android 17, `/system/lib64` must come before `/vendor/lib64` in the engine's `LD_LIBRARY_PATH`. Otherwise the system's `liblog.so` meets a `libc++.so` that does not match. The app does this from Android 17 on (`libraryPath` in `backend/EngineProcess.kt`).
- `Build.SOC_MODEL` can have a suffix, as in `SM8850-AC`.

You need:

- A PC (Windows or Linux x64). Compiling one group used up to 31 GB of RAM. Fewer graphs need less ([Compiling](#compiling)).
- A CUDA GPU and ComfyUI, to measure value ranges and to make baseline images for comparison on the PC.
- A phone with the target chip, and `adb`. Compiling does not need the phone, but only the phone can tell you whether the result works.
- `runner/` from this repository. [MAINTENANCE.en.md](MAINTENANCE.en.md#build) explains how to build the engine.

Original models:

| Used for | File |
|---|---|
| DiT, text adapter | `anima-turbo-v1.1`, `v1.2` and `v1.2b` from [Anima](https://huggingface.co/circlestone-labs/Anima). The 0.2 model is `anima-base-v1.0` with `anima-turbo-lora-v0.2` merged at strength 1 |
| Text encoder, VAE | `qwen_3_06b_base`, `qwen_image_vae` (same place) |
| Reference images | [SnapRef](https://github.com/ArcAnima/SnapRef) v3 |
| Composition, Inpaint | `anima-lllite-any-test-like-v2` and `anima-lllite-inpainting-v2` from [kohya-ss](https://huggingface.co/kohya-ss/Anima-LLLite), `anima_3dpose_outline_7000` from [toyxyz](https://huggingface.co/toyxyz/Anima_ControlNet-LLLite) |
| Pixel head | Anima Pixel Decoder by [sorryhyun](https://huggingface.co/sorryhyun/anima-pixel-decoder) |
| Depth | [Depth Anything V2 Small](https://huggingface.co/depth-anything/Depth-Anything-V2-Small) |

Terms used here:

- **DiT**: the main network, which turns noise into an image little by little. It is a chain of 28 blocks (the README figures call them layers). One pass through it is one step.
- **Latents**: what the DiT works on, a 16-channel array at 1/8 of the image size. The VAE converts between images and latents.
- **Group**: 7 DiT blocks. Four groups make one model.
- **Shell**: a small ONNX file that calls a compiled graph. It contains an EPContext node instead of the computation.
- **Model**: one checkpoint (Turbo 0.2, 1.1 …).

If you use an AI coding tool, have it read this document, [MAINTENANCE.en.md](MAINTENANCE.en.md), the comment at the top of `runner/engine.cpp`, `runner/core.h`, `runner/prep.h` and `runner/lllite.h`, in that order.

## The whole process

Start by checking that a single block works, and move on only after each stage passes. Compiling one group takes about 40 minutes, and a mistake found late costs you that time again.

| | What to do | Passes when |
|---|---|---|
| 1 | Find `soc_model` and `htp_arch` in the [chip table](#chip-numbers) and assemble and compile a 512² unified graph with only block 14. Give it the inputs and outputs of group 2 (including the reference and LLLite inputs and the `k14` and `v14` outputs), named `h2` → `h3` | A `_qnn.bin` appears without errors. Error 3110 means the chip rejects some operation or data type. If that is fp16, this method will not work on it |
| 2 | Run the ONNX of that graph, before compiling, on the PC's CPU and compare it with the fp32 original | Relative error not much above 2% (it was 0.3–2%) |
| 3 | Run the compiled one on the phone's NPU ([Running a single block](#running-a-single-block)) | Against the same fp32 original, the error is close to that of stage 2. On v73 it took about 35 ms (about 160 ms at 1024²) |
| 4 | Compile the four groups with only the two unified graphs (`u{g}_1024`, `u{g}_512`) and make `p0` and `p1` | Both processes load their graphs when you draw one image with `lo8` and one with `full8` (no error 1002 or 5010). Only one size is loaded at a time, so try both |
| 5 | Make one 512² image with the engine (`plan lo8`) | Same composition and characters as PC fp32 from the same noise, and a latent error within [the range below](#checking-the-result) |
| 6 | 1024² (`plan sp8`), then LoRA and reference images separately ([files needed](#extra-files-per-feature)) | Same as above. Few other apps get killed |
| 7 | Compile the VAE decoder and encoder, one at a time, each in a new process | The log shows `npu decoder loaded` and `npu encoder loaded` (if they fail, the CPU takes over and an image still comes out). The decoder gives almost the same image as the VAE on the PC from the same latents, and the encoder almost the same latents as `enc.onnx` on the CPU from the same image |
| 8 | Add the light, sparse attention and `ul` (1024² LLLite) graphs and compile the four groups again | With `NOLITE=1` and no `sparse`, the unified graphs give results bit-identical to stages 5 and 6. Try each new graph, check in the log that it was really used (`graph n`, `graph n sparse`, `graph p sparse`, `graph p lite`), and compare each with the PC |
| 9 | Change the app and check it on screen | The app is not killed while it makes several images in a row |

Stages 4 to 6 need only the unified graphs. Unless all four `n…` files exist, the engine draws with the unified graph, and without `ps…` or `ns…` it ignores requests for sparse attention. `pl…` is different: if a `full8` job asks for LLLite and these files are missing, the job fails. **Get an image from the unified graph first**, and add the rest later for speed and features.

## Files to make again

Files for 0.2 are at the top of the model folder, and the others are in folders such as `turbo-v1.1/`.

| File | Contents | New chip | New checkpoint |
|---|---|---|---|
| `u0~u3_1024_qnn.bin` | The compiled DiT. One file per group. Each holds seven graphs that share weights | **Redo** | **Redo** |
| `p0·p1_{512,1024}.onnx` | Shells that call the unified graphs in the files above. p0 = groups 0 and 1, p1 = groups 2 and 3 | **Redo** | **Redo** |
| `n0·n1_{512,1024}.onnx` | Shells for the light graphs | **Redo** | **Redo** |
| `ps0·ps1_1024.onnx`, `ns0·ns1_1024.onnx` | Shells for the sparse attention graphs (unified and light) | **Redo** | **Redo** |
| `pl0·pl1_1024.onnx` | Shells for the 1024² unified graph that takes LLLite. Loaded only when SPEED is off and Composition or Inpaint is in use | **Redo** | **Redo** |
| `decn_qnn.bin`, `decn.onnx` | VAE decoder (NPU). Turns latents into an image | **Redo** | Keep |
| `headn_qnn.bin`, `headn.onnx` | Pixel head (NPU). Makes the image directly from the hidden state and latents of the last step. Used when the VAE decoder is missing or fails | **Redo** | Keep |
| `encn_qnn.bin`, `encn.onnx` | VAE encoder (NPU). Turns reference images and the image to inpaint into latents | **Redo** | Keep |
| `sp8_mods.bin`, `sp8_fmods.bin`, `lo8_…`, `refmods_*`, `final_w.bin` | Modulation values per step, final layer | Keep | **Redo** |
| `adaln.bin`, `*_adaln.bin` | Weights and per-step intermediate values for LoRAs that also train adaLN | Keep | **Redo** |
| `g_*`, `r_*`, `lq.bin` | SnapRef sets, LoRA scale table | Keep | Keep, if you keep the scale table |
| `sp8.txt`, `lo8.txt` | Schedules | Keep | Only if you change the steps or σ |
| `freq.bin` | Rotary frequencies | Keep | Keep |
| `embed_w.bin` | First layer | Keep | Redo if the weights of the first layer differ |
| `t/`, `empty_ctx.bin` | Text encoder, adapter, tokenizer, context of an empty prompt | Keep | Redo `t/ad8.onnx`, `t/ad8.onnx.data` and `empty_ctx.bin` if the weights of the text adapter differ |
| `enc.onnx`, `head.onnx` | VAE encoder and pixel head for the CPU | Keep | Keep |
| `lite/any.bin`, `pose.bin`, `inpaint.bin` | LLLite for Composition and Inpaint | Keep | **Redo**, after measuring the value ranges again |
| `lite/*.enc.onnx`, `lite/depth.onnx` | Encoders for the condition image, depth estimation | Keep | Keep |

## Graphs before compiling

The ONNX files use opset 23 (`com.microsoft` 1) and `ir_version` 10. Group g covers blocks 7g to 7g+6, and each group has the seven graphs below. One ONNX file is about 445 MB, and every input has a fixed shape.

| Name | N (image token positions) | Called here | Takes |
|---|---|---|---|
| `u{g}_1024` | 4,096 | Unified graph | LoRA, references |
| `u{g}_512` | 1,024 | Unified graph | LoRA, references, LLLite. Also used to read reference images |
| `n{g}_1024`, `n{g}_512` | 4,096 / 1,024 | Light graph | No LoRA, references or LLLite. Up to 255 text tokens |
| `us{g}_1024` | 4,096 | Sparse attention (unified) | LoRA, references |
| `ns{g}_1024` | 4,096 | Sparse attention (light) | Same as the light graph |
| `ul{g}_1024` | 4,096 | 1024² unified graph for LLLite | LoRA, references, LLLite |

One image token is 16×16 pixels (2×2 latent cells), so 1,024 tokens make 512² and 4,096 tokens make 1024². Other aspect ratios use the same graphs: the engine fills the spare positions with copies of other tokens (`fill` in `engine.cpp`).

### Inputs and outputs of every graph

b is the block number and g the group number.

| Name | Shape | Meaning |
|---|---|---|
| `h{g}` → `h{g+1}` | f16 [1,N,2048] | Hidden state, **divided by 8** to stay within fp16 |
| `ctx`, `ctx_v` | f32 [1,512,1024] | Context for the keys and for the values of cross-attention. Identical without a negative prompt or negative weights. [1,256,1024] in the light graph |
| `M{b}` | f32 [1,9,2048] | Modulation of the block: shift, scale and gate for self-attention, then cross-attention, then the MLP. **The three gates are divided by 8** |
| `rc`, `rs` | f32 [1,N,64] | cos and sin of the rotary position embedding |
| `cb` (light only) | f32 [1,1,256] | Value added to the attention scores of each text position |

### The math of one block

`lin(x, i)` is Linear number i in the [LoRA table](#lora-inputs-graphs-whose-names-start-with-u) below (no bias), and M is the nine rows of `M{b}`.

```
LN(x)  = LayerNorm(x) with no learned values, ε = 1e-6/64  # h is at 1/8, so ε is divided by 8² too
RN(x)  = x / sqrt(mean(x²) + 1e-6) · weight                # 128 values per head
rot(x) = [x₁·rc - x₂·rs, x₁·rs + x₂·rc]                    # x₁, x₂ = first and last 64 of x

# Self-attention: 16 heads × 128
a = LN(h)·(1 + M[1]) + M[0]
q = rot(RN(lin(a, 0))),  k = rot(RN(lin(a, 1))/√128),  v = lin(a, 2)
put the references' rk and rv in front of k and v, and add rb to the scores of those positions
h = h + M[2]·lin(softmax(q·kᵀ)·v, 3)

# Cross-attention: no rotation
a = LN(h)·(1 + M[4]) + M[3]
q = RN(lin(a, 4)),  k = RN(lin(ctx, 5))/√128,  v = lin(ctx_v, 6)
h = h + M[5]·lin(softmax(q·kᵀ + cb)·v, 7)                  # cb only in the light graph

# MLP: the exact GELU, not an approximation
h = h + M[8]·lin(gelu(lin(LN(h)·(1 + M[7]) + M[6], 8)), 9)
```

The weights of RN are `q_norm` and `k_norm` in the checkpoint. Since `h` and the gates are both divided by 8, the result stays at 1/8 as well.

The rotation values come from `freq.bin`. Of its 64 frequencies, multiply the first 22 by the time coordinate, the next 21 by the vertical coordinate and the last 21 by the horizontal one (the row and column of the token). Their cos is `rc` and their sin is `rs`. The time coordinate of the image being drawn is 0.

These formulas, written in numpy (fp32), were compared with one group of the 512² graphs. After 7 blocks, the relative error was 0.16% for the light graph, 0.22% for the unified graph, 0.22% with a LoRA set, 0.18% with references and 0.28% with LLLite. You can use them as they are for your PC reference.

### Text context

The engine makes `ctx` and `ctx_v` (`runner/text.h`). It multiplies the output of the adapter by the weight w of each token: by |w| for `ctx` and by w for `ctx_v`. A negative prompt is merged like this.

1. Run the prompt and the negative prompt through Qwen3 **separately** and join their hidden states. Running them together gives a different result.
2. Add the T5 tokens of the negative prompt after those of the prompt, leaving out ids of 1 or less (such as the end mark). Multiply w of these tokens by `-strength`.
3. Cut the joined T5 tokens at 512, run the adapter, and fill the rest of its output with 0.

The light graph merges these zeros into one position to get down to 256. All the zero positions have the same value, so keeping one of them and adding ln(count) to its score gives the same formula. In `cb`, use 0 for the text positions, ln(512 - text length) for the one kept, and -1000 for the rest. The text length is the number of T5 tokens after joining and cutting, without any run of tokens at the very end whose w is 0 (`TextTokens::rows`). The light graph can be used only if it is below 256.

### LoRA inputs (graphs whose names start with `u`)

| Name | Shape | Meaning |
|---|---|---|
| `A{b}_{i}` | int8 [input, rank] | LoRA A, transposed. Read as value × 1/127 |
| `B{b}_{i}` | int8 [rank, output] | LoRA B, transposed. Read as value × 1/127 |
| `G{b}_{i}` | uint16 [1,1,rank] | Size of each rank. Read as value × the scale in `lq.bin` |

| i | Module | Input → output | Rank |
|---|---|---|---|
| 0, 1, 2, 3 | Self-attention q, k, v, output | 2048 → 2048 | 128 |
| 4, 7 | Cross-attention q, output | 2048 → 2048 | 128 |
| 5, 6 | Cross-attention k, v | 1024 → 2048 | **64** |
| 8 | MLP layer1 | 2048 → 8192 | 128 |
| 9 | MLP layer2 | 8192 → 2048 | 128 |

The result is `y = x·Wᵀ + ((x·A) ⊙ G)·B`, where x is a row vector and ⊙ multiplies element by element. These values are made from A and B of a LoRA file as follows (`addLora` in `runner/prep.h`).

1. Multiply B by `strength × alpha / rank`.
2. For each rank, find `α = min(1/max|A|, 16/‖A‖)` and `β = 1/max|B|`, and turn the column of A and the row of B into int8 with `round(value × α × 127)` and `round(value × β × 127)`.
3. `G = round(1 / (α·β·lq))`, clipped to 0–65535. Clipping weakens the LoRA, so the engine logs the largest value as `lora max` (above 1 means it was clipped).

Several LoRAs are placed side by side along the rank axis. They must fit in the ranks left over by the set in use (such as `g_tgt`), or the job fails. Set everything to 0 when there is no LoRA.

LoRA and references are **inputs**, not constants, so changing them needs no recompiling.

### Reference image inputs (graphs whose names start with `u`)

| Name | Shape | Meaning |
|---|---|---|
| `rk{b}`, `rks{b}` | int8 [1,2048,1024], f32 [1,2048,1] | K of the references and its scale per channel. Value = `rk / 127 × rks` |
| `rv{b}`, `rvs{b}` | int8 [1,1024,2048], f32 [1,1,2048] | V of the references and its scale per channel |
| `rb{g}` | f32 [1,1,1024] | Value added to the scores of reference positions. -1000 for unused positions, and the strength of that reference (normally 0) for used ones |
| `k{b}`, `v{b}` (**outputs** of `u{g}_512`) | f16 [1,1024,2048] | K and V taken out while reading a reference image |

- Blocks 0–20 have reference inputs at 512², and blocks 14–20 at 1024². So these inputs exist only in group 2 at 1024², and in groups 0 to 2 at 512². The `k` and `v` outputs exist only for blocks 0–20 at 512².
- `k{b}` is normalized and multiplied by 128^-0.5, **before rotation**. The engine applies the rotation, converts it to int8 with the largest absolute value of each channel as `rks`, and passes it as `rk`. The graph uses `rk` as it is, without rotating it.
- For references, the time coordinate of the rotation is 10 (it is 0 for the image being drawn), and the reference's grid is centered on the grid of the image: it starts at `round(image grid/2 - reference grid/2)`, vertically and horizontally. The grids of 1024² and 512² differ, so K is made separately for each.
- There can be up to three reference images, with 1,024 tokens in all.

### LLLite inputs (`u{g}_512` and `ul{g}_1024`)

Right before a value x enters self-attention q, k or v or MLP layer1, it is replaced by x'. The original LLLite formula was rewritten as:

```
x' = x·r + silu(silu(x·D·s + d)·W·g + t)·G·U + c
```

| Name | Shape | Symbol |
|---|---|---|
| `LD{b}_q`, `LD{b}_m` | int8 [2048,192], [2048,64] | D. `_q` holds q, k and v side by side, 64 each; `_m` is the MLP |
| `Ls`, `Ld`, `LG` + `{b}_q`, `{b}_m` | f16 [1,1,192], [1,1,64] | s, d, G |
| `LW{b}_q`, `LW{b}_m` | f16 [192,192], [64,64] | W. The 192 version has three 64×64 blocks on the diagonal and zeros elsewhere |
| `Lg`, `Lt` + `{b}_q`, `{b}_m` | f16 [1,N,192], [1,N,64] | g, t. They come from the condition image |
| `LU{b}_q`, `_k`, `_v`, `_m` | int8 [64,2048] | U |
| `Lc{b}_q`, `_k`, `_v`, `_m` | uint16 [1,1,2048] | c. Value = `(Lc - 32768) / 32767 × range`. The range is a constant in the graph and must equal dr in the `.bin` |
| `Lr{b}_q`, `_k`, `_v`, `_m` | uint16 [1,1,1] | r. Read as value / 65535 |

- When LLLite is not used, set `LG` = 0, `Lc` = 32768, `Lr` = 65535 and the rest to 0. **If `Lr` is 0, x disappears and the image is destroyed.**
- g and t do not depend on the step, so the CPU computes them once per image (`runner/lllite.h`).
- r shrinks the sum so that it stays within the graph's range: `1 / max(1, |1 - strength| + strength·kf)`, where kf says how many times the module's input and output, measured with LLLite at strength 1, exceed the graph's range (computed from about 1.4 times the measured values, for some margin). It is written for each module in the `.bin`. Only q and k may be shrunk, because they are normalized right after. For v and the MLP, write kf as 0 so that r is 1, and widen the range in the graph instead (ours cover a strength of 1.5).
- Measure the ranges for 1024² separately. Some were twice as large as at 512². Both sizes share one `.bin`, so the range of c (dr) must be the same in both graphs.
- `ul` is separate from the 1024² unified graph because adding these inputs there would also slow images that use only LoRA or references, by about 0.7 seconds each. There is no sparse attention version of `ul`.

### Sparse attention

`us` and `ns` are 1024² graphs in which self-attention looks at fewer positions. The 4,096 query tokens are split into eight chunks of 512. Each chunk sees all of itself and its neighbors (1,536 positions), and one in 16 positions of the other five chunks. ln 16 is added to the scores of the sampled positions.

- The three chunks that chunk j sees in full are a, a+1 and a+2, where `a = min(max(j - 1, 0), 5)`. So the first chunk sees 0–2 and the last one 5–7.
- The sampled positions in a chunk are o, o+16, o+32 and so on, where `o = (b % 4)·4 + (b / 4) % 4` with integer division. They differ per block.

Positions that are close in the sequence must also be close in the image, so the engine orders tokens in 4×4 tiles along the short side (`order` in `engine.cpp`). This requires width and height to be multiples of 64. Even in the unified version (`us`), the blocks that read references (14–20) look at every position. One 1024² step went from about 3.7 to 2.8 seconds in the light graph and became about 0.75 seconds shorter in the unified graph. Small details of the image change, so the app makes it a switch.

## Structures that decide speed and memory

Verified on v73, where one 1024² block went from 735 ms to 138 ms (the unified graph without LoRA and references). Start from here on other generations too.

- **Split the tokens into chunks.** Use 8 chunks at 1024² and 2 at 512², and process each chunk to the end of the block. This helped the most. Only the queries and the MLP are split; K and V are joined from all chunks.
- **Compute the 16 attention heads separately.** Add the output of the head four places earlier × 1e-6 to the q of each later head to force the order of computation. Otherwise the score tables of many heads stay in memory together and the working buffer grows to about 600 MB.
- **Keep `Gelu`, `RMSNormalization` and `LayerNormalization` as single operators.** In the 1024² graphs, rotation was also faster as a single `RotaryEmbedding`. All of them are in opset 23.
- **In the 1024² unified, light and `ul` graphs, finish one chunk through the MLP before starting the next.** Forcing this order in the same way (adding the previous chunk's result × 1e-6) makes the working buffer smaller.
- **In the sparse attention graphs, let all queries share the sampled K and V.** Joining them separately for every chunk took the working buffer to 236 MB. Join them once, and mask positions that overlap the three nearby chunks by adding -1000 to their scores. This way the six graphs other than `ul` fit in 123–134 MB. `ul` needs 133–151 MB.

## Quantization

- Linear weights are int8 (per output channel, symmetric), Linear inputs and outputs are uint16 with fixed ranges, and everything else is fp16. With 4-bit weights the image fell apart.
- In ONNX this is written as pairs of `QuantizeLinear` and `DequantizeLinear` from `com.microsoft`. Other operations in the graph are written in float, and the compile option `enable_htp_fp16_precision` turns them into fp16.
- When adding LoRA and LLLite, keep **every value that is 2048 wide or more in integers to the end**, with a uint16 pair after every matrix product and addition. Adding them in fp16 makes a block about five times slower.
- Input and output ranges are 1.15 times the measured minimum and maximum. The k, v and output of cross-attention can change sign because of negative prompts, so their ranges are symmetric around 0.
- Multiply the range [lo, hi] by 1.15 and widen it to include 0. Then `scale = (hi - lo) / 65535` and `zero_point = round(-lo / scale)`. The scale of a weight is `max|W| / 127` for each output channel.
- The pairs go on the input of each Linear, on the output of the weight product, and on the output after LoRA is added. In self-attention, q, k and v share one pair when their input is the same. Use separate pairs in cross-attention, where q, k (`ctx`) and v (`ctx_v`) have different inputs, and in graphs that take LLLite, where the values differ after it is added.
- The LoRA scale is `lq = 4·lo / ax / 65535`. `lo` is the largest absolute output of the module, and `ax` is 1.2 times the largest length (L2) of the module's input vectors. The range of the intermediate `x·A` is ±8·ax, and after multiplying by G and by B it is ±lo. If you change these values, `g_*.g` and `r_*.g` must be made again, so when changing only the checkpoint it is better to keep the existing values in `lq.bin`. `lq.bin` holds only the ratio of `lo` and `ax`. Set `lo` from the new measurements and get `ax = 4·lo / (65535·lq)`. If this `ax` is smaller than 1.2 times the newly measured input length, enlarge `lo` and `ax` by the same factor.

## VAE graphs

The encoder and decoder are the Qwen-Image VAE converted to 2D graphs for a single image. The pixel head is not part of the VAE; it is a separately trained model.

| File | Input | Output |
|---|---|---|
| `decn.onnx` | `latent` f16 [1,16,68,68] | `image` f16 [1,3,544,544], -1 to 1 |
| `encn.onnx` | `image` f16 [1,3,512,512], -1 to 1 | `latent` f16 [1,16,64,64] |
| `headn.onnx` (pixel head) | `feat` f16 [1,64,64,2048], `lat` f16 [1,64,64,64] | `px` f16 [1,128,128,192] |
| `enc.onnx` (CPU) | `image` f32 [1,3,h,w], -1 to 1 | `latent` f16 [1,16,1,h/8,w/8] |
| `head.onnx` (CPU) | `feat` f32 [1,1,h/16,w/16,2048], `latent` f16 [1,16,1,h/8,w/8] | `image` f32 [1,3,h,w], -1 to 1 |

- For a single image, everything earlier on the time axis of the 3D convolutions is 0, so you can keep only the last time slice of the convolution weights and make them 2D.
- Write the RMS normalization with a **mean**, not a sum. A sum overflows fp16.
- The mean and standard deviation of the latents are handled inside the graph. The decoder takes the DiT's values as they are, and the DiT takes the encoder's values as they are.
- Weights are not quantized: fp16, compiled at optimization level 3.
- Large images are processed in tiles (`cuts` in `engine.cpp`). Neighboring tiles overlap by at least 64 pixels and are cut in the middle of the overlap. No seam is visible even without blending. Attention sees only its own tile.
- If you change the tile size, also change `G` in `decodeNpu` and `encodeNpu` in `engine.cpp`.

If `decn` is missing or fails, the engine uses the pixel head, and if that does not work either, the pixel head on the CPU (`head.onnx`). If `encn` is missing or fails, it uses `enc.onnx` on the CPU. So you can add these graphs later too. Note that the pixel head leaves a faint pattern every 8 pixels in flat areas.

## Conversion steps

1. Open the checkpoint in PyTorch (ComfyUI). If the turbo LoRA is separate, merge it into the weights.
2. Convert the Linear weights to int8. In a block, the weights are named `blocks.{b}.self_attn.{q,k,v,output}_proj`, `blocks.{b}.cross_attn.{q,k,v,output}_proj`, `blocks.{b}.mlp.layer1` and `layer2`.
3. Measure the value ranges. Draw whole images while collecting the minimum and maximum of every Linear's input and output. Include several prompts (a character, scenery, monochrome, two people), both sizes, the reference modes, LoRAs at a raised strength, and negative prompts. The ranges seen while reading reference images must also be merged into the 512² graphs. When measured with only one or two conditions, some ranges were up to 3.6 times too small. The light and sparse graphs use the unified graph's ranges as they are.
4. Make the [modulation values per step](#making-the-modulation-values) and the [files the engine reads](#files-the-engine-reads). This fixes the number of steps and the σ values.
5. Assemble the ONNX files with the inputs, outputs, math and structures above. They were written with `onnx.helper`, not exported from PyTorch. The chunks and ordering above are hard to get from an exported graph.
6. [Compile](#compiling) the graphs of each group together, and join the groups two by two into shells.

### Making the modulation values

They can be computed from the checkpoint's weights alone. `W(name)` is a function that returns the `.weight` of that name as a float32 array.

```python
import numpy as np
silu = lambda x: x / (1 + np.exp(-x))

def modulation(W, s, mode_embed=None):              # s = σ
    D = 2048
    f = s * np.exp(-np.log(10000) * np.arange(1024) / 1024)
    e = np.concatenate([np.cos(f), np.sin(f)]).astype("f4")
    ad = W("t_embedder.1.linear_2") @ silu(W("t_embedder.1.linear_1") @ e)        # [3D]
    t = e / np.sqrt((e * e).mean() + 1e-6) * W("t_embedding_norm")                # [D]
    if mode_embed is not None:                      # while reading a reference: s = 0 and SnapRef's mode_embed[mode]
        t = t + mode_embed
    x = silu(t)
    M, h = np.empty((28, 9, D), "f4"), np.empty((28, 3, 256), "f4")
    for b in range(28):
        for j, part in enumerate(("self_attn", "cross_attn", "mlp")):
            p = f"blocks.{b}.adaln_modulation_{part}"
            h[b, j] = W(p + ".1") @ x
            M[b, 3*j:3*j+3] = (W(p + ".2") @ h[b, j] + ad).reshape(3, D)          # shift, scale, gate
    M[:, [2, 5, 8]] /= 8
    p = "final_layer.adaln_modulation"
    return M, (W(p + ".2") @ (W(p + ".1") @ x) + ad[:2*D]).reshape(2, D), x, h    # _mods, _fmods, then x and h of _adaln
```

Call it with the σ of each step in the schedule. In order, it returns one step of `_mods` and `_fmods`, and x and h of `_adaln.bin`. `adaln.bin` is `W(p + ".2")` of every block. `refmods_char`, `refmods_cs` and `refmods_style` are M at σ = 0 with the `mode_embed` of char, cs and style. Before anything else, remake the published files and check that you get the same values.

### Text encoder

The text encoder runs on the phone's CPU in int8 (`MatMulNBits`). Keep the MLP `down_proj` of Qwen3 layers 0–6 and 24–27, and the whole MLP of the last layer, in fp32. With everything in int8, the hidden state of the first token has a large error.

## Files the engine reads

Array files are all little-endian, and have no header unless noted. The engine stops on some wrong sizes but does not check every file, so check the sizes after making them. Steps = 8 and D = 2048.

**Files that differ per model**

| File | Shape | Contents |
|---|---|---|
| `sp8_mods.bin`, `lo8_mods.bin` | f32 [steps, 28, 9, 2048] | `M{b}` for each step. The three gates are divided by 8 |
| `sp8_fmods.bin`, `lo8_fmods.bin` | f32 [steps, 2, 2048] | shift and scale of the final layer |
| `refmods_{char,cs,style}.bin` | f32 [28, 9, 2048] | Modulation used while reading reference images |
| `final_w.bin` | f32 [64, 2048] | Weights of the final layer (`final_layer.linear.weight` as it is) |
| `adaln.bin` | bf16 [28, 3, 6144, 256] | Weights of the second adaLN layer |
| `sp8_adaln.bin`, `lo8_adaln.bin` | per step: f32 x[2048], then h[28, 3, 256] | Input (after SiLU) and output of the first adaLN layer |

The three `adaln` files are read only for LoRAs that also train adaLN.

**Files shared by all models**

| File | Shape | Contents |
|---|---|---|
| `sp8.txt`, `lo8.txt` | text | Number of steps on the first line, then `grid σ next_σ e` for each step |
| `embed_w.bin` | f32 [2048, 64] | Weights of the first layer: the first 64 columns of `x_embedder.proj.1.weight` |
| `freq.bin` | f32 [67] | The first three are the number of time, vertical and horizontal frequencies (22, 21, 21); the other 64 are the frequencies |
| `empty_ctx.bin` | f32 [512, 1024] | Context of an empty prompt, used while reading reference images |
| `lq.bin` | f32 [2, 28, 10] | Scale of `G`. On the first axis, 0 is 512² and 1 is 1024² |
| `g_*.ab`, `r_*.ab` | int8, 172,490,752 bytes | For blocks 0–27 and modules 0–9 in order: A [input, rank], then B [rank, output] |
| `g_*.g`, `r_*.g` | uint16, 129,024 bytes | For each size (512², 1024²), block and module in order: [rank] |
| `lite/<name>.bin` | `LLL1` + int32 C, input channels, module count | [LLLite files](#lllite-files) below |
| `lite/<name>.enc.onnx` | `image` f32 [1,channels,h,w] → `cond` f32 [1,tokens,C] | Turns the condition image into a vector per token. Runs on the CPU |
| `t/` | `tok.bin`, `qwen_emb.bin`, `t5_emb.bin`, `te8.onnx` (+`.data`), `ad8.onnx` (+`.data`) | Tokenizer, two embedding tables, text encoder, adapter |

`g_*` are the LoRA sets used while drawing, and `r_*` those used while reading references. In `g_none` every `G` is 0, but it must still have the full size above, not be an empty file. The others are SnapRef, merged for each mode.

| Name in the app | `base` in the job file | Modulation, set and blocks read in the `ref` line |
|---|---|---|
| Character | `g_tgt` | `refmods_char.bin r_ref … char` (14–20) |
| Character + style | `g_tgt` | `refmods_cs.bin r_ref … all` (0–20) |
| Style | `g_tgt` | `refmods_style.bin r_style … all` |
| Character, with "Two characters" on | `g_duo` | `refmods_char.bin r_duo … all` |

### LLLite files

`lite/<name>.bin` starts with the letters `LLL1` and three int32 values (C = length of a condition vector, input channels, number of modules), followed by the modules one after another. One module is:

| Order | Shape | Contents |
|---|---|---|
| 1 | int32 [2] | Block number, place (0 = q, 1 = k, 2 = v, 3 = MLP) |
| 2 | f32 [2] | kf (decides r), dr (range of c) |
| 3 | f32 s[64], d[64], W[64,64], G[64], c[2048] | The symbols of the formula. G and c are before multiplying by the strength and r |
| 4 | f32 e[C], F[128,C], f[128], Wc[64,C], wb[64] | Used to get g and t from the condition vector |
| 5 | int8 D[2048,64], U[64,2048] | Read as value × 1/127 |

For a token with condition vector p, `v = p + e`, `y = F·v + f`, `g = 1 + y[:64]` and `t = (Wc·v + wb)·g + y[64:]`. In the original LLLite, D is `down`, U is `up`, W and Wc are `mid`, F is `cond_to_film` and e is `depth_embed`. Each column of D and each row of U was divided by its largest absolute value to make int8, and those sizes went into s and G.

### Schedules

This is all of `sp8.txt` (left) and `lo8.txt` (right).

```
8                        8
32 1.0      0.954545 0   32 1.0      0.954545 0
32 0.954545 0.9      0   32 0.954545 0.9      0
32 0.9      0.833333 0   32 0.9      0.833333 0
32 0.833333 0.75     0   32 0.833333 0.75     0
32 0.75     0.642857 0   32 0.75     0.642857 0
64 0.78260859 0.60869571 0.64285700   32 0.642857 0.5 0
64 0.60869571 0.36521742 0            32 0.5      0.3 0
64 0.36521742 0          0            32 0.3      0   0
```

The first number, the grid, is the number of tokens along one side of a square image. 32 means the 512² graphs and 64 the 1024² graphs, and the same value is written for every aspect ratio. The σ values of `lo8` are `3t / (1 + 2t)` at t = 1, 7/8, …, 1/8. `sp8` moves to the larger grid when σ falls below 0.7. The σ at that point is e, the new σ is `2e / (1 + e)`, and the remaining σ values are multiplied by the same ratio, `2 / (1 + e)`. `full8`, used when SPEED is off in the app, has no files: its σ and modulation values are the same as `lo8`, so the engine reads `lo8` and only switches to the 1024² graphs.

Modulation values depend on the checkpoint and σ, so if you change a schedule, make `_mods`, `_fmods` and `_adaln` again with it. If the number of steps or any σ differs between the schedule and these files, the image breaks or the engine stops.

## What the engine computes on the CPU

The DiT graphs cover only the 28 blocks. `engine.cpp` handles the first and final layers and the stepping. Follow the same order when you make the PC reference.

1. **Noise**: the same values as `torch.manual_seed(seed); torch.randn(...)` (mt19937 on the CPU), shaped [16, height/8, width/8]. For `sp8`, it takes the orthonormal 2D DCT (discrete cosine transform) of this noise, keeps only the top-left quarter, which holds the low frequencies, and transforms that back to start at half size. It makes a second noise with `seed + 1000` for the move to the larger size.
2. **First layer**: groups the latents into 2×2 cells, multiplies by `embed_w` and divides by 8. The 64 values are ordered [channel 16, vertical 2, horizontal 2].
3. **Blocks**: worker process 0 runs groups 0 and 1, then process 1 runs groups 2 and 3.
4. **Final layer**: multiplies `(h - mean) / std · (1 + scale) + shift` by `final_w`. The input is at 1/8, so the ε of the normalization is 1e-6/64. Unlike the first layer, the 64 values that come out are ordered [vertical 2, horizontal 2, channel 16].
5. **Euler**: `x += v · (next_σ - σ)`.
6. **Changing size** (before the sixth step of `sp8`): takes the larger noise multiplied by e as DCT coefficients (without applying a DCT to it), replaces the top-left quarter with the DCT of the small latents, transforms back, and multiplies by `2/(1+e)`. This happens in latents, not pixels, so the VAE is not involved.
7. **Decoding**: ends the worker processes first to free memory, then loads the VAE decoder.

**LLLite** is applied only at steps where σ is above 0.7 for Composition, and at every step for Inpaint. With `sp8`, both apply only to the 512² steps. For poses, the app writes 1 at the end of the `lite` line to leave out the outermost row of tokens on each edge (the engine's default is 0). Otherwise, black bands appeared on the right and bottom of the image.

**Inpaint**: at every step, the latents outside the painted area are set back to `σ·noise + (1 - σ)·original`, and the velocity there is `(x - original)/σ`. For the 512² steps of `sp8`, the original is the image shrunk to half and encoded separately. When denoise is below 1, the first steps are skipped. At the very end, covering the unpainted area with the original pixels is done **by the app**, not the engine.

## Compiling

You can compile on a PC without the phone. This was done with Python 3.12, `onnx` 1.24.0, `onnxruntime` 1.32.0 and `onnxruntime-qnn` 2.9.0, which includes QNN 2.53. **The QNN libraries in the app must be the same version.** With a different version, the phone gave error 5000.

```sh
uv venv --python 3.12
uv pip install onnx==1.24.0 onnxruntime==1.32.0 onnxruntime-qnn==2.9.0 numpy pillow
mkdir src out ship      # assembled ONNX, compiled files, files for the phone
```

```python
import sys, onnxruntime as ort, onnxruntime_qnn as qnn

SOC, ARCH = "43", "73"   # from the table below
ort.register_execution_provider_library("QNNExecutionProvider", qnn.get_library_path())
dev = [d for d in ort.get_ep_devices() if d.ep_name == "QNNExecutionProvider"][:1]

g, keep = int(sys.argv[1]), []                  # group number 0-3
names = [f"u{g}_1024", f"u{g}_512"]             # at first, only the two unified graphs
# names += [f"n{g}_1024", f"n{g}_512", f"us{g}_1024", f"ns{g}_1024", f"ul{g}_1024"]
pairs = [(f"src/{n}.onnx", f"out/{n}.onnx") for n in names]
for i, (src, out) in enumerate(pairs):          # graphs of one group together: they share weights
    so = ort.SessionOptions()
    cfg = {"session.disable_cpu_ep_fallback": "1", "ep.context_enable": "1",
           "ep.context_file_path": out, "ep.context_embed_mode": "0", "ep.share_ep_contexts": "1"}
    if i == len(pairs) - 1:
        cfg["ep.stop_share_ep_contexts"] = "1"
    for k, v in cfg.items():
        so.add_session_config_entry(k, v)
    so.add_provider_for_devices(dev, {
        "backend_path": qnn.get_qnn_htp_path(), "soc_model": SOC, "htp_arch": ARCH,
        "enable_htp_fp16_precision": "1", "enable_htp_spill_fill_buffer": "1",
        "htp_graph_finalization_optimization_mode": "3"})
    keep.append(ort.InferenceSession(src, so))
```

Save it as `compile_group.py` and run it in a new process for each group.

```sh
for g in 0 1 2 3; do uv run python compile_group.py $g || break; done
```

Use the same code to try a single block or to compile the VAE graphs. Put the ONNX file in `src` and only its name in `names`.

| Graphs compiled together | Time per group | Peak RAM | Size of `u{g}_1024_qnn.bin` |
|---|---|---|---|
| The two unified | 7–11 min | 5–8 GB | 508 MB |
| + the two light | about 20 min | 17 GB | 561 MB |
| + the two sparse | about 30 min | 27 GB | 632 MB |
| + `ul` (all seven) | about 40 min | 31 GB | 681–700 MB |

- There is one weight file per group, named after the first graph compiled, such as `u0_1024_qnn.bin`. The shells of the other graphs point to this name too, so **do not rename the file.**
- If you change or add even one graph, compile all graphs of that group together again.
- When RAM runs out, Linux kills the process without a message. Any `_qnn.bin` left behind is unusable.
- All seven could also be compiled together on a Linux PC with 31 GB of RAM (the process peaked at 28 GB). Move the large constants out of the ONNX file as below, and use jemalloc through the `LD_PRELOAD` environment variable. The graphs made this way gave bit-identical results.

```python
onnx.save(onnx.load("src/u0_1024.onnx"), "ext/u0_1024.onnx", save_as_external_data=True,
          all_tensors_to_one_file=True, location="u0_1024.onnx.data", size_threshold=65536)
```

### Making the shells

Compiling gives a small ONNX file with one EPContext node for each graph. Join those of two groups to make `p0` (groups 0 and 1) and `p1` (groups 2 and 3).

| To make | Join |
|---|---|
| `p{0,1}_{1024,512}.onnx` | `u{g}_1024`, `u{g}_512` |
| `n{0,1}_{1024,512}.onnx` | `n{g}_1024`, `n{g}_512` |
| `ps{0,1}_1024.onnx`, `ns{0,1}_1024.onnx` | `us{g}_1024`, `ns{g}_1024` |
| `pl{0,1}_1024.onnx` | `ul{g}_1024` |

```python
import glob, onnx
from onnx import helper as H

def shell(name, groups, src="src", out="out", dst="ship"):   # e.g. shell("p0_1024", ["u0_1024", "u1_1024"])
    nodes, ins, outs, mid = [], {}, [], []
    gs = [f.lstrip("unsl")[0] for f in groups]                # the two group numbers
    link = f"h{gs[1]}"                                       # the hidden state between the two groups
    for f in groups:
        m = onnx.load(f"{out}/{f}.onnx", load_external_data=False)
        node, = m.graph.node                                  # EPContext. Do not rename it
        nodes.append(node)
        g = onnx.load(f"{src}/{f}.onnx", load_external_data=False).graph
        for v in g.input:
            if v.name != link and v.name in node.input:
                ins.setdefault(v.name, v)
        for v in g.output:
            (mid if v.name == link else outs).append(v)
    size = [a.i for g in gs for f in glob.glob(f"{out}/*{g}_*.onnx") for a in onnx.load(f, load_external_data=False).graph.node[0].attribute if a.name == "max_size"]
    for n in nodes:                                           # working buffer: the largest among all graphs of both groups
        for a in n.attribute:
            if a.name == "max_size":
                a.i = max(size)
    m2 = H.make_model(H.make_graph(nodes, name, list(ins.values()), outs, value_info=mid), opset_imports=m.opset_import)
    m2.ir_version = 10                                        # what ONNX Runtime on the phone can read
    onnx.save(m2, f"{dst}/{name}.onnx")

KINDS = [("p", "u", 1024), ("p", "u", 512)]                   # later: ("n","n",1024), ("n","n",512), ("ps","us",1024), ("ns","ns",1024), ("pl","ul",1024)
for name, graph, size in KINDS:
    for i in (0, 1):
        shell(f"{name}{i}_{size}", [f"{graph}{2*i}_{size}", f"{graph}{2*i+1}_{size}"])
```

- The node name is the name of the graph inside the context file. If you change it, the graph cannot be found.
- `max_size` is the size of the working buffer. The two groups share one buffer, so every shell needs **the largest value among all graphs in both `_qnn.bin` files**. If it is too small, you get error 5010 even when the graph being loaded is small. What the compiler writes in each shell is only the largest value up to that graph, so it cannot be used as it is. Do not leave shells from another compilation in `out`.
- Copy `u0~u3_1024_qnn.bin` from `out` to `ship`. The shells and these four files must be in the same folder.

### Running a single block

`engine` needs all four groups. To run a single block on the phone, write a small separate program with the ONNX Runtime C++ API. Put the shell ONNX from `out` and the `_qnn.bin` it points to in the same folder on the phone, after setting the shell's `ir_version` to 10. The program opens the shell with the same options as `headNpu` in `engine.cpp`, reads the input files, calls `Run`, and saves the time and the outputs. `runner/build.sh` builds `runner/<name>.cpp` for the phone. Use the same input files as on the PC, or the results cannot be compared.

### Chip numbers

| Chip | `soc_model` | `htp_arch` | One block compiled on a PC |
|---|---|---|---|
| Snapdragon 8 Gen 1 (SM8450) | 36 | 69 | Yes |
| Snapdragon 8+ Gen 1 (SM8475) | 42 | 69 | Yes |
| **Snapdragon 8 Gen 2 (SM8550)** | **43** | **73** | Yes. Everything verified on the phone |
| Snapdragon 8s Gen 3 (SM8635) | 68 | 73 | **No** |
| Snapdragon 8 Gen 3 (SM8650) | 57 | 75 | Yes |
| Snapdragon 8 Elite (SM8750) | 69 | 79 | Yes |
| Snapdragon 8 Elite Gen 5 (SM8850) | 87 | 81 | Yes |

The numbers are from [ExecuTorch's table](https://github.com/pytorch/executorch/blob/main/backends/qualcomm/serialization/qc_schema.py). "Yes" means only that the 1024² and 512² unified graphs of block 14 (before the restructuring above) **compiled** with the code above. Whether groups of 7 blocks compile, whether they run on a phone with that chip, and how fast and accurate they are was not checked. The light, sparse attention, LLLite and VAE graphs have been compiled only for the 8 Gen 2.

The SM8635 rejected every floating-point operation (error 3110). Its NPU does not seem to support fp16 **[Assumed]**. If so, the whole graph would have to be converted to integers.

## Running the engine without the app

Before changing the app, make an image from the shell. The engine is an executable that starts anew for every image.

What goes in `pkg/` is under [Libraries and NDK](MAINTENANCE.en.md#3-libraries-and-ndk) in MAINTENANCE.en.md. Run these commands with bash in the repository folder.

```sh
export MSYS_NO_PATHCONV=1                          # so that Git Bash on Windows does not rewrite /data/… paths
D=/data/local/tmp/anima
adb shell mkdir -p $D/m/t $D/m/mine $D/w
bash runner/build.sh engine                        # without REL=1: easier to compare with the PC or the engine before a change
adb push runner/engine pkg/ort-android/jni/arm64-v8a/libonnxruntime.so $D/
Q=pkg/qnn-runtime-2.53/jni/arm64-v8a               # replace V73 with your chip's version
adb push $Q/libQnnHtp.so $Q/libQnnSystem.so $Q/libQnnHtpV73Stub.so $Q/libQnnHtpV73Skel.so $D/
```

`-march` and `-mtune` in `runner/build.sh` are set for the CPU of the 8 Gen 2. Check them for another chip.

Shared files go in `$D/m`, and files that differ per model in `$D/m/mine`. You can get the shared files from Hugging Face. This is everything the first 512² image needs. It is decoded with the pixel head on the CPU. This list and the commands below were run as written on the S23+; one image with the unified graph took 16 seconds.

```sh
HF=hf                                              # folder downloaded from Hugging Face. ship has the files you made
(cd "$HF" && adb push lo8.txt freq.bin embed_w.bin empty_ctx.bin g_none.ab g_none.g head.onnx $D/m/)
adb push "$HF/t/." $D/m/t/
(cd ship && adb push p0_512.onnx p1_512.onnx u0_1024_qnn.bin u1_1024_qnn.bin u2_1024_qnn.bin u3_1024_qnn.bin \
    lo8_mods.bin lo8_fmods.bin final_w.bin $D/m/mine/)
```

`prompt.txt` is a UTF-8 text file. Start with a few simple tags, without nudity or a complicated composition.

```sh
printf '%s' 'masterpiece, best quality, 1girl, solo, school uniform, smile, upper body, classroom' > prompt.txt
```

The job file, `job.txt`:

```
prompt /data/local/tmp/anima/w/prompt.txt
seed 42
size 512 512
model mine
plan lo8
base g_none
out /data/local/tmp/anima/w/out.rgba
```

| To draw | `plan` | `size` | Also needed |
|---|---|---|---|
| 512 class | `lo8` | up to 1,024 tokens | The files above |
| 1024 class | `sp8` | up to 4,096 tokens | `p0·p1_1024.onnx`, `sp8.txt`, `sp8_mods.bin`, `sp8_fmods.bin` |
| 1024 class, SPEED off | `full8` | up to 4,096 tokens | `p0·p1_1024.onnx` (the schedule and modulation values are read from `lo8`) |

Both numbers in `size` must be multiples of 32 between 256 and 1792. The number of tokens is `width/16 × height/16`.

```sh
adb push job.txt prompt.txt $D/w/
adb shell "cd $D; chmod 755 engine; export LD_LIBRARY_PATH=$D ADSP_LIBRARY_PATH=$D DUMP=1; sleep 300 | { timeout 300 ./engine m w w/job.txt; pkill -P \$\$ sleep; }"
adb pull $D/w/out.rgba; adb pull $D/w/lat.bin
```

- When its standard input closes, the engine assumes the app has been closed and stops. That is why `sleep` is piped into it, and ended once the engine is done. A `Terminated` message at the end is normal. If the last line of the log is `@done`, it worked.
- `out.rgba` is width × height × 4 bytes, and `lat.bin` is f32 [16, height/8, width/8].
- To see the image and compare it with the PC:

  ```python
  import numpy as np
  from PIL import Image
  W, H = 512, 512
  Image.fromarray(np.fromfile("out.rgba", "u1").reshape(H, W, 4)).save("out.png")
  # pc_lat.bin: from the fp32 model on the PC with the same noise and prompt, after the last step and before decoding, f32 [16, H/8, W/8]
  a, b = np.fromfile("lat.bin", "<f4"), np.fromfile("pc_lat.bin", "<f4")
  print(np.linalg.norm(a - b) / np.linalg.norm(b))
  ```
- Keep the screen on. With it off, the CPU and NPU slow down.

### Extra files per feature

| Feature | In `$D/m` | In `$D/m/mine` |
|---|---|---|
| LoRA | `lq.bin`. For LoRAs that also train adaLN, those in `mine` too | `adaln.bin`, `<plan>_adaln.bin` |
| Reference images | `g_*` and `r_*` for the mode, `enc.onnx` (or `encn`) | `refmods_*.bin` for the mode, `p0·p1_512.onnx` |
| Composition, Inpaint | `lite/`, `enc.onnx` (or `encn`) | `pl0·pl1_1024.onnx` with `full8` |
| Light, sparse attention | | `n0·n1_…`, `ns0·ns1_1024.onnx`, `ps0·ps1_1024.onnx` |
| NPU decoder and encoder | `decn.onnx`, `decn_qnn.bin`, `encn.onnx`, `encn_qnn.bin` | |

### Other lines of the job file

Every line is described at the top of `engine.cpp`. The files they point to look like this.

| Line | File format |
|---|---|
| Images in `ref`, `edit` and `lite` | `.rgb`: int32 width, int32 height, then RGB bytes |
| Mask in `edit` | One byte per pixel. **1 is the area to redraw** (not 255), 0 the area to keep |
| Table in `lora` | One line per module: `<block> <module> <A dtype> <A offset> <B dtype> <B offset> <rank> <alpha>`. The dtype is `F32`, `F16` or `BF16`. Offsets are in bytes from the start of the LoRA file; for safetensors, `8 + header length (the uint64 at the start) + data_offsets[0]`. If the LoRA has no alpha, write the rank. Modules 0–9 are i in the table above; 10–15 are adaLN (self-attention 1 and 2, cross-attention 1 and 2, MLP 1 and 2) |
| Cache keys in `loraid`, `refid` and `edit` | Any text without spaces. If a key is the same as before, the engine reuses the result left in the work folder, so **change the key whenever the input changes**, including the strength of a LoRA or the token limit of a reference |

Reference images can be any size. The engine resizes them, keeping the aspect ratio closely, to the largest size whose sides are multiples of 16 and whose tokens stay within the limit in the `ref` line (`fit` in `runner/prep.h`). Images that are too long and narrow give an error.

### Environment variables

Only whether a variable exists matters, not its value. Even `NOLITE=0` turns it on.

| Variable | Effect |
|---|---|
| `DUMP=1` | Leaves `lat.bin`, `feat.bin`, `prev.bin`, `ctx.bin` and `ctxv.bin` in the work folder |
| `NOLITE=1` | Draws with the unified graph even if the light one exists. With `sparse 1`, and if its conditions are met, the 1024² steps use the sparse version of the unified graph (`ps…`) |
| `NOOVL=1` | Does not overlap text encoding with loading the model |
| `BOTH=1` | Keeps the 512² and 1024² graphs loaded together (uses more NPU memory) |
| `KEEP=1` | Does not free a graph's memory when it is unloaded |
| `DECHEAD=1` | Uses the pixel head instead of the VAE decoder |
| `HEADCPU=1` | Runs the pixel head on the CPU. If `decn` exists, set `DECHEAD` too |
| `ENCCPU=1` | Runs the VAE encoder on the CPU |
| `NOMAP=1` | Reads context files into memory instead of mapping them |
| `OLDREAD=1` | Turns off the faster way of reading context files |
| `NOZMAP=1` | Turns off the shared zero memory used for inputs that are not in use |

Use the last three to find the cause when a new library version causes trouble.

## Checking the result

An image that looks plausible is not enough. Compare numbers with fp32 on the PC at every stage. Relative error is `‖a - b‖ / ‖b‖` (L2), where b is fp32 on the PC.

- **Blocks and groups**: with the same input, the output error was 0.3–2%. Running the QDQ graph on the PC's CPU gives almost the same values, so you can catch mistakes here before using the phone. If the error is much larger, suspect value ranges that are too small first.
- **Finished latents**: 0.08–0.54 with the same prompt and noise (similar for the unified and light graphs, slightly larger for the 512 class). Errors grow with every step, so this much is normal. Also look at the images to see that the composition and characters match.
- **Light graph**: it is not bit-identical to the unified graph. With the same seed, small parts such as a hat or a hand can differ, so do not compare the two with each other; compare each with fp32 on the PC. `graph n` or `graph p` in the log tells you which one was used.
- **After adding graphs and recompiling**: graphs you did not change must give latents bit-identical to before. To compare with a build that had only the unified graphs, run with `NOLITE=1` and leave out `sparse`. For references or Inpaint, the encoder must be the same too. If you added `encn` in between, run both with `ENCCPU=1` and new cache keys.
- **The unified graph with LLLite off**: its images should look the same as those from a graph built without the LLLite inputs (relative latent difference 0.06).
- **When you change the engine**: compare `lat.bin` bit for bit with the one from before. Build both with the same options.
- If steps suddenly slow down partway, check the phone's temperature too.

For reference, one image on the S23+ takes this long (light graph, 30-token prompt):

| | One step | One image |
|---|---|---|
| 512² (`lo8`) | about 0.6 s | about 12 s |
| 1024² (`sp8`) | 0.6 s × 5 + switch + 3.7 s × 3 | about 25 s |
| 1024² (`sp8`), sparse attention | 2.8 s for a large step | about 22 s |
| 1024² (`full8`) | about 3.8 s | about 38 s |
| 1024² (`full8`), sparse attention | about 2.8 s | about 30 s |
| 1024² (`full8`), Composition or Inpaint (`ul`) | about 4.6 s | about 48–55 s |

One step of the unified graph takes about 1 second at 512² and about 4.6 seconds at 1024².

## Error codes

| Code | Meaning | Where to look |
|---|---|---|
| 1002 (loading) | Over the NPU limit of one process, regardless of free RAM | Number of groups per process, working buffer |
| 1002 (compiling) | The shape or data type of the graph was not accepted | Happened when weights were passed as int16 inputs, and when softmax was written out by hand |
| 3110 | The chip rejected an operation or data type | Whether the chip supports fp16 |
| 5000 | The context file and the libraries have different QNN versions | The QNN used to compile and the version of `libQnn*.so` |
| 5010 | The working buffer is too small | `max_size` in the shells |

The driver writes the details to `adb logcat`. After error 1002 the NPU restarts, but the next run worked normally.

## Memory

The app is tuned for a phone with 8 GB of RAM, so it should mostly work on phones with the same or more **[Assumed]**. Measure again on a new chip.

- **The NPU limit is separate from RAM.** On v73, one process could load only about 3.47 GB, and was refused beyond that even with plenty of free RAM. That is why two worker processes take two groups each.
- Graphs of different sizes are not kept loaded together; only those in use are. So `sp8` spends about 2.5 more seconds switching graphs partway.
- `runner/ctxmap.h` replaces ONNX Runtime's way of reading a file of over 0.5 GB entirely into the heap with file mapping. This greatly reduced how often other apps were killed. It relies on the internals of ONNX Runtime 1.29.0, so **check it again if you change the version.**
- `runner/qnnhook.h` loads only the graphs in use out of the seven in a context file. It uses positions in the QNN function table directly, so **check it again if you change the QNN version.**
- Memory that only one graph reads and writes is listed in `own` in `core.h` and is freed when that graph is unloaded. If you add some, list it there and check that the result is the same as with `KEEP=1`.
- With 12 GB of RAM or more, it may be worth keeping the model loaded between images. With 8 GB it was slower, so it was removed.
- While drawing, watch both the lowest free RAM and the number of apps killed by `lmkd`. Even if an image comes out, every other app on the phone may have been killed. The engine stops by itself when free RAM stays below 300 MB for 0.5 seconds. The engine logs free RAM as `lowest avail` (MB).

## What to change in the app

Kotlin files are under `app/src/main/java/app/anima/phone/`, and `assets/` and `res/` under `app/src/main/`.

**For another chip**

- `backend/Chip.kt`: decides which chips run normally, which run in compatibility mode and which are blocked (values of `Build.SOC_MODEL`). Once you have compiled for a new chip, move it to `TESTED` so that the compatibility notice goes away and time estimates appear. Also change the chip named in `error_device_advice` in both `strings.xml` files.
- `htp` in `app/build.gradle.kts`: the NPU generations included in the APK. If you support only one, remove the others to make the APK smaller. qnn-runtime 2.53 includes v68, v69, v73, v75, v79, v81 and v85.
- `Fraction` in `backend/NpuBackend.kt`: the time of each stage, used to estimate the time left. Replace it with values measured on the new phone.
- Files differ per chip, so supporting several chips in one app needs new code that picks the list for each chip.

**For another checkpoint**

- Create a folder in the model folder whose name starts with `turbo-`, such as `turbo-v1.2`, and put only the files that differ per model in it. The engine always reads the rest (`embed_w.bin`, `t/`, `empty_ctx.bin`, `lq.bin`, the LoRA sets, the schedules) from the top of the model folder. If any of those differ for the new checkpoint, change the engine and the app to pick them per model.
- Add the name shown on screen to `backend/Names.kt`.
- If you invent a new name for a file that differs per model, add it to `OWN` in `backend/ModelStore.kt` too. Files for 0.2 at the top of the folder are recognized by name, and any name missing there is treated as shared by all models.

**For both**

- `assets/models.tsv` (SHA-256, size and path separated by tabs) and `assets/model_source.txt` (the download address): the app downloads only files in this list, and checks files added from a folder against it. If even one shared file or one file of a model is missing, that model counts as unusable. **List only what you have made.** Shells go in as pairs. Also list `decn` and `encn`, and the files in `lite/` for Composition and Inpaint, if you have them. Without `ps0_1024.onnx` the sparse attention switch is hidden, and without `pl0_1024.onnx` SPEED cannot be turned off while Composition or Inpaint is in use.
- `PATH` and `PAGE` in `data/UpdateCheck.kt`: the repository where "Check now" in Settings looks for a new version. `PORTING` in the same place is the address of this guide, opened from the compatibility mode notice. If you distribute a fork, **change both to your own repository.** Otherwise it offers this repository's app as the new version. The rules for tags and version names are in [MAINTENANCE.en.md](MAINTENANCE.en.md#version-check-and-releases).

## What did not work

These were tried on v73 and dropped. Other generations may differ.

- Loading the 28 blocks one by one: error 1002 at the 19th.
- Computing the attention scores in integers too: about five times slower.
- 8-bit values in the MLP: 10% faster, but the error rose from 0.6% to 6%.
- Drawing 1024² as four 512² pieces: a new character appeared in each piece.
- Passing whole weights with the LoRA merged in as inputs: 1.7 times slower than the LoRA branch (512² block).
- Sparse attention only in the last two steps: slower overall, because it needs one more graph switch.
- Optimization level 1 when compiling: runs 50% slower. Use level 3.
- Compiling on the phone: 49 seconds and 1.2 GB of RAM for one 512² block, before the restructuring above. Too heavy for the whole model.
- Vulkan (GPU): one block was 3.7–4.7 times slower than on the NPU, so the rest was not built.

## When you distribute it

Converted models keep the license of the original. Anima and its converted versions are for non-commercial use only, and you must include a copy of the license, the notices, and a statement that you changed it. `legal/NOTICE-model.txt` in this repository is an example. Qualcomm's libraries may be distributed only inside an app.
