# Model Hub

**Browse Hugging Face, download a GGUF model, and chat with it entirely on your phone.**

Model Hub is a native Android app (Kotlin + Jetpack Compose) that connects to the
[Hugging Face Hub](https://huggingface.co/models), downloads GGUF model files with
resumable, verifiable transfers, checks whether each model actually fits your
device's RAM and storage, and runs inference locally — no account, no cloud, no
tracking. After the download, chat works fully offline.

![License](https://img.shields.io/badge/License-Apache%202.0-blue)
![Android](https://img.shields.io/badge/Android-API%2026%2B-brightgreen)

## Screenshots

| Discover | Model detail | Chat |
|---|---|---|
| Search & filter the Hub, GGUF-only mode | Per-file sizes, quantization, device-fit verdicts | Streaming local inference |

## Features

- **Discover** — search Hugging Face (`pipeline_tag=text-generation`), sort by
  downloads / likes / newest, paginated results, and a "GGUF only" filter.
- **Model details** — real Hub metadata (license, architecture, context length,
  downloads/likes) and every `.gguf` file with its exact size and quantization
  label (Q4_K_M, Q8_0, IQ4_XS, …), straight from `GET /api/models/{id}?blobs=true`.
- **Device-fit verdicts** — before you download, each file is rated for *your*
  phone: **Recommended / Should run / Tight fit / Won't fit**, based on estimated
  peak RAM (weights + KV cache + runtime overhead) vs. your total RAM, plus a
  free-storage check.
- **Resumable downloads** — WorkManager foreground downloads with HTTP Range
  resume, pause/resume/retry, progress notifications, size verification, and a
  GGUF-magic sanity check so an error page can never be saved as a "model".
  The WorkManager foreground service declares its `dataSync` type in our
  manifest (the library leaves it to the app) — without that declaration,
  Android 14+ kills the process the moment a download starts. Downloads run
  as expedited work and survive backgrounding within platform limits.
- **No account needed for public models** — browsing and downloading public
  Hugging Face models is fully anonymous. A token is only ever asked for when
  a gated/private repository actually returns 401/403, and the error then says
  so plainly ("This model requires Hugging Face access").
- **My library** — installed models are rescanned from disk; each shows its
  parsed GGUF header (architecture, parameters, quantization) and a fit verdict
  using the exact KV-cache size from its metadata.
- **Offline chat** — a pure-Kotlin, llama.cpp-semantics inference engine reads
  weights via `mmap` (no copying into RAM), applies the model's own
  `tokenizer.chat_template` (mini-Jinja renderer; built-in ChatML / Llama 3 /
  Mistral / Llama 2 presets as fallback), and streams tokens with
  temperature / top-K / top-P sampling. Generation is cancellable; the context
  window is auto-sized to your RAM.
- **Optional Hugging Face token** — only needed for gated repos. Stored
  encrypted with an Android Keystore AES-GCM key, sent only to huggingface.co,
  never bundled with the app.

## Formats, runtimes and honest support states

Model Hub analyses every repository's real file list before download and
classifies it into one of four support states — it never claims more than
the bundled runtimes can do:

| State | Meaning |
|---|---|
| **Runs on this phone** | Single-file GGUF with a supported architecture (llama incl. Mistral, qwen2, qwen3) — downloads, loads and chats offline. |
| **Runs via your own server** | Chat-capable models served by an OpenAI-compatible endpoint you configure yourself (llama.cpp server, LM Studio, vLLM, OpenAI, …). Your messages leave the phone only when you use this, and the app says so. |
| **Downloadable, not runnable** | Safetensors / ONNX / TFLite / PyTorch repos (no Android runtime is bundled), sharded GGUF groups, or GGUFs of unsupported architectures. Files can be downloaded and kept, but cannot be executed. |
| **Not supported** | Repos with no identifiable weight files, or tagged-GGUF repos with no .gguf files yet. |

Before any download the detail screen shows exactly which files are
required, their sizes and total, the runtime that would serve the model,
and the estimated peak RAM on your device. Multi-file (sharded) GGUFs
download all shards into the model's folder; every file is size-checked,
GGUF-magic-checked and — when the Hub publishes an LFS hash — SHA-256
verified before it can be marked complete.

## Supported GGUF models

- **Architectures:** `llama`, `qwen2`, `qwen3` (incl. NEOX RoPE, linear/YaRN
  scaling, sliding-window attention, GQA, QKV biases, QK-norm — llama.cpp rules).
- **Tokenizers:** SentencePiece (`tokenizer.ggml.model = "llama"`, e.g.
  LLaMA/Mistral) and GPT-2-style BPE (`= "gpt2"`, e.g. Qwen, LLaMA 3) with
  special-token handling and byte fallback.
- **Quantizations:** F32, F16, BF16, Q4_0, Q4_1, Q5_0, Q5_1, Q8_0, Q4_K, Q5_K, Q6_K.
  (I-quants IQ* and Q2_K/Q3_K files are downloadable but will report an honest
  "unsupported type" error at chat time.)

## How the fit verdict works

```
peak RAM ≈ file size × 1.10  +  KV cache  +  384 MiB overhead
KV cache = (keyLen + valueLen) × kvHeads × 4 × layers × min(context, 2048)
           (exact from GGUF metadata when known; else 15% of weights)
```

| Peak vs total RAM | Verdict |
|---|---|
| ≤ 55% | Recommended |
| ≤ 80% | Should run |
| ≤ 100% | Tight fit |
| > 100% | Won't fit |

## Building

Requires JDK 17 and Android SDK 35.

```bash
./gradlew testDebugUnitTest   # JVM unit tests (parser, tokenizer, inference vs fixtures, HF JSON)
./gradlew assembleDebug       # debug APK -> app/build/outputs/apk/debug/app-debug.apk
```

CI (`.github/workflows/android.yml`) runs the unit tests and builds a debug APK
on every push; the APK artifact is attached to each successful run.

## Tests

The pure-Kotlin core is verified against tiny hand-generated GGUF fixtures
(`tools/make_tiny_gguf.py` writes them; a NumPy reference implementation of the
forward pass provides expected logits/tokens):

- 50 core tests: GGUF parsing (v2/v3), every quantization kernel, SPM/BPE
  tokenizers, chat templates (incl. the real Qwen2.5 template), end-to-end
  inference on 3 fixture models (F32/SPM, mixed quants/BPE, K-quants), sampling,
  and the compatibility engine.
- 5 Hugging Face parser tests using payloads shaped like the live Hub API.

Run `python3 tools/make_tiny_gguf.py` to regenerate the fixtures.

## Architecture

```
app/src/main/java/com/modelhub/app/
├── core/            pure Kotlin, no Android deps (runs in JVM tests)
│   ├── gguf/        GGUF parser, mmap data source, quantization kernels
│   ├── tokenizer/   SPM + BPE tokenizers, mini-Jinja chat templates
│   ├── inference/   model config, transformer engine, samplers, generator
│   └── compat/      device-fit estimation
├── data/
│   ├── hf/          Hugging Face REST client (HttpURLConnection) + parsers
│   ├── download/    WorkManager downloads (Range resume) + registry
│   ├── device/      RAM/storage/ABI probing
│   ├── models/      on-disk library scanner (GGUF header parse)
│   └── storage/     DataStore settings, Keystore-encrypted HF token
├── ui/              Compose screens + ViewModels (discover/detail/library/downloads/chat/settings)
└── di/              manual AppContainer
```

See [docs/TECHNICAL.md](docs/TECHNICAL.md) for design details and limitations.

## Limitations (honest list)

- **CPU-only, pure Kotlin.** Inference is correct but slower than llama.cpp's
  native kernels — expect a few tokens/second for ~1B models on a modern phone.
  Small models (≤3B at Q4) are the practical sweet spot.
- **No image/multimodal chat.** Text-only GGUF models with a supported tokenizer.
- **Speed-test rating bands are uncalibrated defaults** (≥8 tok/s "Fast",
  ≥3 tok/s "OK"). They will be calibrated once real hardware runs exist.
- **Fit thresholds (≤45% / ≤60% of RAM) are design values, not calibrated.**
- **No emulator/device testing has happened in CI** — everything beyond unit
  tests and compile checks (rendering, notifications, Wi-Fi gating, speed
  test measurements, onboarding, navigation rail) is built but untested.
- **String resources**: onboarding and Your-phone are extracted; older screens
  still have hardcoded English strings (follow-up).

## License caveats

Model Hub itself is Apache-2.0. Each model you download keeps its own license —
the detail screen shows it when the Hub reports one. Check before redistributing
or commercial use.

## License

Apache-2.0 — see [LICENSE](LICENSE).
