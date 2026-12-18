# YouTube ReVanced Edu — custom patches

Custom [ReVanced](https://revanced.app) patches that are applied **on top of the
official ReVanced patches** to produce a patched YouTube APK with educational
branding. Built with the official [patches template](https://github.com/ReVanced/revanced-patches-template)
structure and the ReVanced patcher.

> The official `ReVanced/revanced-patches` repository is currently DMCA-blocked
> on GitHub; ReVanced publishes its mirror at
> <https://gitlab.com/revanced/revanced-patches>. The CI pipeline builds the
> official patches from that mirror — this repository does not vendor them.

## Included patches

| Patch | Type | What it does |
| --- | --- | --- |
| **Educational branding** | resource | Renames the patched app to **“YouTube ReVanced Edu”** (manifest label and/or the referenced string resource), so educational builds are recognizable on a device. Verified in CI by asserting the launcher label in `aapt2 dump badging`. |

## Pipeline

`.github/workflows/revanced-youtube.yml` (manual `workflow_dispatch`, or
automatic when the workflow file itself changes):

1. Builds this repository's ReVanced CLI (`./gradlew shadowJar`).
2. Builds this bundle (`edu-patches/gradlew build` → `.rvp`).
3. Clones and builds the **official patches** from ReVanced's GitLab mirror.
4. Determines the newest YouTube version the official patches declare, then
   downloads that exact YouTube APK (`apkeep`, APKPure API, with a direct-CDN
   fallback).
5. Patches with **this repository's CLI**:
   `patch -p official.rvp -b -p edu.rvp -b -f -o youtube-revanced-edu.apk youtube.apk`
6. Verifies: badging, **label assertion**, signature (`apksigner`), and uploads
   `youtube-revanced-edu.apk` as a workflow artifact.

Notes:

- The patched APK is an **artifact of a manual run, never a published release**,
  to avoid redistributing Google's APK.
- APKPure is a third-party mirror (the `apkeep` tool requires explicitly
  acknowledging its risks). Prefer obtaining the YouTube APK yourself and
  adjusting the download step if that is a concern.
- Feature patches (AI assistant, captions translation, dubbing, the decider)
  live in the standalone `edu-player` app — they need UI, network and ML
  runtimes that cannot be injected into YouTube's obfuscated bytecode.

## Building locally

```sh
export GITHUB_ACTOR=<your-github-username>
export GITHUB_TOKEN=<token with read:packages>
cd edu-patches && ./gradlew build
# → patches/build/libs/*.rvp
```

Apply with this repository's CLI:

```sh
java -jar revanced-cli-all.jar patch \
  -p official.rvp -b -p edu.rvp -b \
  -o youtube-revanced-edu.apk youtube.apk
```

## License

GPL-3.0 (see [LICENSE](LICENSE)). Based on ReVanced's patches template;
attribution preserved.
