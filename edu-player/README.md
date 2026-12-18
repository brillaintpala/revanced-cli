# ReVanced Edu Player

A **YouTube-only educational player** for Android, built inside the ReVanced CLI
repository and designed around the ReVanced ecosystem:

- **Educational focus** — lectures, JEE/NEET preparation, tutorials, academic
  explanations and multilingual learning. An **AI content gate** classifies each
  video when you press play.
- **YouTube-only interface** — search, suggestions, results, playback, related
  discovery, search/watch history and local playlists. No third-party feeds,
  no web browser, no ads from other sources.
- **NVIDIA AI integration** — an **AI Decider** model manager, multilingual
  caption translation, AI video dubbing and an in-player study assistant.
- **ReVanced components** — this repository is the ReVanced CLI (patching
  toolkit) it is developed alongside; the management UI lives in
  [brillaintpala/revanced-manager](https://github.com/brillaintpala/revanced-manager).
  Upstream ReVanced licensing and attribution are preserved (see `/LICENSE`).

> This is a standalone player application, not a patched YouTube APK. It uses
> YouTube's public web (InnerTube) endpoints — the same surface the official
> web client uses — for search and playback metadata. This is the closest
> legitimate alternative to patching the closed-source YouTube app, which
> cannot be built or tested outside a device + official APK.

---

## Features

| Area | What works |
|---|---|
| Search | InnerTube search with suggestions, thumbnails, channels, durations, history |
| Playback | Media3/ExoPlayer, resolution + speed control, background-ish playback while navigating the app |
| AI gate | On **play**, the Decider classifies the video (educational / not) with block / inform / off modes |
| Captions | Original + translated lines simultaneously, font size, position, colors, background opacity, track selection |
| Translation | 13 languages (EN, ML, HI, TA, TE, KN, BN, AR, FR, DE, ES, JA, KO), batched requests, disk cache, SRT export |
| Dubbing | Pipeline: transcript → translate → NVIDIA TTS → cached segments → position-synced playback, graceful per-segment degradation |
| AI Tutor | Summarize, revision notes, formulas, flashcards, practice questions, explain segment, chapter notes — from the transcript only |
| AI Decider | Dynamic model listing, capability classification, latency/size ranking, availability probing, 24 h auto + manual refresh, deprecation detection |
| Rate limit | Centralized request manager: 30 RPM hard cap (27 effective), priority queue, dedup, 429 + backoff, live RPM meter |
| Library | Watch history, search history, local playlists |
| Downloads | Saved `.srt` subtitle files, cached dubbing segments, share/delete |

---

## Building

### Locally (requires JDK 17 + Android SDK)

```bash
cd edu-player
./gradlew assembleDebug        # debug APK
./gradlew testDebugUnitTest    # JVM unit tests
./gradlew assembleRelease      # release APK (signed if EDU_PLAYER_KEYSTORE* env set)
```

APKs land in `app/build/outputs/apk/{debug,release}/`.

### CI (GitHub Actions)

The workflow `.github/workflows/edu-player.yml` builds and tests on every push
touching `edu-player/`, uploads the APK as an artifact, and — for tags named
`edu-player-v*` — publishes a GitHub Release with the APK:

```bash
git tag edu-player-v1.0.0
git push origin edu-player-v1.0.0
```

Release builds are signed with an **ephemeral CI-generated keystore** unless you
configure these repository secrets (never commit keystores or keys):

| Secret | Meaning |
|---|---|
| `EDU_PLAYER_KEYSTORE` | (env, CI-only) path — generated per run by default |
| *(optional)* base64 keystore + passwords | wire into the workflow yourself for a stable key |

---

## API configuration (NVIDIA)

1. Create a free API key at [build.nvidia.com](https://build.nvidia.com).
2. Open **AI Settings** in the app → paste the key → **Save**.
   The key is stored in **EncryptedSharedPreferences** on-device; it is never
   hardcoded in source, CI, or the repository.
3. Press **Refresh models**. The Decider:
   - fetches `GET {baseUrl}/models`,
   - classifies models per task (translation / captioning / text / speech / gate),
   - probes availability (a model that 404s is marked *unavailable* and replaced),
   - selects per task: **availability → lowest latency → smallest suitable
     model (with a quality floor) → stable tiebreak**,
   - caches the working configuration for **24 hours** (auto-refresh) and
     re-fetches on demand via the button.
4. The default base URL is `https://integrate.api.nvidia.com/v1`
   (OpenAI-compatible). Override it in AI Settings if NVIDIA changes the
   endpoint or you use a proxy.

**Rate limit:** all AI calls go through one request manager capped at
**30 requests/minute** (27 with a safety margin), with a priority queue
(user-initiated first), duplicate-request coalescing, exponential backoff and
`Retry-After` handling. The live meter and error log are in AI Settings.

**Dubbing/TTS honesty:** chat models do not provide text-to-speech. Dubbing
requires a model the Decider classifies as *speech* serving the
`/audio/speech` endpoint. If none exists, the panel reports it clearly and you
can keep translated captions instead — no fake audio is ever produced.

---

## Unit tests

JVM tests (run in CI) cover the core contracts:

- `RequestManagerTest` — RPM window cap, dedup, priority ordering, retry/backoff,
  429 handling, cancellation, raw HTTP plumbing (MockWebServer).
- `AiDeciderTest` — capability inference, parameter-size parsing, ranking
  priority (availability → latency → size floor), JSON cache round-trip,
  deprecation memory.
- `CaptionTranslatorTest` — batch limits, numbered-line parsing, timestamps.
- `SrtExporterTest` — SRT format, round-trip, sanitisation.

---

## Architecture

```
edu-player/
├── app/src/main/kotlin/app/revanced/eduplayer/
│   ├── data/        Settings (encrypted key), history, playlists
│   ├── net/         RequestManager (RPM-30), shared JSON body helper
│   ├── youtube/     InnerTube client: search, player, captions
│   ├── ai/          AiDecider, CaptionTranslator, DubbingPipeline,
│   │                ContentGate, EducationalAssistant
│   ├── captions/    SRT export/import
│   ├── player/      PlayerViewModel (playback + gate flow)
│   └── ui/          Compose screens: Home, Search, Player, Library,
│                    Downloads, AI Settings (Material 3, dark)
└── app/src/test/    JVM unit tests
```

## Playback status (honest)

- Stream extraction uses a **player-client fallback chain**
  (ANDROID → IOS → TV-embed → WEB) with muxed/adaptive classification, plus
  `visitorData` from search replayed on `/player` — this fixes the original
  "no playable streams" bug (WEB returns `signatureCipher`-gated URLs that
  cannot be played without a JS engine).
- CI proves search, captions and stream-URL structure end-to-end, but
  GitHub's datacenter IP is **bot-checked by YouTube on `/player`**
  (`LOGIN_REQUIRED — sign in to confirm you're not a bot`); the live-player
  test then **skips** with that reason instead of failing. On a phone with a
  residential IP the player clients respond normally — confirm on device.
- The patched-YouTube alternative with ReVanced as the base is built by
  `.github/workflows/revanced-youtube.yml` (see the repository root README).

## Known limitations (honest list)

- YouTube changes its internal endpoints frequently; search/playback may need
  extractor updates — errors surface as messages, never silent failures.
- Background playback works while the app process is alive; a media-session
  notification service is not yet wired up.
- Live API behaviour (NVIDIA endpoints, YouTube responses) is exercised on the
  user's device with a real API key; CI validates compilation, logic and
  request-manager contracts via unit tests.
- The content gate needs an API key; without one it fails open (plays) with a
  notice, so playback is never bricked by missing credentials.

## Attribution

- [ReVanced](https://github.com/ReVanced) — CLI, library and ecosystem
  (GPLv3, see `/LICENSE`).
- [ReVanced Manager (brillaintpala fork)](https://github.com/brillaintpala/revanced-manager)
  — management interface, inspected as the companion repository.
- YouTube is a trademark of Google LLC; this project is not affiliated with
  Google or NVIDIA.
