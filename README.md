<p align="center">
  <picture>
    <source
      width="256px"
      media="(prefers-color-scheme: dark)"
      srcset="assets/revanced-headline/revanced-headline-vertical-dark.svg"
    >
    <img 
      width="256px"
      src="assets/revanced-headline/revanced-headline-vertical-light.svg"
    >
  </picture>
  <br>
  <a href="https://revanced.app/">
     <picture>
         <source height="24px" media="(prefers-color-scheme: dark)" srcset="assets/revanced-logo/revanced-logo.svg" />
         <img height="24px" src="assets/revanced-logo/revanced-logo.svg" />
     </picture>
   </a>&nbsp;&nbsp;&nbsp;
   <a href="https://github.com/ReVanced">
       <picture>
           <source height="24px" media="(prefers-color-scheme: dark)" srcset="https://i.ibb.co/dMMmCrW/Git-Hub-Mark.png" />
           <img height="24px" src="https://i.ibb.co/9wV3HGF/Git-Hub-Mark-Light.png" />
       </picture>
   </a>&nbsp;&nbsp;&nbsp;
   <a href="http://revanced.app/discord">
       <picture>
           <source height="24px" media="(prefers-color-scheme: dark)" srcset="https://user-images.githubusercontent.com/13122796/178032563-d4e084b7-244e-4358-af50-26bde6dd4996.png" />
           <img height="24px" src="https://user-images.githubusercontent.com/13122796/178032563-d4e084b7-244e-4358-af50-26bde6dd4996.png" />
       </picture>
   </a>&nbsp;&nbsp;&nbsp;
   <a href="https://reddit.com/r/revancedapp">
       <picture>
           <source height="24px" media="(prefers-color-scheme: dark)" srcset="https://user-images.githubusercontent.com/13122796/178032351-9d9d5619-8ef7-470a-9eec-2744ece54553.png" />
           <img height="24px" src="https://user-images.githubusercontent.com/13122796/178032351-9d9d5619-8ef7-470a-9eec-2744ece54553.png" />
       </picture>
   </a>&nbsp;&nbsp;&nbsp;
   <a href="https://t.me/app_revanced">
      <picture>
         <source height="24px" media="(prefers-color-scheme: dark)" srcset="https://user-images.githubusercontent.com/13122796/178032213-faf25ab8-0bc3-4a94-a730-b524c96df124.png" />
         <img height="24px" src="https://user-images.githubusercontent.com/13122796/178032213-faf25ab8-0bc3-4a94-a730-b524c96df124.png" />
      </picture>
   </a>&nbsp;&nbsp;&nbsp;
   <a href="https://x.com/revancedapp">
      <picture>
         <source media="(prefers-color-scheme: dark)" srcset="https://user-images.githubusercontent.com/93124920/270180600-7c1b38bf-889b-4d68-bd5e-b9d86f91421a.png">
         <img height="24px" src="https://user-images.githubusercontent.com/93124920/270108715-d80743fa-b330-4809-b1e6-79fbdc60d09c.png" />
      </picture>
   </a>&nbsp;&nbsp;&nbsp;
   <a href="https://www.youtube.com/@ReVanced">
      <picture>
         <source height="24px" media="(prefers-color-scheme: dark)" srcset="https://user-images.githubusercontent.com/13122796/178032714-c51c7492-0666-44ac-99c2-f003a695ab50.png" />
         <img height="24px" src="https://user-images.githubusercontent.com/13122796/178032714-c51c7492-0666-44ac-99c2-f003a695ab50.png" />
     </picture>
   </a>
   <br>
   <br>
   Continuing the legacy of Vanced
</p>

# 💻 ReVanced CLI

![GitHub Workflow Status (with event)](https://img.shields.io/github/actions/workflow/status/ReVanced/revanced-cli/release.yml)
![GPLv3 License](https://img.shields.io/badge/License-GPL%20v3-yellow.svg)

Command-line application to use ReVanced.

## ❓ About

ReVanced CLI is a command-line application that uses [ReVanced Patcher](https://github.com/revanced/revanced-patcher) to patch Android apps.

## 💪 Features

Some of the features ReVanced CLI provides are:

- 💉 **Patch apps**: Harness ReVanced Patcher to patch Android apps
- 💾 **Install and uninstall apps**: Install and uninstall Apps via ADB,
  using the Android package manager or by mounting using root permissions
- 📃 **List patches from patch bundles**: List available patches, compatible packages, and versions
- 💪 **Flexibility and functionality**: Apply any combination of patches to any version of Android apps

## 🔽 Download

You can download the most recent version of ReVanced CLI from
[here](https://github.com/ReVanced/revanced-cli/releases/latest).  
Learn how to use ReVanced CLI by following the [documentation](/docs).

## 📚 Everything else

### 📙 Contributing

Thank you for considering contributing to ReVanced CLI.
You can find the contribution guidelines [here](CONTRIBUTING.md).

### 🛠️ Building

To build a ReVanced CLI, you can follow the [documentation](/docs).

### 📃 Documentation

You can find the documentation of ReVanced CLI [here](/docs).

## 📜 License

ReVanced CLI is licensed under the GPLv3 license. Please see the [license file](LICENSE) for more information.
[tl;dr](https://www.tldrlegal.com/license/gnu-general-public-license-v3-gpl-3) you may copy, distribute and modify ReVanced CLI as long as you track changes/dates in source files.
Any modifications to ReVanced CLI must also be made available under the GPL, along with build & install instructions.

---

## ReVanced Edu Player

This repository also hosts **[`edu-player/`](edu-player/)** — a YouTube-only
educational Android player (lectures, JEE/NEET prep, tutorials) with an
NVIDIA **AI Decider** model manager, multilingual caption translation, AI
dubbing and an in-player study assistant.

- Source & docs: [`edu-player/README.md`](edu-player/README.md)
- Releases (APK): [`edu-player-v*` tags](../../releases)
- CI: `.github/workflows/edu-player.yml`

The ReVanced CLI in this repository remains the patching toolkit; the
management interface lives in
[brillaintpala/revanced-manager](https://github.com/brillaintpala/revanced-manager).

---

## YouTube ReVanced Edu (patched base)

This repository also builds **patched YouTube** using this CLI as the base,
with custom feature patches on top of the official ReVanced patches:

- Custom patches: [`edu-patches/`](edu-patches/) (GPLv3, template-based)
- Pipeline: `.github/workflows/revanced-youtube.yml` — builds the CLI, builds
  the official patches (from ReVanced's
  [GitLab mirror](https://gitlab.com/revanced/revanced-patches); the GitHub
  repo is DMCA-blocked), downloads the newest YouTube version the official
  patches support (currently **20.21.37**), patches, verifies the launcher
  label/signature, and uploads `youtube-revanced-edu.apk` as a workflow
  artifact (manual runs only — the patched APK is never published as a
  release, to avoid redistributing Google's APK).
- Verified in CI: `Educational branding succeeded`, launcher label
  `YouTube ReVanced Edu`, `apksigner` OK.

AI features (decider, caption translation, dubbing, assistant) live in
[`edu-player/`](edu-player/) — they need UI, network and ML runtimes that
cannot be injected into YouTube's obfuscated bytecode.
