# Security Policy

## Supported Versions

SwaraLab ships rolling releases from `main`. Security fixes land on `main` and in the next release bundle.

| Version | Supported |
| --- | --- |
| `main` / latest `0.1.x` release | Yes |
| Older `0.1.x` builds | Upgrade to latest |

## Reporting a Vulnerability

**Please do not open a public GitHub issue for security vulnerabilities.**

Report vulnerabilities privately through one of these channels:

1. **GitHub Private Vulnerability Reporting (preferred):** [Open a private security advisory](https://github.com/sriharshaduppalli/SwaraLab/security/advisories/new)
2. **Email:** `bysel.trader@gmail.com` with `[SwaraLab Security]` in the subject line

Include steps to reproduce, affected version or commit, and any proof-of-concept input (for example a crafted `.swaralab.zip` duet invite, media container, or manifest payload).

## Response Timeline

- **Initial acknowledgment:** within 72 hours
- **Triage and severity assessment:** within 7 days
- **Fix and coordinated disclosure:** as soon as a verified patch is merged and tagged

## Scope Highlights

SwaraLab is a local-first Android vocal studio with no backend user database or payment processing. High-priority security surfaces include:

- Duet/session archive import (`SessionInvitePack` path-traversal, zip-bomb, and reference checks)
- Untrusted audio/video container decoding and muxing (`engine:audio`, `engine:render`, native Oboe JNI bridge)
- Remote feed parsing and HTTPS transport (`docs/trending.json`, `docs/gurus.json`)
- Android `FileProvider` share boundaries and intent handling
- CI/CD workflows and supply-chain integrity (`.github/workflows/`)
