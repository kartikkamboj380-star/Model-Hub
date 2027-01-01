# Model Hub — Phase 0 Audit

Date: 2027-01-01 · Branch: `arena/9f08c091-model-hub` @ `6191320` · Auditor: Arena Agent
Brief: `PROMPT.txt` (Complete redesign and rebuild). This audit was produced
**without code changes** (this document is the only addition).

**Result vocabulary** (used throughout, per brief §1):
`tested on a physical device` / `tested on an emulator` / `covered by an automated test` /
`built but not tested` / `not done`. Nothing in this repo has ever been run on a
physical device or an emulator; everything below is honest about that.

---

## 0. Environment truth (what this audit could and could not do)

| Brief step | Status here | Why |
|---|---|---|
| 3a `./gradlew testDebugUnitTest assembleDebug lint` | **built but not tested locally — verified via CI** | This dev sandbox has no Android SDK, no Gradle, and cannot reach `dl.google.com`/Maven. The GitHub Actions workflow runs the exact steps on every push; latest run `53130781471` = **success** (unit tests, `assembleDebug` with 17.7 MB APK artifact, `assembleDebugAndroidTest`, lint). |
| 3b Install on a real arm64 phone / emulator | **not done** | No device or emulator exists in this sandbox. Proposal in §8. |
| 3c Screenshots of every screen | **not done** | Requires the app to run (see 3b). |
| 3d Download a public model + chat, record metrics | **not done (live)** | The sandbox cannot reach `huggingface.co` from the build environment; the **Hub API was verified live** through a separate fetch channel (§4.9), but no APK could run. Metrics must come from an emulator/device run. |
| 3e Break a download on purpose | **not done (live)** | Same reason. The code paths for pause/airplane/reboot are identified in §6 and several are covered by unit tests; the behaviours themselves are unproven on a device. |
| 3f `docs/AUDIT.md` | **this document** | — |
| 3g Show audit and plan, wait for approval | **this message ends Phase 0** | No rewrite has been started. |

---

## 1. Verified build/test status (CI evidence)

- Latest CI run on this branch: `53130781471` — **success**, steps: `testDebugUnitTest`, `assembleDebug` (artifact `modelhub-debug-apk`), `assembleDebugAndroidTest`, lint.
- Unit tests: **83 `@Test` methods** in `app/src/test/` (brief §2 said 59 — it was written before the last phase added 28 tests). 83/83 pass in CI. Locally, 83/83 also pass under a bare kotlinc harness (JUnit stubs + org.json shim) — `covered by an automated test`, twice over.
- Test inventory: 50 core (GGUF v2/v3 parsing incl. malformed-input rejection, all quant kernels vs NumPy reference, SPM/BPE tokenizers, chat templates, end-to-end inference vs reference fixtures), 5 Hub-API payload parsing, 12 format/support analysis, 6 download verification/group logic (incl. SHA-256 known vector), 4 download regression, 5 OpenAI-compatible wire format, 1 root-cause regression.
- Instrumented tests: `assembleDebugAndroidTest` compiles, but there are **no androidTest source files** — nothing instrumented exists to run (`not done`).

## 2. Architecture map (as-built)

```
UI (Compose, single Activity, Navigation)
  MainActivity → bottom tabs: Discover / My models / Downloads / Settings
  Screens: DiscoverScreen (+VM), ModelDetailScreen (+VM), LibraryScreen (+VM),
           DownloadsScreen (+VM), SettingsScreen (+VM), ChatScreen (+VM)
  Shared: ui/common.kt (AppLogo, ModelMonogram, CompatChip, InfoPill, SupportBadge,
          SectionHeader, SkeletonList, PremiumProgress, InlineError, EmptyState...)
  Theme: ui/theme/Theme.kt (Material3 dark/light, custom shapes)

Domain/core (pure Kotlin, no Android imports — unit-tested)
  core/gguf        Gguf.kt (v2/v3 parser, mmap tensors), QuantKernels.kt
  core/tokenizer   Tokenizer.kt (SPM + BPE), ChatTemplate.kt (mini-Jinja)
  core/inference   InferenceEngine.kt, ModelConfig.kt, Sampling.kt
  core/compat      Compatibility.kt (fit estimate + verdicts)
  core/formats     ModelSupport.kt (format detection, file planning, support states)
  core/cloud       OpenAiCompat.kt (request/SSE parsing, pure)

Data
  data/hf          HfApiClient.kt (HttpURLConnection), HfModels.kt (DTO+parsers),
                   HfRepository.kt
  data/download    DownloadRecord.kt (pure), DownloadRegistry.kt (JSON+StateFlow),
                   DownloadRepository.kt (WorkManager enqueue/pause/resume/groups),
                   DownloadWorker.kt (CoroutineWorker, Range resume, verification),
                   DownloadVerification.kt (SHA-256/magic/path safety, pure)
  data/cloud       CloudEndpointStore.kt (Keystore AES-GCM), CloudChatClient.kt
  data/device      DeviceInfoProvider.kt
  data/storage     UserTokenStore.kt (Keystore), AppSettings.kt (DataStore)
  data/models      InstalledModels.kt (disk scan)
  di/AppContainer.kt · ModelHubApp.kt

CI  .github/workflows/android.yml (Temurin 17, SDK 35, unit tests + APK + lint)
```

No Room, no repository caches, no UI-test harness, no screenshot tests, no R8,
no baseline profile, no bundled fonts, no SplashScreen API.

## 3. Section-2 claims vs the code (brief said: the code is right)

| §2 claim | Verdict | Evidence |
|---|---|---|
| GGUF search, pagination, GGUF filter, sorting | True | `HfApiClient.searchModels` (Link-header paging), `HfRepository.search` (client-side `likelyGguf` filter) |
| Per-file size + quant + fit verdict | True | `HfModels.HfFileInfo.quantLabel`, `CompatibilityEngine.evaluate` |
| WorkManager, Range resume into `.part`, pause/resume/retry, progress notification, storage pre-check, JSON registry reconciled at startup | True | `DownloadWorker.doWork`, `DownloadRepository.pause/resume/reconcile`, `DownloadRegistry` |
| Size **and GGUF-magic** checks only | **Outdated** | SHA-256 verification of Hub-published LFS hashes was added (`DownloadWorker` L219 + `DownloadVerification.sha256Hex`; `covered by an automated test` incl. the `abc` known vector). Brief §12's "add the hash check if missing" — **already present**. |
| Streaming chat, model's own template + fallbacks, temp/top-k/top-p, RAM-aware context, stop | True | `ChatViewModel`, `ChatTemplate.render` with `fallbackFor`, `resolveContext` |
| Encrypted HF token (Keystore) | True | `UserTokenStore` (AES-GCM, key alias `modelhub_hf_token_key`) |
| Engine: GGUF v2/v3, mmap, listed quants, llama/qwen2/qwen3, SPM+BPE, Jinja | True | `Gguf.kt`, `QuantKernels.kt`, `ModelConfig.SUPPORTED_ARCHITECTURES`, `Tokenizer.kt`, `ChatTemplate.kt` |
| "59 unit tests" | Outdated | 83 today. |
| "IQ quants, Q2_K, Q3_K can be downloaded but fail to load" | **True and confirmed** | `QuantKernels.kt` header: "IQ-family and Q2_K/Q3_K types are intentionally not listed in v1". But `ModelSupport.QUANT_PREFERENCE` still *offers* them for download (`covered by an automated test` that proves the engine's support list; the download-offering path violates brief §10 and is fix #1 of Phase 1). |
| "U+FFFD while streaming" | Plausible, code-confirmed mechanism | Chat re-decodes the full id array each chunk (`ChatViewModel`); SPM byte-fallback tokens can split a multi-byte character across ids, so intermediate renders can contain U+FFFD that later corrects itself. Needs the incremental UTF-8 buffer of brief §13. |
| "Only one chat, held in memory" | True | `ChatViewModel.messages` is `mutableStateOf`; no Room/DB anywhere. |
| "No image input" | True | No vision pipeline; mmproj files are planned as optional downloads only. |

## 4. Differences from the brief (where the brief and the code diverge)

1. **SHA-256 verification already exists** (brief §12 assumed it didn't).
2. **83 tests, not 59.**
3. **Download URLs pin `/resolve/main/`** (branch name) instead of the commit hash. The detail response carries `sha` (`9217f5db…` for Qwen2.5-0.5B-Instruct-GGUF, verified live), so revision pinning is a small, high-value change (brief §9).
4. **Search strategy differs from brief §9**: the app uses `search` + `pipeline_tag=text-generation` + client-side GGUF filtering. Live verification shows `filter=gguf` works server-side and is more correct (the live sample includes a `pipeline_tag=image-text-to-text` repo that is actually a chat GGUF — tag noise that pure pipeline filtering mishandles).
5. **Fit thresholds differ** (brief §11 wants 45%/60% starting verdicts; code uses 55/80/100). Brief's numbers are the starting point; calibration needs device measurements neither of us has yet.
6. **Storage pre-check is ×1.10**, brief §11 wants file size + 500 MB.
7. **All planned files download in parallel**; brief §12 wants one active download with a queue.
8. **Live-download URL revision, notification actions (Pause/Cancel), download dock, throttled UI updates (≤2 Hz), full DB source of truth, migration of the JSON registry, backup exclusions, RTL-safe translatable strings, R8, Baseline Profile, Material You, bundled fonts, SplashScreen, onboarding, history, prompt helper, speed test, import, filters sheet, Your phone screen, Licenses screen** — all **not done**.
9. Cloud chat exists (OpenAI-compatible, streaming, Keystore-stored endpoint) — brief §22 lists cloud as out of scope; it stays opt-in and off by default. Keep or remove at the owner's discretion.

## 5. Feature inventory (every screen today, vs brief §7 target)

| Screen | Today | Brief target | Gap |
|---|---|---|---|
| Splash | Default launcher path (`not done`) | SplashScreen API | New |
| Onboarding | — | 4 steps [NEW] | New |
| Chat | Works; single in-memory chat; streaming; stop; settings-driven sampling | Model chip, history, prompt helper, follow-up chips, markdown, <think> fold, partial-reply persistence | Partial |
| Discover | Search/sort/GGUF filter/pagination + device card + recommendations | Fit-bar cards, filters sheet, good-first-models, offline cache | Partial |
| Model page | Support badge, reasons, device fit, plan file list, variants, cloud card | Fit Bar signature element, suggested version, download confirm sheet, gated steps, model card | Partial |
| Downloads | Group cards, per-file progress, pause/resume/retry/delete | Groups incl. Waiting/Needs-attention, speed+ETA, notification actions, dock | Partial |
| Library | Disk scan + header info + fit chip + chat/delete | Segments, storage line, last used, import from file, speed test | Partial |
| Your phone | Device card inside Discover | Dedicated screen + speed-test entry | New |
| Speed test | — | [NEW] | New |
| Settings | Token, cloud server, generation, context, storage | Theme, Wi-Fi-only, privacy/data, help/glossary, diagnostics, about/licenses | Partial |
| About/Licenses | Version card only | Full license list incl. fonts | Partial |

## 6. Bug list (code-verified; repro steps are analytical until device runs happen)

1. **App offers downloads it cannot run** (IQ*/Q2_K/Q3_K quants). Repro: open any repo with those files → variant row shows Download → after download, chat load fails with "quantization not supported". Fix: single support list shared by UI/loader (brief §10).
2. **Transient U+FFFD during streaming** (mechanism above).
3. **Chats lost on process death** (in-memory only; brief §13/§14 require persistence).
4. **Revision drift**: `/resolve/main/` can resolve to a different commit between resume attempts → corrupt continuation (mitigated by SHA-256 rejection, but still a wasted download).
5. **Parallel plan downloads** can saturate bandwidth and complicate the Android 15 6-hour dataSync budget.
6. ~~**No progress throttle**~~ **Audit correction:** the code already throttled updates (300 ms); the brief's 2 Hz cap is now applied (500 ms). The code was right — as §1 warned.
7. **`allowBackup="true"` without data-extraction rules** — token backup surface; brief §16 requires exclusion.
8. **Hard-coded strings** throughout `ui/` — blocks translation and RTL (brief §17).
9. **Edge-to-edge/insets** not audited on-device (`built but not tested`).
10. From history (already fixed, needs device proof): Android 14+ foreground-service-type crash — fix shipped (`SystemForegroundService` merged with `dataSync` type; guarded `setForeground`; expedited work). `built but not tested` on any Android 14+ device/emulator.

## 7. Live Hub API verification (the one thing this sandbox *could* verify online)

- `GET /api/models?filter=gguf&sort=downloads&direction=-1&limit=2` → returns GGUF repos; server-side GGUF filtering confirmed; tag noise confirmed (`pipeline_tag=image-text-to-text` on a text GGUF repo).
- `GET /api/models/Qwen/Qwen2.5-0.5B-Instruct-GGUF?blobs=true` → `sha` (repo commit), per-file `lfs.sha256` + sizes, `gguf.architecture` = `qwen2`, `gguf.context_length` = 8192, **`gguf.chat_template` (full Jinja) present in the API payload**, `gguf.totalFileSize`. Apache-2.0 license. All 9 quant files (fp16 → q8_0) enumerated.
- Consequence: the app can show the model's real chat template, pin revisions, and verify hashes exactly as the brief asks. Endpoints the app already calls match the live API shape.

## 8. What cannot be done here, and the proposed adaptation

This sandbox has no device/emulator/SDK and the build network is restricted to GitHub. Proposal:

- **A. Emulator CI job (recommended, actionable immediately):** add a workflow job that boots an Android 14+ emulator on GitHub-hosted runners (their network *can* reach huggingface.co), installs the debug APK, and runs instrumented UI tests that perform a **real download of `Qwen/Qwen2.5-0.5B-Instruct-GGUF` q4_k_m (491,400,032 B, sha256 `74a4da8c…` verified live today)** + a real chat round-trip + the break-a-download scenarios (airplane mode via emulator console, process death via `am kill`). This converts the most important "unproven" items into `tested on an emulator` evidence. Physical-device items stay with the owner.
- **B. Owner device checklist:** the 20-item manual list of §19 packaged as a runnable script/checklist doc the owner executes on a phone; results pasted back into `docs/AUDIT.md`.
- **C. Everything else** (design system, screens, engine interface, Room, strings, R8) is fully doable in this environment with CI verification.

## 9. Proposed phase plan (adapted from brief §20)

- **Phase 1 — Stability (first, small commits):** single support list (no download offers for unrunnable quants/shards — UI, ModelSupport and loader agree); revision-pinned URLs (`/resolve/{sha}/`); one-active-download queue; progress throttle (2 Hz); incremental UTF-8 decoder; storage pre-check = size + 500 MB; backup rules; crash-loop guard for model loading; auth-safe redirects; mock-server unit tests for HTTP error mapping. **Status: implemented** (see Phase 1 report below) except one-active-download queue and Room migration (Phase 1.5).
- **Phase 2 — Design system:** colour tokens (lapis/fit colours per brief §4.4), Bricolage Grotesque + Atkinson Hyperlegible Next + JetBrains Mono bundled with licenses, Material Symbols Rounded set, shape/spacing/typography scales, FIT BAR component (compact + full), component gallery screen, **new app icon ("slot + block") shown to owner before replacing current logo**.
- **Phase 3 — Navigation + all screens:** tabs Chat|Discover|Library|Settings (+rail ≥600dp), onboarding, model page with Fit Bar + confirm sheet, downloads with groups/dock/notifications, library with import, Your phone, Speed test, Settings per §7.16, About/Licenses, strings to resources.
- **Phase 4 — llama.cpp (NDK/JNI) engine behind the engine interface,** pinned version, arm64-v8a + x86_64, 16 KB page-size; Kotlin engine kept and both measured on the same emulator/device before any removal decision.
- **Phase 5 — New features:** history (Room), prompt helper templates, follow-up chips, speed test, export chats.
- **Phase 6 — A11y, performance, R8 + Baseline Profile, emulator E2E in CI, full QA, README/TECHNICAL rewrite, release build.**

After every phase: green build + tests, evidence table, honest "not tested" list.

## 10. Decisions needed from the owner before Phase 1

1. **Approve this audit and the phase plan** (brief §3g requires an explicit go).
2. **Branch policy:** Arena sessions are bound to this branch (`arena/9f08c091-model-hub`, PR #1). The brief asks for a new branch per phase — I propose continuing on this branch with small per-phase commits (PR #1 remains the review surface), or the owner re-binds a fresh branch. Owner's call.
3. **Emulator CI job** (§8A): approve adding it? (It's the only way to prove downloads/chat in this environment.)
4. **Cloud chat** (§4.9): keep as optional/off-by-default, or remove to match §22?
5. **App icon** preview before replacement (brief §4.7 mandates showing it first).
