# Trending manifest — how to add songs

The Trending tab in SwaraLab lists **only open-license, sing-ready songs**.
This manifest (`docs/trending.json`) is fetched by the app from
`https://raw.githubusercontent.com/sriharshaduppalli/SwaraLab/main/docs/trending.json`,
so new songs appear for every user without an app update.

## What may be listed (rights checklist)

Every entry must pass ALL of these before it is committed:

1. **Public domain** — under the Indian Copyright Act, compositions and sound
   recordings enter the public domain 60 years after publication. Conservative
   rule for this manifest: only recordings **published in or before 1966**
   (we prefer the pre-1950 78rpm era, e.g. the Internet Archive
   [78rpm community collection](https://archive.org/details/georgeblood),
   which verifies provenance).
   *or* **Creative Commons** — CC-BY / CC-BY-SA / CC0 with the exact license
   named in the `license` field.
2. **Verifiable source** — `sourcePage` must link to the public page where the
   recording and its rights status can be checked (e.g. the archive.org item
   page).
3. **No commercial catalog music** — current film songs, streaming-era
   recordings, label-registered works: never.
4. **Attribution** — CC entries must name the artist and license; the app
   shows the `license` string on every row.

## Song entry format

```json
{
  "id": "saigal-jab-hi-jag-hua-1939",
  "title": "Jab Hi Jag Hua",
  "artist": "K. L. Saigal",
  "language": "Hindi",
  "year": 1939,
  "license": "Public Domain (recording published 1939)",
  "audioUrl": "https://archive.org/download/<item>/<file>.mp3",
  "sourcePage": "https://archive.org/details/<item>",
  "lyricsLrcUrl": "https://raw.githubusercontent.com/sriharshaduppalli/SwaraLab/main/docs/lyrics/<id>.lrc",
  "blurb": "Optional one-line note shown nowhere yet; keep empty."
}
```

- `id` — unique, lowercase, hyphenated. Reusing a bundled loop id is ignored
  by the app (the on-device version wins).
- `audioUrl` — direct file URL (MP3/OGG/M4A all work; the app transcodes to a
  48 kHz WAV when the singer taps Sing). Omit it for on-device synthesized
  loops that already exist in `TrendingLoops`.
- `lyricsLrcUrl` — optional timed lyrics (LRC, `[mm:ss.xx] line` format) for
  pre-1966 public-domain compositions. Word-paint on the stage follows these.
- `raga` / `tempoBpm` / `keyName` — only meaningful for synthesized loops;
  remote recordings may leave defaults.

## How the app behaves

- The Trending tab fetches this manifest when opened (5s timeout), caches the
  last good copy, and falls back to the bundled SwaraLab-original loops when
  offline.
- Entries with an `audioUrl` stream on demand with a progress bar, are
  transcoded to the studio's 48 kHz backing format, and open the Sing stage
  with rights pre-cleared.
- Language filter chips (Hindi, Telugu, Tamil, Kannada, Malayalam, Bengali,
  Marathi, Punjabi, …) are built from the `language` values present here plus
  the bundled catalog.
