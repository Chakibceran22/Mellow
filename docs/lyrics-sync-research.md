# Mellow: lyrics that follow the singer, and the lyrics button

Researched on 5 December 2026. Nothing was edited, built or run for this document. The
app's code was read as it stood that day. Outside sources were read the same day; library
sources (Media3 1.8.0, Compose 1.10.4, the icon library) were downloaded as source jars
into a scratch folder, read, and deleted.

Numbers in square brackets point to section 8, where each source is listed with its URL
next to the claim it supports. Anything that could not be checked is marked "unverified".
Figures in milliseconds that come from reasoning and not from a measurement on the phone
are marked "estimate".

This follows `docs/lyrics-research.md`, which the first lyrics feature was built on. It
does not repeat it.

## 1. Short answer

Timing

1. The light arrives late today, and the cause is in the lyrics view, not in the player.
   A line starts to change colour only when its time has passed, the position is looked
   at every 60 ms, and the colour then moves on a spring that needs about 170 ms to get
   90% of the way. Added up, a line is half lit about 140 ms after its time and fully lit
   about 230 ms after it (estimate, section 2.1). A sung word lasts about 200 to 350 ms,
   so the line finishes lighting when its first word is over. That is the "it glows when
   the words are done" the owner describes.
2. What the owner wants, words lighting one after another as they are sung, is what
   Apple Music does on songs that have the data ("real-time, beat-by-beat lyrics") [A2].
   Spotify does not: every source found describes it as line by line [S1][S3][S4]. What
   Spotify does well is that each line is lit on time.
3. Word by word needs word times. They exist in three places: LRCLIB's word-synced
   records (the `lyricsfile` field, a YAML document) [L1][L2], enhanced LRC text in files
   and beside files (`<mm:ss.xx>` before each word) [W1], and the timed frame of an MP3
   tag when it was written syllable by syllable. Mellow meets all three today and throws
   the word times away in each case (section 6).
4. LRCLIB is the source that matters. In a sample of 14 well-known songs, 11 had at least
   one word-synced record and 134 of 280 records were word-synced (section 2.4.2). The
   quality is uneven: in one of six records read, 28% of the words were crowded together
   at the start of their lines, which would look wrong on screen. A check for that is
   needed before a record's word times are trusted.
5. Drawing it is cheap if done in the draw phase: lay each line out once, draw it dim,
   then draw it again in full ink clipped to the part already sung. No recomposition and
   no layout per frame, and right-to-left and wrapped lines are handled by asking the
   laid-out text for the area of a range of characters (section 2.6).
6. Songs with line times only should light the whole line, complete by its time instead
   of starting at it. No invented word timing.
7. The player's position is not the problem on the phone's speaker: Media3 reports what
   is coming out of the speaker, not what was handed to it (section 2.8).

The button

8. It reads as out of place for five concrete reasons (section 4.1): it is the only glass
   control sitting in the content, it slides away with the cover on every skip, it takes
   58 dp from every title, it shows "on" as a second green glass disc beside the play
   button when every other toggle on the screen shows "on" as a tinted icon with a dot,
   and it is a third kind of control on a screen that already has two homes for controls.
9. Recommendation: move it into the glass panel as a plain toggle in a new bottom row,
   with the queue button opposite it, drawn exactly like shuffle and repeat (section 5).

## 2. Part 1: findings on timing

### 2.1 Why the lit line arrives late today

Read from `LyricsPane.kt` (`Followed`), `NowPlayingScreen.kt` (`Player`) and
`MediaPlaybackController.kt` (`position`). The chain from "the singer starts the line" to
"the line looks lit":

| Step | What the code does | Delay it adds |
|---|---|---|
| The 60 ms poll | `position` emits `currentPosition`, then waits 60 ms. A line's start is noticed at the first sample after it | 0 to 60 ms, 30 on average, and different for every line, which is felt as unevenness |
| `produceState`, then `derivedStateOf`, then recomposition | The sample is written to a state; the line index is derived; the list recomposes on the next frame | 0 to 17 ms at 60 Hz, 8 on average |
| `derivedStateOf` itself | A binary search over the lines on every sample | None. Microseconds of work. It only saves recompositions |
| No lead | `lineAt` returns a line once `startMs <= position`. The change begins at the line's time, never before | Nothing by itself, but nothing offsets the rest |
| The colour spring | `animateColorAsState(..., MellowMotion.settle())`: damping 0.90, stiffness 420. Computed from the spring equation: 10% of the way at 26 ms, 50% at 78 ms, 80% at 133 ms, 90% at 167 ms, 99% at 251 ms | 80 to 170 ms before the eye reads the line as lit. The largest single term |
| The screen | A drawn frame is shown one to two refreshes later | 17 to 33 ms at 60 Hz (estimate; true of any app) |
| `animateScrollToItem` | Starts one frame after the index changes and runs on Compose's default spring (damping 1, stiffness 1500 [C6][C7]: 90% at about 100 ms, settled by about 170 to 250 ms) | Does not delay the colour. But the line is still travelling while its first word is sung |
| Waiting for layout | `snapshotFlow { viewportSize.height }.first { it > 0 }` | Only before the list's first layout. Zero afterwards |

Sum (estimate): half lit 30 + 8 + 78 + 25 = about 140 ms after the line's time, 90% lit
30 + 8 + 167 + 25 = about 230 ms after it, with 60 ms of spread from the poll.

Two things make that noticeable:

- Word length. In the six word-timed records read for this document the median gap
  between one word and the next was 190 to 360 ms in five of them (section 2.4.2). A line
  that needs 230 ms to light is fully lit as its first word ends.
- Direction. People notice sound running ahead of the picture much sooner than the
  reverse: "the threshold for detectability is 45 ms lead to 125 ms lag" (sound leading,
  sound lagging) [P1]. Today the voice leads the light by about 140 to 230 ms, on the
  side where 45 ms is already detectable.

A smaller cost in the same code: the colour is read in composition, so the line that
lights and the line that fades are each recomposed on every frame of the spring. Compose
1.10.4 has a draw-phase alternative, `BasicText(..., color: ColorProducer?)`, whose value
is read where the text is painted [C4]. The design system's `Text` does not expose it.

### 2.2 What Spotify and Apple Music actually do

Spotify: line by line.

- "displays lyrics line-by-line directly on the Now Playing screen", "one line at a time,
  synchronized to the song" (report on the January 2026 player update) [S3].
- Spotify's own text says only that listeners "follow the words in real time" and that
  lyrics show "as they're sung" [S1][S2]. Its February 2026 announcement lists three
  upgrades: translations, offline lyrics and lyric previews. None is word-level [S1].
- Its guidance to artists is line-level: "Musixmatch provides licensed and synced lyrics
  for Spotify", "Sync each line when the first word of the line is sung" [S4].
- A request on Spotify's ideas board, "Add Karaoke-Style Word-by-Word Lyric Highlighting
  with Real-Time Sync", carries the status "Live Idea": asked for, not shipped [S5].
- One news site wrote in February 2026 that Spotify lyrics now advance
  "syllable-by-syllable". It gives no source for that sentence and Spotify's announcement
  of the same week does not say it [S6]. Unverified, and contradicted by the above.

Apple Music: both.

- Ordinary lyrics: "perfectly timed lyrics and translations that appear line-by-line"
  [A1].
- Apple Music Sing: "real-time, beat-by-beat lyrics for select songs" [A2]; "Users can
  sing along to their favorite songs with animated lyrics"; "Vocal lines sung
  simultaneously can animate independently from the main vocals" [A3].
- The format labels deliver to Apple shows both levels: "Add timing to the `<p>` tag for
  line-by-line timing", timing on the `<span>` tag for "beat-by-beat timing of words",
  and "Where timing occurs, you must specify both the begin and end attributes" [A4].

So the effect the owner describes is Apple's, on songs that have word data. Spotify's
strength is punctual lines. The rule its provider gives for that, seen only as a search
excerpt because the page itself returned an error: "Set the timing to the first sung
letter for each line, or less than a half-second before" [S7] (second-hand). Early is
allowed, late is not.

### 2.3 How open-source Android players time the light

Three players whose code was read. All three light a line before its time. None waits
for it.

| Player | When a line becomes the current one | How the change is animated | Source |
|---|---|---|---|
| InnerTune (Compose) | 300 ms early: `lines[index].time >= position + animateScrollDuration`, with `animateScrollDuration = 300L`. Position read every 50 ms (`delay(50)`) | Colour and alpha switch at once, no animation. Scroll with `animateScrollToItem` | [O1] |
| Retro Music Player (View) | 300 ms early: `findShowLine(time + 300L)` | Text size and scroll by a `ValueAnimator` | [O2] |
| Gramophone (View, word level) | Centred on the line's time: with its animation time of 650 ms, the line's colour and size fade in from 325 ms before the time to 325 ms after it, shortened for short lines | Redrawn every frame. Each word fills by a gradient whose progress runs linearly from the word's start to its end. The scroll takes the same 650 ms | [O3] |

Gramophone is the one that draws word by word, and its code shows what that takes: it
finds the word being sung, works out which visual row of a wrapped line the word is on,
and treats words whose direction differs from the line's separately [O3].

These projects are published under copyleft licences (GPL as far as known; the licence
files were not re-read, unverified). They were read for behaviour. Their code should not
be copied into Mellow.

### 2.4 Where word times can come from

#### 2.4.1 LRCLIB word-synced records

The API documentation was read in full (559 lines) [L1], and the format it points to: the
Lyricsfile page [L3] and its draft specification, open questions and readme [L2].

What the API says, word for word:

- Every lyrics record has `hasWordSync`, a boolean: "`true` when `lyricsfile` contains
  word-level timings (`lines[].words`)", and `lyricsfile`, a string: "Raw Lyricsfile YAML
  document. Every record is guaranteed to include one" [L1].
- `syncedLyrics` stays what it was: "LRC-formatted lyrics with line timestamps" [L1]. It
  never carries word times.
- "Records published with only `plainLyrics` or `syncedLyrics` are never word-synced, so
  `hasWordSync` is always `false` for them." A record becomes word-synced only when
  someone publishes a Lyricsfile with words: "If a `lyricsfile` is provided, it is stored
  as-is and takes precedence" [L1].
- `id` is the "Unique, stable ID of the lyrics record", and `GET /api/get/{id}` returns
  the record for it [L1].
- The beta `GET /api/v2/search` returns "track metadata and lyrics availability flags,
  but does not include any lyrics text or Lyricsfile YAML": `id`, names, `duration`,
  `instrumental`, `hasWordSync`, `hasPlainLyrics`, `hasSyncedLyrics`, `hasLyricsfile`.
  "the v2 search endpoint and its response shape may change while it is being tested"
  [L1].
- The rules Mellow already follows are unchanged: identify the client, one request at a
  time with 200 to 500 ms between them, honour `Retry-After`, check the status and the
  content type before reading JSON [L1].

What the format says (Lyricsfile 1.0, "Status: Draft", "may change") [L2]:

| Rule | Text of the specification |
|---|---|
| File | "use UTF-8 encoding; contain one YAML document; contain a mapping at the top level; and use only mappings, sequences, strings, integers, booleans, and null." "Files must not contain duplicate keys or custom YAML tags. Writers should also avoid YAML anchors and aliases for now." |
| Top level | `version` (string, required, "This draft uses \"1.0\""), `metadata` (required), `lines` (optional), `plain` (optional) |
| Version | "`version` must be the exact string \"1.0\"." "Readers must not treat an unknown version as version 1.0." |
| Metadata | `title` and `artist` required; `album`, `duration_ms`, `offset_ms`, `language` (ISO 639-1), `instrumental` optional. "The meaning of `offset_ms` is not settled yet." |
| A line | `text` (required, "Complete text of the line"), `start_ms` (required), `end_ms` (optional), `words` (optional, "Word- or segment-level synchronization") |
| Line order | "Writers should order lines by `start_ms`". "Equal start times and overlapping lines are allowed. Readers must not assume that one line ends when another starts." |
| Missing end | "There is no standard rule for a missing `end_ms` yet. Readers may choose a sensible display time" |
| A word | `text` (required, "Text of the word or segment, including relevant whitespace"), `start_ms` (required), `end_ms` (optional) |
| Words and text | "Joining every `word.text` value should produce the line's `text`. Spaces needed to rebuild the line should be included in word text. Languages that do not use spaces do not need to add them." |
| Use | "When `words` is not empty, readers should use it for timed highlighting. `line.text` remains the fallback for readers without word-sync support." |
| Times | "All timestamps are integer milliseconds from the start of the audio track." "Lines may overlap. A player may display and highlight several active lines at the same time." |
| Plain text | "Readers must not assume that `plain` and `lines` contain exactly the same text." |
| Reading | "Parse YAML with safe loading enabled." "Reject duplicate keys rather than choosing one value silently." "Apply reasonable limits to document size, nesting depth, and alias expansion." |

A real example. `GET https://lrclib.net/api/get/2402340`, fetched on 5 December 2026 with
a generic client name, answered `200`, `application/json`, 20,372 bytes. The record:
`trackName` "Still_Alive", `duration` 176.0, `hasWordSync` true. Its `syncedLyrics`
begins `[00:00.25] This was a triumph.` Its `lyricsfile` begins, exactly as served:

```yaml
version: '1.0'
metadata:
  title: Still_Alive
  artist: Aperture Science Psychoacoustics Laboratory
  album: Portal Soundtrack
  duration_ms: 176000
  instrumental: false
  language: en
lines:
- text: This was a triumph
  start_ms: 320
  end_ms: 1655
  words:
  - text: 'This '
    start_ms: 320
  - text: 'was '
    start_ms: 592
  - text: 'a '
    start_ms: 841
  - text: triumph
    start_ms: 938
```

and ends with a `plain: |-` block holding the unsynced text.

What seven fetched records showed that the documentation does not say (six word-synced,
one line-only; a small sample):

- Words carry `start_ms` only. None of the 2,199 words in the six records had an
  `end_ms`, although the specification and its examples allow one. Every line had an
  `end_ms`. So a word lasts until the next word starts, and the last word of a line until
  the line's `end_ms`.
- Joining the words gave the line's text in all 333 lines. The first word started at the
  line's start in 329 of them.
- The YAML was written the same way in every record: block style, plain or single-quoted
  strings (a quote inside is doubled: `'I''m '`), integers, `plain` as a `|-` block. The
  format's own page shows double-quoted strings too [L3], and a published file is "stored
  as-is" [L1], so other styles must be expected.
- In the line-only record the `lyricsfile` was the LRC text restated: each line's
  `end_ms` equal to the next line's `start_ms`, empty lines kept. It adds nothing there.
- The word-timed text is not the LRC text. In the example above the LRC has "This was a
  triumph." at 250 ms and the Lyricsfile has "This was a triumph" at 320 ms; elsewhere in
  the same record two LRC lines are one Lyricsfile line. The two were made separately.
- Line starts in the two forms of one record differ. Word-data line start minus LRC time,
  per record: medians of +5, +40, +50, +80, +250 and +370 ms; in three records fewer than
  a third of the lines agreed within 100 ms. Which of the two is nearer the voice could
  not be told without listening (unverified). It fits the provider rule quoted in 2.2:
  line times are often set a little early.

#### 2.4.2 How common, and how good

How common. One read-only sample on 5 December 2026: the beta summary search, once each
for 14 well-known songs, 20 records per answer.

| | Result |
|---|---|
| Records returned | 280 |
| With line times (`hasSyncedLyrics`) | 277 |
| Word-synced (`hasWordSync`) | 134 (48%) |
| Songs with at least one word-synced record | 11 of 14 |
| Songs with none | 3: a 1975 rock song, a French pop song, an Arabic pop song |
| Per song, word-synced records out of 20 | 0, 0, 0, 1, 2, 4, 13, 14, 16, 16, 16, 17, 17, 18 |

Limits of that figure: well-known songs only, many records per song that are duplicates
of each other, and one day. For an ordinary library, and for Arabic and French songs in
particular, the share will be lower (unverified). Asking for one song by its signature
(`/api/get`) returned a word-synced record in the one case tried; whether the service
prefers them is not documented (unverified).

How good. The same six records, checked for one visible fault: words that start less than
60 ms after the word before them.

| Record | Words | Gaps under 60 ms | Median gap between words |
|---|---|---|---|
| 7137377 | 541 | 135 of 473 (28%) | 100 ms |
| 2402340 | 278 | 1 of 236 | 335 ms |
| 7750552 | 433 | 10 of 344 | 190 ms |
| 7600274 | 259 | 9 of 210 | 297 ms |
| 4147944 | 344 | 8 of 295 | 360 ms |
| 12898916 | 344 | 0 of 308 | 302 ms |

In the first record the opening words of many lines sit within 20 to 190 ms of the line's
start and the next word then waits over a second: three or four words would flash at once
and the fill would stall. The other five look plausible. Who or what produced the word
times is not stated anywhere read. The tool that introduced the format describes a manual
editor ("Split lines into individual words, drag word boundaries") [L4]; text without
punctuation and merged lines in some records suggest machine alignment (unverified).

Conclusion: usable, and worth a check per line before the word times are believed
(section 2.5).

#### 2.4.3 Enhanced LRC, in files and beside files

"A2 extension (Enhanced LRC format)": it "was introduced by the A2 Media Player, and adds
the ability to specify the time individual words are sung"; word time tags "use angle
brackets instead of square ones (i.e. `<mm:ss.xx>`)" [W1]. One line looks like this (made
up, not from a song):

```
[00:12.00] <00:12.00> first <00:12.48> second <00:13.10> third <00:13.90>
```

A tag stands before the word it times. A last tag with no word after it is commonly read
as the end of the line (this is how Gramophone's parser treats it; the article does not
say so [W1][O4]). Variants a tolerant reader meets, from Gramophone's parser notes [O4]:
word tags with no line tag in front (`<00:11.22> hello <00:12.85> i am`), times written
`[00:11]`, `[00:11:22]`, `[00:11.222]`, and translations as a second line with the same
time.

How common: no figure was found (unverified). In a personal library such files are rare
unless the user makes them with a lyrics tool. Their value for Mellow is different: the
same text form is the natural way to keep fetched word times (section 2.5), so reading it
costs nothing extra.

A third local source, already half-read: the timed frame of an MP3 tag (SYLT). The
specification allows one entry per syllable ("Each syllable (or whatever size of text is
considered to be convenient by the encoder)", quoted in `docs/lyrics-research.md`).
`EmbeddedLyrics.timedLines` already walks such pieces and joins them into lines at the
line breaks, keeping the first piece's time and dropping the rest.

### 2.5 Parsing and storing word times

One internal form, three readers. Whatever the source, a line ends up as: its text, its
start, an optional end, and for each word the offset in the text where it ends and the
time it starts. Two small integer arrays per line are enough (word start times, word end
offsets); no object per word.

Reading the three sources:

- Enhanced LRC: extend `LrcParser`. Today its `WordTime` pattern finds the angle-bracket
  tags and deletes them. Instead, for each tag record the time and the offset in the
  cleaned text where the following word begins; a trailing tag is the line's end. The
  line's `[offset:]` handling applies to word times too.
- SYLT: in `timedLines`, when the writer marked line ends, keep each piece's time as a
  word time instead of only the first.
- Lyricsfile: Android has no YAML reader, and none is among the app's dependencies. Two
  ways:
  - A small reader for the shape the service actually serves: indentation, `key: value`,
    `- ` items, plain, single-quoted and double-quoted strings, integers, and block
    strings to skip. Only `version`, `lines`, and within them `text`, `start_ms`,
    `end_ms`, `words` matter. Everything it does not understand (flow style `{...}`,
    anchors, tags, a version other than `'1.0'`) makes it return nothing, and the app
    uses `syncedLyrics` as it does today. About 150 lines of Kotlin plus tests
    (estimate).
  - A YAML library. Correct for every style, but a new dependency of some hundreds of
    kilobytes for one field (size not checked, unverified).
  Recommended: the small reader. The fallback is always there, because a record with a
  Lyricsfile also has `syncedLyrics`.

Checks before word times are believed, per line:

- The words joined must equal the line's text. If not, drop the word times of that line.
- Times must not go backwards, and must lie within the line (start to `end_ms`, with some
  slack).
- Crowding: if more than a third of the gaps in a line are under 60 ms, treat the line as
  having no word times (the fault seen in 2.4.2). The threshold is a starting value to
  tune.
- The existing rule for the whole text stays: a last line that starts later than the
  song's end plus 10 s means another recording, and the times are dropped.

A line that fails keeps its line time and lights as a whole. The song still shows.

Storing. `LyricsStore` keeps one deflated text per song. Sizes measured on the six
records, deflated as the store does it (the same method; the store's exact figures may
differ by a few bytes):

| What is kept | Bytes per song |
|---|---|
| LRC with line times (today) | 860 to 1,120 |
| The Lyricsfile YAML as fetched | 3,180 to 4,990 |
| Enhanced LRC text written from it | 2,080 to 3,590 |
| Text plus a packed list of time differences | 1,360 to 2,040 |

Recommended: write the fetched word times out as enhanced LRC text and keep that in the
existing column. It is between two and a little over three times today's size (five
thousand songs: about 18 MB at the top of the range), it is read back by the same parser
that reads files, and it
needs no change to the table: a version of the app that does not know word times still
reads it, because today's parser already strips the tags. The packed form is smaller
still, but it is a second format to maintain for a saving of about 1 KB a song.

What the store lacks for this: the record's `id` (to fetch it again), and a mark that a
song was already checked for word times, so that songs saved earlier with line times are
asked about once and not on every play (section 6).

### 2.6 Drawing a line that fills word by word in Compose

The rule from the Compose guide, already quoted in the first research: state that changes
every frame should be read in the draw phase so that "Compose can skip the composition
and layout phases entirely" [C1]. Every API named below was checked in the 1.10.4 sources
(the versions the project's BOM 2026.02.01 pins).

The options:

| Way | What happens per frame | Wrapped lines | Right-to-left | Verdict |
|---|---|---|---|---|
| A. Lay the line out once; draw it dim; draw it again in full ink, clipped to the sung area | Two draws of one laid-out line and a clip, for the line being sung only. No recomposition, no layout | The sung area comes from `TextLayoutResult.getPathForRange(start, end)`, which on Android is the platform's selection path and already spans rows [C2][C3] | The same path follows the text's own order. The word being sung is filled from its right edge when `getBidiRunDirection(offset)` says so [C2] | Recommended |
| B. One `AnnotatedString` per line, a colour span moved word by word | A new string, a recomposition and a new text layout at every word (two to five a second) | Works | Works | Steps, not a fill. Gramophone's code notes "kerning jumps" when part of a row changes span [O3] |
| C. A gradient brush as the text's colour (`TextStyle.brush`, or `drawText(textLayoutResult, brush = ...)` [C5]) | One draw. A brush is built each frame | The brush spans the whole text box, so on a wrapped line every row fills together. Only correct if each row is drawn separately with its own clip | Must be mirrored by hand | Useful only as the soft-edged variant of A |
| D. Draw the text into an offscreen layer (`CompositingStrategy.Offscreen`) and tint it with a rectangle drawn with `BlendMode.SrcIn` [C8] | One text draw, one blend, one extra buffer for the line | Rectangles per row, from the same layout queries | By hand | Works, costs a buffer. No gain over A for a hard edge |

How A is put together:

- The line is a `BasicText` with `onTextLayout` keeping the `TextLayoutResult`, and a
  draw modifier after its padding: `drawContent()` paints the dim line; then, if the line
  is being sung, `clipPath(sung) { drawText(layout, color = ink) }` [C4][C5][C9]. The
  design system's `Text` takes neither `onTextLayout` nor a draw-time colour, so the
  lyric line needs its own small composable.
- The sung area is two parts. All words already finished:
  `getPathForRange(0, endOfLastFinishedWord)`, rebuilt only when the word changes, a few
  times a second. The word being sung: its box (`getBoundingBox` of its first and last
  letters, or the bounds of its own range path), cut at the fraction of the word's time
  that has passed, from the left for left-to-right text and from the right for
  right-to-left [C2].
- A word broken over two rows (rare in Latin script, normal for long unspaced segments):
  `getLineForOffset` of its first and last letter differ; split the fraction between the
  two boxes by their widths [C2].
- One caution found in the sources: `getHorizontalPosition` is documented as a distance
  from the paragraph's starting edge, negative for right-to-left, while the Android
  implementation returns the platform's plain x coordinate [C2][C3]. Use boxes and paths,
  which are plain coordinates, not that function.
- What triggers the redraw: a state that changes each frame and is read only inside the
  draw block. The app already has one: the lighting engine's `tick`, which `Spectrum` and
  `GlassSurface` read the same way, and which steps at most sixty times a second. The
  alternative is a `withFrameNanos` loop [C10]. Only the line being sung reads it, and
  only while music plays and the words are on screen.
- Where the time comes from: read the player's position inside the draw block.
  `MediaController.getCurrentPosition()` is arithmetic on the last report from the
  service (position plus elapsed time times speed) [M1], so calling it every frame costs
  nothing. `PlaybackController` only offers the 60 ms flow today; it needs a way to ask
  for the position now. The flow stays for the scrubber and the clock.

Cost (estimate): for one line of up to about sixty letters, two text draws and one clip
per frame, no allocation except a path when the word changes. Small beside the light
field, the glass and the spectrum the player already draws every frame.

A soft edge on the fill front (the look of Apple's version) is variant C applied to one
row: draw that row with a horizontal brush that goes from full ink to dim over a short
distance. It builds a small shader each frame. Start with the hard edge; see section 7.

### 2.7 How the light should be timed

Shown time. Draw for the player's position plus a lead. The lead exists because a frame
reaches the screen 17 to 33 ms after it is drawn (estimate) and because being early is
forgiven where being late is not [P1].

Lines with word times

- The fill. Lead of about 50 ms. The front of the fill is at a word's first letter when
  the word starts and at its last letter when the next word starts (for the last word:
  at the line's end). It moves linearly in time. No spring on it: the movement is the
  animation, and a spring would put the lag back.
- A word followed by a long gap. Word ends are not in the data (2.4.1), so a held note
  and a pause look the same. Cap the time a word takes to fill (a starting value: one
  second), then hold it lit. To tune by ear; unverified.
- The line becoming active. About 300 ms before its first word the line lifts from the
  faint ink to the muted one and the scroll starts, both finished about 100 ms before the
  first word. The eye is on the line when the fill begins.
- Already sung: full ink, and it stays full until the line ends. Not yet sung: muted ink.
  Other lines: faint ink, as today.
- The line ending. At its `end_ms` (or the next line's start if there is none) it relaxes
  to faint over about 300 ms. This one is not tied to the beat, so the existing `settle`
  spring is right for it.
- Two lines active at once (overlapping vocals, which the format allows [L2]): each line
  is filled from its own times. The scroll follows the one that started last.

Lines with line times only

- The whole line goes to full ink in one quick change that is complete at the line's
  time: start it about 200 ms before the time, on a spring that gets there in about 100
  ms (Compose's default, damping 1 and stiffness 1500 [C6], reaches 90% in about 100 ms
  by the same calculation as in 2.1). Today it starts at the time and takes 170 ms.
- 200 ms is a starting value between today's zero and the 300 ms that two other players
  use [O1][O2]. It should be one named constant, tried on the phone with a few songs the
  owner knows well, and moved between 150 and 300.
- Why not more: line times in community lyrics are often already a little early (2.4.1,
  and the provider's "less than a half-second before" [S7]). Early by a few hundred
  milliseconds reads as "ready"; late reads as "behind".
- No invented word fill. The data says when the line starts and nothing about the words:
  in the records read, gaps between words in one line ran from under 60 ms to over 1.3
  s. A sweep spread evenly over the line would be right by accident and visibly wrong on
  every held note and pause.
- When the line ends is not known either. It stays lit until the next line or an empty
  timed line, as today.

Both

- The scroll starts with the line's activation, not after it, and uses the app's own
  spring through `animateScrollBy(distance, spec)`; `animateScrollToItem` takes no spring
  [C7]. The distance comes from `layoutInfo.visibleItemsInfo` [C7].
- After a tap on a line, a seek, or a pause, snap to the right state at once. Animate
  only while playing forward.

### 2.8 Is the position what the listener hears? (short)

On the phone's speaker and on wired headphones, yes, closely enough.

- The player's position comes from the audio track, not from what has been handed to it.
  Media3 uses `AudioTrack.getTimestamp` when the device gives an advancing timestamp, and
  otherwise the playback head minus the track's latency, which it reads from the hidden
  `AudioTrack.getLatency` method by reflection and discards if it exceeds 5 s [M3].
- A timestamp is "the estimated time when that frame was presented or is committed to be
  presented" [D1].
- The playback thread refreshes the published position every 10 ms while playing [M2].
  The service stamps each report with the clock time it was taken, and the controller
  adds the time elapsed since; a fresh report comes every 3 s and on every change of
  state [M1]. So `currentPosition` in the app is within about a frame of the player's own
  figure (estimate).

Bluetooth is different, and untested here. The platform's own words: "The time is based
on the implementation's best effort, using whatever knowledge is available to the system,
but cannot account for any delay unknown to the implementation" [D1]. Whether a given
headset's delay is known to the phone depends on the headset and the phone (unverified).
There is no public call that returns it: the two that exist are hidden, which is why
Media3 itself uses reflection [M3]. If the owner finds the words early over Bluetooth
(the sound arrives later than the phone believes), the remedy is a timing setting, not
code that guesses. Test first.

One more case, only for MP3 files and only after a seek, a tap on a line included:
"Variable bitrate (VBR) MP3 files are fundamentally unsuitable for use cases that require
exact seeking"; the headers that map time to bytes "are, unfortunately, often imprecise"
[D2]. Media3 1.8.0 seeks such files by a hundred-entry table with straight lines between
the entries [M4]. After a seek the player can believe it is at 1:30 while the sound is
from a second earlier or later, and the lyrics are then off by that much until the song
is started again. The remedy is `Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING`, which builds
an exact map by reading the file; Media3 leaves it off because it "doesn't scale well to
large MP3 files" over a network [D2]. For files on the phone the cost is one read of the
file up to the seek point. Mellow builds its player with default extractors, so the flag
is off. Check on a real VBR file before changing anything: it matters only if the drift
is seen.

### 2.9 Lyrics made for another recording (short)

- The service only answers when the length agrees within 2 s, and the app applies the
  same idea to search results. That catches other versions. It does not catch the same
  length with a different silence at the start.
- Word-level highlighting makes a constant shift more visible than line-level does.
- The remedy is the one in the first research: a per-song timing value the user can
  nudge. Steps of 100 ms, kept with the song's saved lyrics. It also covers a Bluetooth
  delay for someone who always listens that way. The step size is a judgment, not taken
  from a source (unverified).
- The Lyricsfile's own `offset_ms` should be ignored: "The meaning of `offset_ms` is not
  settled yet" [L2]. The LRC `[offset:]` tag is already applied by `LrcParser`.

## 3. Part 1: ranked recommendations

Ordered by how much each improves the feel. The first is ranked first because it is
cheap, helps every synced song, and the second cannot land on the beat without it.

| # | Change | What it improves | What it needs |
|---|---|---|---|
| 1 | Read the position every frame for the lyrics, and light with a lead: line-only songs change about 200 ms before their time on a fast spring; colour read in the draw phase | Removes the 140 to 230 ms of lateness and the 60 ms of unevenness on every synced song the app shows today | Code only: a "position now" on `PlaybackController`, a lyric-line composable, constants for the leads. No stored data, no control |
| 2 | Draw the sung line word by word (way A in 2.6), with the look in 2.7 | The effect the owner asked for, on any song that has word times | Code and the model: `LyricLine` gains an end and word times; `LrcParser` keeps angle-bracket tags; `EmbeddedLyrics` keeps syllable times. No stored data yet (files are read each time) |
| 3 | Get word times from LRCLIB and keep them | Makes 2 visible on most well-known songs instead of almost none | Code and stored data: read `id`, `hasWordSync`, `lyricsfile`; a small Lyricsfile reader; the per-line checks in 2.5; prefer a word-synced record of the right length; store as enhanced LRC; remember the record id and that the song was checked. A decision on asking again for songs already saved (section 7) |
| 4 | Let a finished line go dim at its end time | A long instrumental stretch no longer sits under a lit line, for songs with word data | Comes with 2 and 3 (the end is in the data). Nothing for line-only songs |
| 5 | Start the scroll with the line's activation and drive it with the app's spring | The line is in place when singing starts | Code only |
| 6 | A per-song timing nudge | Fixes a constant shift from another recording, which word-level makes obvious | A new control, and a stored value per song |
| 7 | Exact seeking in MP3 files | Lyrics stay right after a seek or a tap on a line in VBR files | Code only, in the playback service. Only after seeing the drift on a real file |
| 8 | A timing setting for Bluetooth | Words not early over a headset with unknown delay | A new setting. Only after a test shows the need |

Rough sizes, for one developer who knows the code (estimate): 1 is one to two days; 2 is
three to four; 3 is three to four with its tests; 5 is half a day; 6 is one to two.

## 4. Part 2: findings on the button

### 4.1 Where it is now, and why it reads as out of place

The player, top to bottom, as `NowPlayingScreen.kt` builds it:

1. Top bar, 52 dp: a round glass button on the left (close), "Playing from" and the list's
   name in the centre, a round glass button on the right (queue, with a small green dot
   when songs are queued).
2. The cover, taking whatever height is left.
3. Title and artist on the left, and at the right end of that row the lyrics button: a 46
   dp round glass disc holding a stage-microphone icon. Plain glass when the cover shows,
   green glass when the words show.
4. The spectrum, 40 dp.
5. One glass panel: scrubber, the two times, then shuffle, previous, play, next, repeat.

Why it does not sit right:

- It is glass in the content. The design system's own rule is "Glass is for the layer
  that floats above content (bars, controls). Keep content itself on plain surfaces"
  (`GlassSurface`). Every other piece of glass on this screen is either in the top bar or
  is the panel. The title row is content, and the disc is alone in it.
- It moves with the song. `Titles` is drawn inside `TrackSwipe`, whose whole content is
  shifted by `translationX` while a song is pushed aside. So the button slides off with
  the cover on every skip and comes back with the next one. A control that leaves with
  the content reads as belonging to the song, not to the player.
- It costs every title 58 dp (46 for the disc, 12 for the gap), on every song, with or
  without lyrics. Titles are one line and get cut sooner.
- It speaks a different language for "on". Shuffle and repeat, on the same screen, show
  "on" as the icon turning green with a 4 dp dot under it (`Toggle` in `Transport.kt`).
  The lyrics button turns into a filled green glass disc, the look of a `GlassSwitch`
  and of the play button. With the words open there are two green glass discs on the
  screen, and `Transport.kt` says of the play button that it "is the one solid thing on
  the glass".
- It is a third home for controls. The screen has two: glass discs in the top bar for
  where you are (close, queue), plain icons on the panel for the playback. A disc beside
  the title is neither.
- It does not say whether there is anything behind it. It looks the same for a song with
  words and for one without.

The comment in the code explains how it got there: the top was full, "two buttons on one
side would leave the name of what is playing no room in the middle". That is true, and it
is the constraint any new place has to respect.

### 4.2 How other players give access to lyrics

| App | Where the control is | What it looks like, and how it shows state | Source |
|---|---|---|---|
| Spotify (2026) | No button in the usual sense. The current line shows under the cover as the song plays ("Lyrics preview is on by default"); the full lyrics are a section further down, and a tap on them gives "a full screen view". A switch for the preview is in the three-dot menu | The words themselves are the sign that lyrics exist | [S2][S1][S3] |
| Apple Music | "To show or hide lyrics, tap the Lyrics button" "at the bottom of your screen", in the row of secondary controls under the transport | An icon (a speech bubble with quotation marks, from the page's image; the page does not describe it in words). One button shows and hides | [A1] |
| YouTube Music | A panel at the bottom of the player with the tabs Up Next, Lyrics and Related | A word, "Lyrics", as a tab next to the queue's tab | [Y1] (reports from 2020 to 2023; may have changed, unverified) |
| Deezer | A microphone icon in the player turns lyrics on; the same icon beside a song marks one that has lyrics | An icon; its presence in lists says "available" | [Y2] (seen as a search summary of the support page; second-hand) |
| InnerTune (open source) | A row of small icons at the bottom of the player: queue, lyrics, sleep timer, more | The icon at full strength when lyrics are showing, at half when not (`alpha(if (showLyrics) 1f else 0.5f)`) | [O5] |

What they share: lyrics are reached from the bottom of the player, beside the queue, as a
quiet icon or a word. None puts a filled button beside the title. Spotify's newest step
goes further and lets the lyrics announce themselves.

## 5. Part 2: options and recommendation

All three keep glass where it is, use only what the design system has, and add no
gradient and no text.

### Option A: a bottom row in the glass panel (recommended)

Under the transport, inside the same panel, one more row with two plain controls: lyrics
at the left end, under shuffle, and queue at the right end, under repeat. The four small
controls then stand at the panel's four corners around play.

- Design. Lyrics is the existing `Toggle`: a 44 dp target, a 22 dp icon in the muted ink
  at rest, green with the 4 dp dot beneath when the words are showing, sinking to 0.84
  under the finger on the `press` spring. It tells "on" exactly as shuffle and repeat do.
  Queue is the plain `IconButton`, with the small green dot it already has when songs are
  queued. Following the icon set's own rule that "weight carries state", the lyrics icon
  can go from its Bold drawing to its Fill drawing when on.
- What moves. The lyrics disc leaves the title row, and titles get their 58 dp back. The
  queue disc leaves the top bar, which keeps the close button and the centred name. The
  panel grows by about 50 dp, and the cover and the words lose the same (on a 360 by 800
  dp screen the cover area is about 330 to 370 dp tall today; estimate). `Toggle` is
  private to `Transport.kt` and becomes shared.
- For: one language for every toggle on the screen; no glass in the content; nothing
  slides away on a skip; play is again the only solid thing; it is where Apple Music and
  InnerTune put it, so the hand finds it.
- Against: it moves the queue button, which nobody complained about, and it takes height
  from the cover on small phones.

### Option B: both in the top bar, in one glass capsule

The right side of the top bar becomes one glass capsule holding two icons, lyrics and
queue. Glass stays in the bar, where the design system wants it.

- What moves. The name in the centre cannot stay centred: with a capsule about 96 dp wide
  on the right it would be left with about 100 dp on a 360 dp phone. It would move to the
  left, beside the close button, and still drop from 196 dp to about 145 dp.
- For: nothing changes below the top bar; lyrics and queue sit together.
- Against: this is the squeeze the code's own comment rejected; a capsule with two icons
  and a divider is a new component; and "on" still needs a look inside glass.

### Option C: stay beside the title, stop being glass (smallest change)

Keep the place. Replace the disc by the same plain `Toggle` as in option A.

- What moves. Only the body of `LyricsButton`. Optionally split the title row so that the
  names slide on a skip and the toggle stays.
- For: an hour's work; removes the second green disc and the glass in the content.
- Against: titles still lose 56 dp; a lone icon beside the title is still the third home;
  the owner's "out of place" is only half answered.

Looked at and dropped: a glass disc on a corner of the cover. It sounds right (glass
floating over content), but the player's scene is built with `refract = false` and the
light field as its only backdrop, so that disc would be painted glass over the picture,
not glass showing the picture through it. Making it real needs the cover in the backdrop
and another blur pass per frame. It would also sit on the words once they are open.

### Recommendation

Option A. It is the only one that removes all the reasons in 4.1 at once. If moving the
queue is not wanted, option C is the fallback, with the row split so the toggle stays put.

The icon. The library the app pins has, in regular, bold and fill, among others:
MicrophoneStage (today's), Quotes, Subtitles, ChatCenteredText, TextAlignLeft (checked in
the library's source jar [I1]). A microphone and a quotation mark are both established
signs for lyrics (Deezer and Apple, section 4.2). The glyph was not what the owner
objected to; keep it unless the owner prefers the quotation marks (section 7).

## 6. Gaps in the app

Every outside requirement for word-level lyrics, where Mellow meets it today, and what is
missing.

| # | Requirement (source) | Where Mellow meets it today | Gap, and what the user sees when it fails |
|---|---|---|---|
| 1 | Identify the client; one request at a time, 200 to 500 ms apart; honour `Retry-After`; status and content type before JSON [L1] | `LrclibClient`: `User-Agent` with name, version and project page; a mutex and a 300 ms pause; `waitAsTold`; status-first reading | None. Unchanged by word-level data |
| 2 | Know which records have word times: `hasWordSync` [L1] | Not read. `LrclibClient.Record` holds title, artist, seconds, instrumental, plain, synced | Add the field. Without it: line times, as today, and nothing is shown about it |
| 3 | Read the word times: `lyricsfile`, a YAML string [L1][L2] | Not read. No YAML reader in the app or on Android | The small reader in 2.5. On anything it cannot read: fall back to `syncedLyrics`; the user sees line-by-line lyrics, no message |
| 4 | "`version` must be the exact string \"1.0\""; unknown versions are not 1.0 [L2] | Nothing | The reader checks it and falls back |
| 5 | "Reject duplicate keys", limit size, depth and aliases [L2] | `LrclibClient` caps a body at 3 MB | The reader refuses aliases and tags outright, and a second `lines` key |
| 6 | "Joining every `word.text` value should produce the line's `text`" (should, not must) [L2] | Nothing | Check per line; on a mismatch that line lights as a whole |
| 7 | Word `end_ms` is optional, and absent in every record read (2.4.1) | Nothing | A word lasts to the next word, the last to the line's end, capped (2.7) |
| 8 | Line `end_ms` optional; "Readers must not assume that one line ends when another starts"; lines may overlap [L2] | `LyricLine` has a start only. `lineAt` finds the one last line that has begun | `LyricLine` gains an optional end; a line's state comes from its own times, so two can be active |
| 9 | `offset_ms`: "not settled yet" [L2] | Nothing | Ignore it |
| 10 | Keep the stable `id` to fetch a record again (`GET /api/get/{id}`) [L1] | Not read, not stored. `LyricsStore` rows are song, kind, words, saved_at | A column for the id. Without it a song can only be found again by its names |
| 11 | Choose a word-synced record when several fit | `LocalLyricsRepository.best` ranks by: has words, has line times, nearest length | Add "has word times that pass the checks" before "nearest length". The first two questions (`get`) return one record each; if it is line-only, a word-synced one of the same length can only be found by a search, which is one more request |
| 12 | The beta summary search is lighter than the v1 search, whose answers carry every text three times (the six word-synced records fetched were 19 to 38 KB each) [L1] | The app uses the v1 search and reads the whole answer | Keep v1 for now ("may change while it is being tested"); the 3 MB cap holds |
| 13 | Songs saved before this change have line times only | `onPhone` returns a saved text as it is; nothing asks again for a song that was found | A mark per song, "checked for word times on this date", and a rule for when to ask once more (section 7). Until then: line-by-line for those songs |
| 14 | Enhanced LRC in a file or beside it [W1] | `LrcParser` matches the angle-bracket tags (`WordTime`) and deletes them | Keep them. A file with broken tags still shows by its line times |
| 15 | Syllable entries in an MP3's timed frame | `EmbeddedLyrics.timedLines` joins the pieces of a line and keeps the first time | Keep each piece's time. M4A tags are still not read at all |
| 16 | Keep word times on the phone | `LyricsStore` keeps one deflated text; today's parser strips word tags on reading | Store enhanced LRC in the same column; no change to the table for that. Size two to a little over three times today's |
| 17 | A position for every frame | `PlaybackController.position`, a flow sampled every 60 ms | A way to ask for the position now (2.6). Without it the fill moves in 60 ms steps |
| 18 | A line that can be drawn in two inks | The design system's `Text` takes a string and a colour, with no layout callback and no draw-time colour | A lyric-line composable of its own |
| 19 | Per-line direction for the fill | Lines already take `TextDirection.Content`; the activity is pinned left-to-right | The fill asks the layout for the word's direction (2.6). To test with an Arabic song |
| 20 | Timing made for another recording | The length check on fetching; no user control | The per-song nudge (2.9). Until then the user has no remedy for a constant shift |
| 21 | Tests for parsers that fail quietly | No test folder in any module | Unit tests for the tag reader, the Lyricsfile reader and the per-line checks |

Not a requirement of any source, but found while reading: "Find lyrics online" stays the
only consent needed. Word-level data adds no new kind of information sent to the service;
the same title, artist, album and length go out.

## 7. Open questions for the owner

Each with a recommendation.

1. Word by word only where real word times exist, or also a made-up sweep on songs with
   line times? Recommendation: only real ones. Line-only songs light the whole line, on
   time (2.7).
2. May the app ask LRCLIB once more about songs it already saved with line times, to see
   whether word times exist? Recommendation: yes, only when that song's lyrics are
   opened, at most once a month per song, and only while "Find lyrics online" is on. It
   is one or two requests per song.
3. When a word-synced record and a line-only record both fit a song, which wins?
   Recommendation: the word-synced one, if its length is within 2 s and it passes the
   checks in 2.5; otherwise the line-only one.
4. A hard edge or a soft edge on the fill? A soft edge is a short gradient at the front
   of the fill. It has a job (it shows where the voice is), so it is arguably not
   decoration, but the standing rule is the owner's to read. Recommendation: build the
   hard edge first, look at it on the phone, decide then.
5. The not-yet-sung part of the active line: muted ink, or faint like the other lines?
   Recommendation: muted, so the eye finds the line before the first word lights.
6. The lead for line-only songs: 200 ms to start. Recommendation: the owner listens to
   three songs they know well on the phone's speaker and the value is moved until the
   light lands with the voice. One constant.
7. A per-song timing control: wanted now or later, and where? Recommendation: later,
   after word by word is in and a real song shows the need. Then two small buttons,
   earlier and later, in steps of 100 ms, reached from the line under the lyrics that
   names their source.
8. The button: is option A acceptable, given that it moves the queue button and takes
   about 50 dp from the cover? Recommendation: yes. Otherwise option C.
9. The icon: keep the stage microphone or change to quotation marks? Recommendation:
   keep it; change only if the owner finds the microphone itself the ugly part.
10. Should the button show that a song has lyrics before it is pressed? It would mean
    reading the song's file and the saved lyrics on every track change while the player
    is open, never the network. Recommendation: not in this round.
11. A small Lyricsfile reader written for the app, or a YAML library? Recommendation: the
    small reader, with the fallback to line times.
12. Tests for the new parsers? The project has none. Recommendation: yes, plain unit
    tests for the tag reader, the Lyricsfile reader and the checks, using the records
    fetched for this document as cases.
13. Bluetooth: has not been tried. Recommendation: the owner plays one word-timed song
    over their headset once the fill exists. Only if it is clearly off does a timing
    setting get built.

## 8. References

Read on 5 December 2026 unless marked otherwise.

LRCLIB and the Lyricsfile format

- [L1] LRCLIB API documentation, plain text, read in full. https://lrclib.net/docs.md
  (rendered: https://lrclib.net/docs ; index: https://lrclib.net/llms.txt). Supports:
  record fields including `hasWordSync` and `lyricsfile`, "stored as-is", the v2 beta
  search and its fields, `/api/get/{id}`, client identification, rate limits and
  throttling.
- [L2] Lyricsfile 1.0 draft specification, open questions and readme.
  https://github.com/tranxuanthang/lyricsfile/blob/main/SPECIFICATION.md ,
  https://github.com/tranxuanthang/lyricsfile/blob/main/OPEN_QUESTIONS.md ,
  https://github.com/tranxuanthang/lyricsfile . Supports: every rule quoted in 2.4.1;
  draft status; `offset_ms` unsettled; missing end times unsettled.
- [L3] LRCLIB, Lyricsfile format page. https://lrclib.net/lyricsfile . Drawn by script;
  its text and five example files were read from the site's script file. Supports: the
  examples (word `end_ms` present, double-quoted strings, overlapping lines), "Draft
  1.0", links to the specification.
- [L4] LRCGET 2.0.0 release notes. https://github.com/tranxuanthang/lrcget/releases/tag/2.0.0
  Read through a page summary, not in the original. Supports (second-hand): the format's
  introduction, the manual word editor, publishing word-synced lyrics.
- Live answers of the API on 5 December 2026, generic client name, 22 read-only requests:
  `GET /api/v2/search` for 14 well-known songs; `GET /api/get/{id}` for 7 records
  (7137377, 2402340, 7750552, 7600274, 4147944, 12898916, 3396226); one `GET /api/get`
  by signature. Support: sections 2.4.1, 2.4.2 and the sizes in 2.5.

Formats

- [W1] Wikipedia, "LRC (file format)". https://en.wikipedia.org/wiki/LRC_(file_format)
  Supports: the A2 extension, angle-bracket word tags, the `offset` tag.

Spotify

- [S1] Spotify Newsroom, "Get More From Lyrics on Spotify With These 3 Upgrades", 4
  February 2026. https://newsroom.spotify.com/2026-02-04/lyric-translations-offline-previews/
  Supports: the three upgrades, "follow the words in real time", previews under the
  artwork.
- [S2] Spotify Support, "Lyrics". https://support.spotify.com/us/article/lyrics/
  Supports: how lyrics are reached, "Lyrics preview is on by default", "as they're sung".
- [S3] Android Authority, 30 January 2026.
  https://www.androidauthority.com/spotify-now-playing-interface-lyrics-update-3636643/
  Supports: "line-by-line directly on the Now Playing screen", the three-dot menu switch.
- [S4] Spotify Support for artists, "Managing your lyrics on Spotify".
  https://support.spotify.com/us/artists/article/managing-your-lyrics-on-spotify/
  Supports: Musixmatch as provider, "Sync each line when the first word of the line is
  sung".
- [S5] Spotify Community, idea "Add Karaoke-Style Word-by-Word Lyric Highlighting with
  Real-Time Sync".
  https://community.spotify.com/t5/Live-Ideas/Add-Karaoke-Style-Word-by-Word-Lyric-Highlighting-with-Real-Time/idi-p/7062779
  Supports: the feature is requested; status "Live Idea". Its date is not shown.
- [S6] International Business Times Australia, 5 February 2026.
  https://www.ibtimes.com.au/spotify-unveils-major-lyrics-update-karaoke-mode-translations-ai-features-now-live-1861359
  Supports: nothing relied on. Its "syllable-by-syllable" sentence has no source.
- [S7] Musixmatch help, "How can artists add and synchronize lyrics on Musixmatch Pro?"
  https://musixmatch.helpscoutdocs.com/article/190-how-can-artists-add-and-synchronize-lyrics-on-musixmatch-pro
  The page answered "not found" when fetched; the sentence quoted was seen as a search
  excerpt only. Supports (second-hand): first sung letter, or less than half a second
  before.

Apple Music

- [A1] Apple Support, "See lyrics in Apple Music on your iPhone or iPad", 14 September
  2026. https://support.apple.com/en-us/105076 . Supports: "appear line-by-line", the
  Lyrics button "at the bottom of your screen".
- [A2] Apple, iPhone User Guide, "Sing along with Apple Music on iPhone".
  https://support.apple.com/en-us/guide/iphone/iphe16e0f316/ios . Supports: "real-time,
  beat-by-beat lyrics for select songs".
- [A3] Apple Newsroom, "Apple introduces Apple Music Sing", 6 December 2022.
  https://www.apple.com/newsroom/2022/12/apple-introduces-apple-music-sing/ . Supports:
  the feature list quoted in 2.2.
- [A4] Apple, "Overview of TTML for Lyrics".
  https://help.apple.com/itc/videoaudioassetguide/en.lproj/itcd7579a252.html . Supports:
  line timing on `<p>`, word timing on `<span>`, begin and end both required.

Other players

- [Y1] Reports on YouTube Music's player, 2020 to 2023, seen as search results, for
  example https://9to5google.com/2020/08/20/youtube-music-lyrics-web/ and
  https://9to5google.com/2023/08/24/youtube-music-live-lyrics/ . Supports (second-hand):
  the Up Next, Lyrics and Related tabs.
- [Y2] Deezer Support, lyrics article, seen as a search summary.
  https://support.deezer.com/hc/articles/115004271149 . Supports (second-hand): the
  microphone icon.
- [O1] InnerTune, `LyricsUtils.kt` and `Lyrics.kt`.
  https://github.com/z-huang/InnerTune/blob/dev/app/src/main/java/com/zionhuang/music/lyrics/LyricsUtils.kt ,
  https://github.com/z-huang/InnerTune/blob/dev/app/src/main/java/com/zionhuang/music/ui/component/Lyrics.kt
  Supports: the 300 ms lead, the 50 ms poll, the instant colour change.
- [O2] Retro Music Player, `CoverLrcView.kt`.
  https://github.com/RetroMusicPlayer/RetroMusicPlayer/blob/dev/app/src/main/java/code/name/monkey/retromusic/lyrics/CoverLrcView.kt
  Supports: `findShowLine(time + 300L)`.
- [O3] Gramophone, `NewLyricsView.kt`.
  https://github.com/FoedusProgramme/Gramophone/blob/beta/app/src/main/java/org/akanework/gramophone/ui/components/NewLyricsView.kt
  Supports: the 650 ms animation time, fade-in centred on the line's time, the per-word
  gradient, its handling of rows and direction, the kerning remark.
- [O4] Gramophone, `SemanticLyrics.kt`.
  https://github.com/FoedusProgramme/Gramophone/blob/beta/app/src/main/java/org/akanework/gramophone/logic/utils/SemanticLyrics.kt
  Supports: the list of LRC variants a parser meets, the trailing tag as line end.
- [O5] InnerTune, `Queue.kt`.
  https://github.com/z-huang/InnerTune/blob/dev/app/src/main/java/com/zionhuang/music/ui/player/Queue.kt
  Supports: the bottom row of icons and the lyrics icon's two strengths.

Media3 1.8.0, read from the source jars at
https://dl.google.com/android/maven2/androidx/media3/ (media3-session, media3-exoplayer,
media3-extractor, version 1.8.0). The same files are on GitHub under
https://github.com/androidx/media/tree/1.8.0/libraries .

- [M1] `session/MediaUtils.java` (`getUpdatedCurrentPositionMs`),
  `session/MediaControllerImplBase.java` (`getCurrentPosition`),
  `session/PlayerWrapper.java` (`createSessionPositionInfo`, stamped with
  `SystemClock.elapsedRealtime()`), `session/MediaSessionImpl.java`
  (`DEFAULT_SESSION_POSITION_UPDATE_DELAY_MS = 3_000`). Supports: the controller's
  position is the last report plus elapsed time times speed; reports every 3 s.
- [M2] `exoplayer/ExoPlayerImpl.java` (`getCurrentPositionUsInternal`),
  `exoplayer/PlaybackInfo.java` (`updatePositionUs`),
  `exoplayer/ExoPlayerImplInternal.java` (the work interval, from
  `Renderer.DEFAULT_DURATION_TO_PROGRESS_US = 10_000`). Supports: the published position
  is refreshed every 10 ms while playing.
- [M3] `exoplayer/audio/AudioTrackPositionTracker.java` and `AudioTimestampPoller.java`.
  Supports: timestamp first, otherwise playback head minus latency; `getLatency` reached
  by reflection; `MAX_LATENCY_US` of 5 s.
- [M4] `extractor/mp3/Mp3Extractor.java` (`FLAG_ENABLE_INDEX_SEEKING`) and
  `extractor/mp3/XingSeeker.java` (a table of contents, "Linearly interpolate between
  the two scaled positions"). Supports: approximate seeking in VBR MP3 by default.

Android

- [D1] Android reference, `AudioTimestamp` and `AudioTrack.getTimestamp`.
  https://developer.android.com/reference/android/media/AudioTimestamp ,
  https://developer.android.com/reference/android/media/AudioTrack#getTimestamp(android.media.AudioTimestamp)
  Supports: "presented or is committed to be presented"; "cannot account for any delay
  unknown to the implementation".
- [D2] Android Developers, Media3 troubleshooting, "Why is seeking inaccurate in some MP3
  files?" https://developer.android.com/media/media3/exoplayer/troubleshooting
  Supports: the quotes in 2.8.

Compose 1.10.4 (pinned by BOM 2026.02.01), read from the source jars at
https://dl.google.com/android/maven2/androidx/compose/ .

- [C1] Android Developers, "Follow best practices" (Compose performance).
  https://developer.android.com/develop/ui/compose/performance/bestpractices
  Supports: read fast-changing state in the draw phase.
- [C2] `ui-text`, `TextLayoutResult.kt`: `getPathForRange`, `getBoundingBox`,
  `getLineForOffset`, `getBidiRunDirection`, `getHorizontalPosition` and its comment.
- [C3] `ui-text`, `AndroidParagraph.android.kt`: `getPathForRange` calls the platform's
  `layout.getSelectionPath`; `getHorizontalPosition` returns
  `layout.getPrimaryHorizontal`.
- [C4] `foundation`, `BasicText.kt` (`onTextLayout`, `color: ColorProducer?`) and
  `text/modifiers/TextStringSimpleNode.kt` (the producer is called while drawing).
- [C5] `ui-text`, `TextPainter.kt`: `DrawScope.drawText(textLayoutResult, color, ...)`
  and the overload taking a `Brush`.
- [C6] `animation-core`: `spring()` defaults (`DampingRatioNoBouncy = 1f`,
  `StiffnessMedium = 1500f`); `animation`: `animateColorAsState` and its default spring.
- [C7] `foundation`: `LazyListState.animateScrollToItem` (no animation parameter),
  `lazy/layout/LazyLayoutScrollScope.kt` (it animates with the default spring),
  `gestures/ScrollExtensions.kt` (`animateScrollBy(value, animationSpec)`),
  `LazyListLayoutInfo.visibleItemsInfo`.
- [C8] `ui-graphics`: `CompositingStrategy.Offscreen`, `BlendMode.SrcIn`.
- [C9] `ui-graphics`, `DrawScope.kt`: `clipPath`, `clipRect`.
- [C10] `runtime`, `MonotonicFrameClock.kt`: `withFrameNanos`.

Perception

- [P1] Wikipedia, "Audio-to-video synchronization", citing ITU-R BT.1359-1.
  https://en.wikipedia.org/wiki/Audio-to-video_synchronization . Supports: "the threshold
  for detectability is 45 ms lead to 125 ms lag".

Icons

- [I1] `com.adamglin:phosphor-icon:1.0.0`, source jar.
  https://repo1.maven.org/maven2/com/adamglin/phosphor-icon/1.0.0/ . Supports: the icons
  named in section 5 exist in regular, bold and fill.

### Not verified

- Every figure marked "estimate": the lateness sums in 2.1, the screen's own delay, the
  cost of drawing, the working days, the heights in dp. None was measured on a phone.
- Whether the owner's "glows when the words are done" is fully explained by 2.1, or
  partly by line times that are late in particular songs. No audio was listened to.
- Which is nearer the voice when a record's LRC times and its word times disagree.
- Who or what produced LRCLIB's word times, and whether `/api/get` prefers word-synced
  records.
- How common word-synced records are outside well-known songs, and for Arabic and French
  songs. How common enhanced LRC files are.
- Spotify and Apple Music were not run. What they do is taken from their own pages and
  from reports. The Musixmatch rule [S7] and the YouTube Music and Deezer rows are
  second-hand.
- The licences of the three open-source players.
- Bluetooth: whether the phone knows a headset's delay, and by how much words would be
  off. VBR MP3 drift after a seek: not reproduced.
- The caps and thresholds proposed in 2.5 and 2.7 (60 ms, a third, one second, 50, 200
  and 300 ms) are starting values to tune on the phone.
- That a right-to-left line fills correctly with the method in 2.6: read from sources,
  not seen on a screen.
- The size of a YAML library.
