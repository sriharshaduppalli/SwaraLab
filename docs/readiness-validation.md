# Reliability and readiness validation

This work excludes licensed-song acquisition. Implemented functionality is not
evidence of teaching effectiveness, physical-device compatibility, or a live
mentor/community service.

## Automated checks

Run from the repository root:

```powershell
.\gradlew.bat test :app:assembleDebug :engine:render:assembleDebugAndroidTest --console=plain
```

With an Android device or emulator connected:

```powershell
.\gradlew.bat :engine:render:connectedDebugAndroidTest --console=plain
```

The device tests encode actual AAC and lyric MP4 files, reopen their tracks,
check duration and target dimensions, enforce a byte cap, reject an audio-only
file as video, and exercise failure cleanup/retry. Unsupported video encoding is
a compatibility failure, not a passing video test. Inspect test reports under
`engine/render/build/reports/androidTests/connected/`.

CI runs the JVM suites and compiles the device test APK. It does not currently
execute connected tests. Regression reports are uploaded even when CI fails.

## Regressions covered in this change

- Sharing an existing MP4, WAV or stem package preserves its format and selected
  clip window. It is not silently replaced with a full-length audio export.
- Stop invalidates pending mix renders and media-player preparation, including
  dry preview, newer requests, navigation and background transitions.
- Trending loading is cancellable. Switching songs, entering Sing, losing focus
  or unplugging headphones cannot allow an old preview to restart.
- Original remote recordings play once at normal speed. Synth loops and guide
  arrangements are labeled as such; they are not original vocal performances.
- Line reports use recorded coverage and retain original lyric indices through
  sorting and punch offsets. Silence does not earn a positive score.
- Retaking a line saves the original first, preserves surrounding audio across
  repeated/zero-start punches, and does not duplicate commits after a failed save.
- Restore validates an entire staged archive before publishing sessions.
  Existing session IDs are skipped unchanged, including on retries. It does not
  merge an old session document into a newer local session.
- Guided practice snapshots its plan, resets step state, uses the correct
  Sa–Re–Ga–Ma–Pa intervals, and reports write failures before showing saved unlocks.
- Mentor contact buttons use their own channel. A valid empty feed clears
  removed listings; malformed feeds do not replace the cache.

## Physical-device exercise

Use the debug APK on the phones intended for the beta. Record device/model,
Android version, wired/Bluetooth/speaker route, app revision and observed result.

1. Import an owned/local track, sing, stop, keep, reopen and play it. Repeat with
   a long track and a call/audio-focus interruption. Check sync by listening.
2. In Mix & Save, tap Stop during loading, playback and a slider-triggered
   re-render. Sound must stop without a delayed restart. Repeat Dry/Mix and
   exported-file playback, then leave/background the screen.
3. Retake the first line and a middle line twice. Compare the mix before and
   after: untouched sections must remain, with no doubled vocals.
4. Export lyric videos for vertical, square and landscape targets, both a short
   clip and a full song. Check visible lyrics, colors, sound and A/V sync in a
   second video player. Share an MP4 larger than 15 MB and verify it remains MP4.
5. Backup real sessions, restore onto a separate installation, and open/play the
   restored songs. Restore again: existing songs must remain unchanged. Test a
   cancelled file picker, an invalid ZIP and a provider write failure.
6. In Trending, switch/cancel while loading, try an offline stream, unplug
   headphones and background the app. No cancelled preview should start later.
7. Complete guided levels, restart the app and check saved progress. Exercise
   the visible retry path if persistence fails.

These are verification scenarios, not claims that the devices have passed.

## Remaining work beyond these reliability fixes

- General song scores remain reference-free signal heuristics. They do not
  verify the intended melody, raga correctness, pronunciation or expression.
  Reference-aligned coaching needs an explicit reference melody, alignment and
  comparison against teacher ratings before efficacy claims.
- The curriculum provides practice milestones, not proficiency certification.
  Calibrate thresholds and lesson progression with teachers and beta singers.
- Mentor templates remain disabled until real teachers and actual contact
  details are supplied. Contact links are not booking availability, payment,
  attendance or cancellation management.
- A social discovery/community service needs a backend, identity and privacy
  design, reporting/moderation, and real participants. Local duet invite packs
  are not equivalent to Smule's network. No such service is provisioned here.
- Camera video retains source framing. Camera exports with a requested clip
  window now explain that trimming is unsupported instead of muxing mismatched
  timelines. Lyric video supports the chosen clip window and target shape.
- Flexible-YUV-only AVC encoders are not supported by the packed-buffer lyric
  path. A Surface/Image-plane implementation is a further compatibility option.
- Backup contains sessions and their media, not app preferences or Gym history.
  Restore collisions skip the entire session; importing a second copy with
  remapped IDs is not implemented.
- Gym save retries and AAC conversion scheduling remain process-local. Do not
  describe pending writes/jobs as durable through process termination.
- Measure latency, crash/ANR rate, export success and singer retention in a beta
  before claiming production parity. No analytics backend or automatic upload
  of recordings was added by this change.
