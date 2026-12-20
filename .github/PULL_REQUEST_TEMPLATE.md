## Summary

<!-- What changed and why? -->

## Verification

- [ ] `./gradlew checkHardcodedConfig` passes (no hardcoded paths, URLs, sample rates, or package IDs outside config files)
- [ ] `./gradlew test` passes across JVM and Android modules
- [ ] `./gradlew :app:lintDebug` passes with zero errors
- [ ] If `docs/trending.json` changed: every entry is pre-1966 Public Domain or explicit CC/CC0 with an HTTPS `sourcePage` (see `docs/trending-README.md`)
- [ ] If `docs/gurus.json` changed: every `enabled: true` teacher passed the verification checklist in `docs/gurus-README.md`
- [ ] No secrets, keystores, or machine-local paths are included
