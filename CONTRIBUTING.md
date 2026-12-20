# Contributing to SwaraLab

SwaraLab is an open-source (Apache-2.0), local-first Android studio for singers.

## Toolchain & Centralized Configuration

All toolchain pins and shared constants live in single-source-of-truth files:

| Setting | Source of truth |
| --- | --- |
| JDK version (`17`) | `.java-version` |
| Gradle version | `gradle/wrapper/gradle-wrapper.properties` |
| SDK levels, NDK, CMake, libraries, bundles | `gradle/libs.versions.toml` |
| Shared module build & lint settings | `build.gradle.kts` |
| Release `versionCode` / `versionName` | `version.properties` |
| Feed URLs, support email, share targets, audio/video/network specs | `core/domain/src/main/kotlin/com/swaralab/domain/config/` |
| Storage directories and filenames | `core/domain/src/main/kotlin/com/swaralab/domain/layout/` |

Do **not** hardcode user paths, feed URLs, sample rates (`48000`), `"swaralab/"` paths, or third-party app package names in feature or engine code. `./gradlew checkHardcodedConfig` enforces this automatically.

## Local Verification

Run the same checks CI enforces before opening a pull request:

```bash
./gradlew checkHardcodedConfig test :app:lintDebug :app:assembleDebug :app:assembleRelease
```

On Windows PowerShell or Command Prompt, use `.\gradlew.bat`.

## Live Manifests (`docs/trending.json` and `docs/gurus.json`)

Installed apps fetch `docs/trending.json` and `docs/gurus.json` directly from `main`:

- **Trending songs (`docs/trending.json`):** Only pre-1966 Public Domain recordings or explicit Creative Commons (`CC0`, `CC-BY`, `CC-BY-SA`) works with an HTTPS `sourcePage`. Commercial catalog or scraped social-media recordings are strictly prohibited. See [`docs/trending-README.md`](docs/trending-README.md).
- **Teachers (`docs/gurus.json`):** Only verified independent teachers who have completed the checklist in [`docs/gurus-README.md`](docs/gurus-README.md). Keep template entries `"enabled": false`.

`PublishedFeedsValidationTest` runs in CI to validate both manifests on every pull request.

## Releases

1. Local `bundleRelease` builds bump `version.properties`; CI reads `version.properties` as committed.
2. Cutting and pushing a tag `v<versionName>` (matching `versionName` in `version.properties`) triggers `.github/workflows/release.yml`, which runs verification gates, signs the `.aab` when `SWARALAB_KEYSTORE_*` secrets are configured, generates `SHA256SUMS.txt` and SLSA build provenance attestations, and creates a draft GitHub Release.
