# Model Hub — technical notes

## Repository audit (starting point)

The repository originally contained only `LICENSE` and a one-line `README.md`
(single commit). There was no Android project to fix, so the entire application
was built from scratch: Gradle scaffold, a pure-Kotlin inference core verified
against a NumPy reference, and the full Android app on top.

## Build & verification status

- **JVM unit tests: 55 passing** (50 core + 5 Hugging Face parser tests).
  Run with `./gradlew testDebugUnitTest`.
- **APK build: verified in GitHub Actions.** `.github/workflows/android.yml`
  runs `testDebugUnitTest`, `assembleDebug`, `assembleDebugAndroidTest`, and a
  lint pass on every push; a green run attaches `modelhub-debug-apk`
  (17.7 MB) as a build artifact. The development sandbox has no Android SDK
  and no route to dl.google.com/Maven Central or the Actions log/artifact
  hosts, so compilation was verified by CI rather than locally — the CI
  script (`.github/scripts/gradle-run.sh`) re-emits compiler/test errors as
  check-run annotations for exactly that reason. Several real compile errors
  (a lost closing brace, wrong property/overload names) were found and fixed
  through that loop before the first green build.

## Inference engine (pure Kotlin, llama.cpp semantics)

Implemented from the GGUF/llama.cpp specifications and cross-checked against a
NumPy reference forward pass on generated fixtures:

- GGUF v2/v3 parsing (little/big endian sniffing, alignment, tensor table,
  metadata arrays). Weights are memory-mapped; tensors are sliced so index 0 is
  the tensor start.
- Quantization kernels (dequantize-on-the-fly): F32, F16, BF16, Q4_0, Q4_1,
  Q5_0, Q5_1, Q8_0, Q4_K, Q5_K, Q6_K. Block types enforce llama.cpp's row
  divisibility (32 for legacy quants, 256 for K-quants).
- Architectures: `llama`, `qwen2`, `qwen3` — pre-norm RMSNorm, GQA, causal
  attention with per-layer KV cache, sliding window (qwen2), QKV biases and
  QK-norm (qwen3), NEOX RoPE with linear and YaRN scaling (`ropeFrequencies()`
  + `qScale`, matching `ggml-cpu/ops.cpp`), SwiGLU MLP, tied embeddings fallback.
- Tokenizers: SentencePiece longest-match with `<0xXX>` byte fallback; GPT-2
  and GPT-4/llama3-style BPE pre-tokenization; control/user-defined specials
  matched before segmentation.
- Chat templates: a small Jinja renderer (if/for/set, filters, whitespace
  control, string-aware tag scanning) validated against the real Qwen2.5
  template output; CHATML/LLAMA3/MISTRAL/LLAMA2 presets as fallbacks keyed on
  special tokens.
- Sampling: greedy / temperature + top-K + top-P (seeded); `TextGenerator`
  stops on EOS/EOT, token budget, full context, or a cancellation flag checked
  between tokens.

Known correctness detail caught by tests: in Q6_K the second half of a block
uses scale indices 8..15 (ggml advances its scale pointer) — the fixture
generator's reference had this wrong initially; the Kotlin kernel was right.

## Hugging Face integration

Endpoints used (all against `https://huggingface.co`):

- `GET /api/models?search=&pipeline_tag=text-generation&sort=&direction=-1&limit=`
  with `Link: rel="next"` pagination.
- `GET /api/models/{id}?blobs=true` — file list with `size` and `lfs.sha256`,
  plus the `gguf{}` block (architecture, context length) and `cardData`
  (license, base model). Parsers are tested against payloads captured from the
  live API (Qwen/Qwen2.5-0.5B-Instruct-GGUF).
- `GET /{id}/resolve/main/{file}` for downloads (Range resume supported).

Errors map to typed `HfException`s (401/403 gated hints, 404, 429 with
Retry-After, network, parse). An optional bearer token comes from
`UserTokenStore` (Android Keystore AES-GCM, DataStore-adjacent prefs file);
no token is baked into the app or repository.

## Model support matrix

`core/formats/ModelSupport.kt` (pure Kotlin, fully unit-tested) is the
single source of truth for what a repository is and what the app can do
with it:

- **Format detection** from the real file list: GGUF, Safetensors, ONNX,
  TFLite/LiteRT, PyTorch (.pt/.pth/pytorch_model*.bin), with the repo's
  `library_name` as fallback when no weight files exist yet.
- **GGUF planning**: deterministic best-quant pick (Q4_K_M preferred, then
  a fixed quality/size order); sharded groups (`*-00001-of-000NN.gguf`)
  plan ALL shards plus optional `mmproj` projectors.
- **Transformers-family planning**: weights + shard index + required
  companions (`config.json`, `tokenizer.json`/`tokenizer.model`) +
  optional processor/chat-template files; a bundle missing companions is
  reported, never silently downloaded.
- **Runtime routing**: only the bundled GGUF runtime is `bundled=true`.
  ONNX/TFLite/PyTorch runtimes are not integrated; the only non-local
  route is the user's own OpenAI-compatible server (`core/cloud/`,
  streaming SSE, Keystore-encrypted endpoint storage, host-only redaction
  in error messages).

Honesty rules enforced in code: sharded GGUFs and unsupported
architectures are classified DOWNLOADABLE_NOT_RUNNABLE (the local engine
loads a single GGUF file); SUPPORTED_LOCALLY requires llama/qwen2/qwen3.

## Downloads

### Foreground-service crash (root cause, fixed)

Downloading crashed the app instantly on Android 14+ devices. Cause: the
work-runtime library manifest declares `SystemForegroundService` **without**
`android:foregroundServiceType` (verified in the androidx source). With
`targetSdk 35`, `setForeground(DATA_SYNC)` therefore throws
`MissingForegroundServiceTypeException` inside the service — outside the
worker's try/catch — killing the process at download start. Fixes:
our manifest merges the service with `foregroundServiceType="dataSync"`;
`setForeground` failures (`SecurityException`, incl. background-start
restrictions) degrade to a non-foreground download instead of crashing;
`getForegroundInfo()` has a minimal-notification fallback; requests are
expedited (`RUN_AS_NON_EXPEDITED_WORK_REQUEST` fallback). Public downloads
are anonymous: no `Authorization` header is sent unless the user saved a
token, and 401/403 surface as "This model requires Hugging Face access".
Regression tests cover registry JSON round-trips, path sanitization, and
the gated-access wording (`DownloadRegressionTest`).


WorkManager `CoroutineWorker` (unique work per file, `CONNECTED` constraint,
exponential backoff). Bytes land in `<name>.gguf.part`; HTTP 206 resumes, 200
restarts, 416 finalizes when the part is already complete. On completion the
worker verifies the expected size and the `GGUF` magic, then renames into
place. State lives in a JSON registry (`filesDir/downloads_registry.json`,
atomic temp-file+rename writes) mirrored into a `StateFlow`; startup
reconciliation turns interrupted RUNNING/QUEUED records back into PAUSED with
their on-disk `.part` sizes. Storage is pre-checked before enqueue
(file × 1.10 headroom).

## Compatibility engine

```
peak = weights + kv + 384 MiB
weights = fileSize × 1.10
kv = (keyLen+valueLen) × kvHeads × 4B × layers × min(ctx, 2048)   [exact when metadata known]
     else 15% of weights                                          [pre-download fallback]
verdict: ≤55% RECOMMENDED · ≤80% RUNNABLE · ≤100% TIGHT · else TOO_LARGE
storageOk: freeStorage ≥ fileSize × 1.10
```

Post-download (Library), the same engine consumes the parsed GGUF header, so
verdicts sharpen once a model is installed. The downloaded file's recorded
quantization label comes from its filename (`QuantLabels`, longest-match).

## Chat context sizing

AUTO budgets ~20% of total RAM for the KV cache: `ctx = clamp(ram/5 ÷ kvBytesPerToken,
512, modelCtx)` rounded down to a multiple of 256 (full model context when the
model's own context is < 512). Explicit choices (512–4096) clamp to the model's
context. Over-long prompts are truncated head+tail (BOS/system region kept,
latest turns kept).

## Testing notes

- `tools/make_tiny_gguf.py` generates three tiny GGUF fixtures (llama/SPM/F32;
  qwen2/BPE/mixed legacy quants; llama/SPM/K-quants) and computes expected
  logits/generated tokens with a NumPy reference implementation. Healthy
  top1−top2 logit gaps: 0.230 / 0.030 / 0.317.
- The development sandbox ran the JVM tests with a standalone Kotlin compiler
  and a JUnit shim; in the repo they run as ordinary `./gradlew
  testDebugUnitTest` tests (JUnit 5 platform, real `org.json` on the test
  classpath).
- The sandbox has no route to huggingface.co, so live-API behavior was
  verified from captured real responses (via the page-fetch tool) rather than
  direct calls; CI has network access but the unit tests deliberately avoid
  live network calls.

## Known limitations

- CPU-only pure-Kotlin inference (correct, not fast); no JNI/native kernels.
- IQ-quants and Q2_K/Q3_K download fine but fail cleanly at load time with an
  unsupported-type error (engine validates tensor types).
- Partial UTF-8 sequences can render as U+FFFD mid-stream; final decoded text
  is correct.
- Chat history is in-memory only; one model loaded at a time.
- `release` build currently disables minification while the engine is tuned;
  `app/proguard-rules.pro` is ready for when it's enabled.
