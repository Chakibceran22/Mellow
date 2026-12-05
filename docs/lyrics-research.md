# Mellow: lyrics, research and plan

Researched on 5 December 2026. Nothing was built, compiled or run for this document. The
code was read as it stood that day, while other changes were still uncommitted in the
working tree, so files are named without line numbers.

Numbers in square brackets point to section 7, where each source is listed with its URL
next to the claim it supports. Where a source could not be read, or a claim rests on
memory or on a second-hand summary, it is marked "unverified".

## 1. Short answer

Build lyrics as a local feature first, and make the network an optional extra on top.

1. One internal form for all lyrics: a list of lines, each with optional start time and
   optional word timings, held as ordinary Unicode strings. Every source is converted to
   it on the way in, so the screen never knows where a text came from.
2. Sources are tried in a fixed order: what the user typed or chose, then lyrics inside
   the audio file, then a `.lrc` file next to it, then a result saved from an earlier
   online lookup, and only then, if the user has switched it on, one online lookup at
   LRCLIB.
3. LRCLIB is the only online provider worth integrating. It is the only one found that is
   free, needs no key, returns full plain and line-synced lyrics, allows caching, and
   answered with Arabic and French lyrics when tested [19][20]. Musixmatch is licensed but
   costs from 49 USD a month, gives synced lyrics only from 199 USD a month, forbids
   caching below its enterprise plan and requires a secret key and a tracking call on
   every display [34][35][29]. The Genius API does not return lyrics [36][37]. NetEase and
   QQ have no documented public API (unverified beyond that).
4. The many-languages problem is mostly solved by not fighting the platform: decode bytes
   carefully once (declared encoding, then byte order mark, then strict UTF-8, then
   statistical detection, then a manual override), let each line take its direction from
   its own first strong character, and let Android's system fonts cover the scripts
   Figtree does not have. Translation and romanisation are left out of the first
   versions.
5. The price of the online part is not technical. Mellow has no network permission today,
   and LRCLIB's own terms say the developer is "responsible for obtaining any rights
   required" for the lyrics [20]. That is a decision for the owner (section 6), which is
   why the offline part is planned to stand on its own.

## 2. Sources of lyrics compared

### 2.1 Summary table

| Source | Official way in | What comes back | Synced | Languages | Cost and key | Caching allowed | Realistic for Mellow |
|---|---|---|---|---|---|---|---|
| Inside the file (ID3v2 USLT/SYLT, Vorbis comment, MP4 `©lyr`) | File format specifications [1][3][4] | Whatever the tagger wrote | SYLT yes; USLT and others only if the text carries LRC time tags | Any (encoding rules in 2.2) | None | Not applicable, it is the user's file | Yes. First thing to build |
| `.lrc` file next to the audio | De facto format [11] | Full text with time tags | Yes, per line; per word with the A2 extension | Any, but the file does not say its encoding | None | Not applicable | Yes, with a rule per Android version (2.3) |
| Typed, pasted or picked by the user | Android's own file picker | What the user gives | If it has time tags | Any | None | Not applicable | Yes. Also the fix for every wrong match |
| LRCLIB | Public HTTP API, documented [19] | Full plain lyrics, LRC, and a YAML form with optional word timings | Yes | Community database. Arabic and French results were returned in a test on 5 December 2026 | Free, no key. A `User-Agent` naming the app is required | Yes: the terms ask clients to "cache results where appropriate" [20] | Yes, as an opt-in |
| Musixmatch | Commercial API with key [26] | "Static lyrics" on every paid plan; time-synced from the Grow plan [35] | Yes, from 199 USD a month | Large licensed catalogue; translations "in over 80 languages" is the provider's claim [35] | 49, 199, 499 USD a month, enterprise from 2,000 USD a month [35] | Only on the enterprise plan [35] | No |
| Genius | API with access token | Song metadata and page links, not lyrics text (docs unreadable, see 2.6) | No | Not applicable | Free token | Not applicable | No |
| NetEase, QQ Music, Kugou | No documented public API found | Community-observed: LRC plus translations | Yes (unverified) | Strong for Chinese, Japanese, Korean (unverified) | None published | Terms not read (unverified) | No |
| LyricFind | Contract with sales | Licensed lyrics | Yes (second-hand) | Not checked | Not published | By contract | No |
| lyrics.ovh | Free HTTP API [39] | Plain text only | No | Whatever its sources have | Free | Not stated | No. It asks LRCLIB first itself |

### 2.2 Inside the audio file

#### What the formats define

MP3 (ID3v2). Two frames exist for lyrics.

- USLT. "This frame contains the lyrics of the song or a text transcription of other
  vocal activities." Its layout is a text encoding byte, a three-byte language, a
  terminated content descriptor, then the full text. "Newline characters are allowed in
  the text." "There may be more than one 'Unsynchronised lyrics/text transcription' frame
  in each tag, but only one with the same language and content descriptor." [1][3]
- SYLT. "This is another way of incorporating the words, said or sung lyrics, in the audio
  file as text, this time, however, in sync with the audio." Its header adds a time stamp
  format byte ("$01 Absolute time, 32 bit sized, using MPEG [MPEG] frames as unit", "$02
  Absolute time, 32 bit sized, using milliseconds as unit") and a content type byte ("$00 is
  other", "$01 is lyrics", "$02 is text transcription", and so on). The body is a run of
  entries: "Each syllable (or whatever size of text is considered to be convenient by the
  encoder) is a null terminated string followed by a time stamp denoting where in the
  sound file it belongs." "All time stamps should be sorted in chronological order."
  [1][3]
- Text encodings. ID3v2.3 knows two: "If ISO-8859-1 is used this byte should be $00, if
  Unicode is used it should be $01", and "Unicode strings must begin with the Unicode BOM
  ($FF FE or $FE FF) to identify the byte order" [3]. ID3v2.4 knows four: $00 ISO-8859-1,
  $01 UTF-16 with a byte order mark, $02 UTF-16BE without one, $03 UTF-8; text is
  terminated with one zero byte for $00 and $03 and with two for $01 and $02 [2].
- Language. "The three byte language field is used to describe the language of the
  frame's content, according to ISO-639-2" [3]; "If the language is not known the string
  'XXX' should be used" [2]. In practice taggers often leave a default there, so it
  cannot be trusted to choose a direction or a font (unverified, from experience).

FLAC and Ogg (Vorbis comments). "Field contents, however, use the UTF-8 character
encoding to allow easy representation of any language." Field names are "case-insensitive"
and "are not required to be unique". The specification's list of proposed field names
(TITLE, ARTIST, ALBUM, ISRC and so on) contains neither LYRICS nor UNSYNCEDLYRICS [4].
Those two names are conventions of tagging programs, not of the specification. LYRICS is
confirmed by one third-party guide; UNSYNCEDLYRICS is seen in the wild but was not
confirmed by a primary source (unverified).

M4A (MP4). Lyrics sit in the `©lyr` item of the file's `ilst` metadata list. No format
specification was read for this; it is confirmed by how Media3 parses it (below).

A convention worth knowing: many taggers store LRC text, time tags included, inside USLT,
LYRICS or `©lyr`. No specification says so (unverified), but it costs nothing to handle:
run the LRC parser over every text, and treat it as synced when most of its lines carry
time tags.

#### What Android and Media3 give for free

- Android's own media index and `MediaMetadataRetriever` expose no lyrics field (not
  re-checked for this document; unverified).
- Media3 1.8.0, the version Mellow pins, reads all three containers, but only half-way for
  MP3. Read from its source:
  - ID3: frames starting with T, TXXX, W, WXXX, PRIV, GEOB, APIC, COMM, CHAP, CTOC and
    MLLT are decoded into typed objects; every other frame becomes a `BinaryFrame` holding
    its id and raw bytes [5]. USLT and SYLT therefore arrive as raw bytes that the app has
    to decode itself (encoding byte, language, descriptor, text).
  - The MP3 extractor passes all frames through unless `FLAG_DISABLE_ID3_METADATA` is set
    [8].
  - MP4: the `©lyr` item is turned into a `TextInformationFrame` with the id "USLT" [6].
  - Vorbis comments: every comment except the picture block becomes a `VorbisComment`
    with a key and a value [7]. A LYRICS comment is therefore readable as is.
  - For text frames it does decode, Media3 maps encoding byte 0 strictly to ISO-8859-1
    [5]. A tag that claims ISO-8859-1 but holds Windows-1256 or GBK bytes comes out
    garbled. This does not affect USLT, because the app gets the raw bytes and decides.
- Reading without playing: "If playback is not needed, it is more efficient to use the
  MetadataRetriever to extract the metadata because it avoids having to create and prepare
  a player" [10]. In 1.8.0 this class is `androidx.media3.exoplayer.MetadataRetriever`,
  marked unstable API, with a `Builder(context, mediaItem)` and `retrieveTrackGroups()`
  [9]. From 1.9.0 the same class also exists in a separate `media3-inspector` module (seen
  in the repository; not needed here).

#### Requirements, and where Mellow meets them

| Requirement | Where Mellow meets it today | Gap |
|---|---|---|
| Open the file's bytes | The data layer already opens songs through their content address with the permission the app holds (`SongFiles`, `DeviceLibraryRepository`) | None |
| Read frames of an MP3 tag | `Mp3Tag` walks ID3v2.3 and 2.4 frames, but keeps the frame list private, never opens a frame, and refuses any tag with header flags (unsynchronisation, extended header) or version 2.2. That strictness is right for writing and wrong for reading lyrics | A reader for USLT and SYLT. Recommended: let Media3 find the frames and decode only the two payloads by hand |
| Read FLAC and M4A tags | Nothing. `Mp3Tag` is MP3 only | Media3's retriever covers both |
| Media3 in the data layer | Media3 is an implementation detail of `:core:playback`; `:core:data` does not depend on it | Add the dependency to `:core:data`, or place the embedded reader in `:core:playback` behind an interface |
| Decode text in the declared encoding, then check it (section 3.1) | `Mp3Tag` writes UTF-16 or UTF-8 correctly but reads no text | Decoder with fallback detection |
| Choose between several lyric frames | Nothing | Prefer SYLT with content type "lyrics" and millisecond stamps, then USLT; if several languages exist, keep all and let the user switch |
| What the user sees when it fails | Nothing | A file with no lyrics is not an error: the lyrics view moves on to the next source, and ends on "No lyrics for this song" with the actions "Paste lyrics", "Choose a file" and, if online is on, "Search online" |

SYLT stamps counted in MPEG frames rather than milliseconds need the frame duration to be
converted. Treat such a frame as unsupported in the first version and fall back to USLT.

### 2.3 A `.lrc` file next to the audio

#### The format

"LRC (short for lyrics) is a computer file format that synchronizes song lyrics with an
audio file"; it "operates as a sidecar file" with the same name as the audio file and a
different extension. It "was first introduced by Taiwan-based Kuo (Djohan) Shiang-shiang's
Lyrics Displayer in 1998" [11].

- Line time tags: `[mm:ss.xx]lyric`, where "mm is minutes, ss is seconds, xx is hundredths
  of a second" [11]. A line may carry several tags (a repeated chorus).
- ID tags of the form `[type:value]` "may optionally appear before the lyrics": `ti`
  title, `ar` artist, `al` album, `au` author, `lr` lyricist, `length`, `by` author of the
  file, `re` or `tool`, `ve`, `#` comments, and `offset`, a global shift of all lyric
  times in milliseconds, where `+` makes lyrics "appear sooner" [11]. The article does
  not say what `-` does, and players are known to disagree on the sign (unverified);
  Mellow should follow the article and offer its own per-song adjustment.
- Word timing, the A2 extension (also called Enhanced LRC): it "adds the ability to
  specify the time individual words are sung", with word tags in angle brackets,
  `<mm:ss.xx>`, before each word [11].
- Duet marks (`M:`, `F:`, `D:` at the start of a line) exist only in one program [11] and
  can be shown as plain text.
- The article says nothing about character encoding [11]. An `.lrc` file does not declare
  one. See section 3.1.

What a tolerant parser must accept, beyond the article (from files in the wild,
unverified): one to three digits after the dot, lines out of order, lines with no tag at
all, and a time tag followed by nothing, which marks an instrumental gap.

#### Can Mellow read a file it did not ask the user to pick? The rules by Android version

This is the part that needed the platform's own source code, because the public
documentation only speaks of "media files".

| Android on the phone | What the platform allows | Result for a sibling `.lrc` |
|---|---|---|
| 8 and 9 (API 26 to 28) | No scoped storage. `READ_EXTERNAL_STORAGE`, which Mellow already requests there, opens any file in shared storage by path | Readable |
| 10 (API 29) | Scoped storage applies. "To access other files in shared storage on a device that runs Android 10 (API level 29), we recommend that you temporarily opt out of scoped storage by setting requestLegacyExternalStorage to true in your app's manifest file" [12]. When the app targets Android 11 or later the flag is ignored on Android 11 and later, but "it's recommended that you continue to set requestLegacyExternalStorage to true" so the app can "continue to behave as expected on devices that run Android 10" [13] | Readable only if the manifest sets that flag. Mellow does not set it today |
| 11 and later (API 30+) | "Android 11 (API level 30) and higher let you use APIs other than the MediaStore API to access media files from shared storage", namely the `File` API and native libraries [12]. Whether an `.lrc` counts is decided in the platform's media provider: the extension `lrc` maps to the type `application/lrc` [14]; that type is on the provider's list of subtitle types and gets the media type "subtitle" [15]; and for the files collection the provider adds, for an app that may read audio, the media types audio, playlist and subtitle [16]. The same rule is present in the Android 11 release branch, and the check made when a file is opened by path goes through it [17] | Readable with the permission Mellow already holds (`READ_EXTERNAL_STORAGE` on 11 and 12, `READ_MEDIA_AUDIO` on 13 and later), provided the system's index has scanned the file |

Limits of that last row, stated plainly:

- It was verified by reading AOSP source (the `main` branch and `android11-release`), not
  on a phone. Manufacturers can ship changes. It needs one test on the owner's phone
  before anything is built on it.
- It covers the extension `.lrc` only. A `.txt` file of lyrics is a document to the
  provider and stays invisible.
- The file must be in the system's index. If the provider finds no row for the path the
  open is refused; the source comments that this means "app doesn't have access permission
  to the file" [17]. A file copied in by a tool that does not trigger a scan stays
  unreadable until the next scan.
- Two ways to open it: by path, or, cleaner, by asking the files collection for the row in
  the same folder with the same base name and opening the address it returns. The second
  does not depend on path access at all.

When the automatic route fails, the fallbacks are:

- The system file picker for one file. Mellow already does this for its backup (Settings),
  with no permission involved. The lyrics are copied into Mellow's storage, so no lasting
  grant is needed.
- A folder grant through the system picker. On Android 11 and later an app can no longer
  ask this way for the root directory of the internal storage volume or for the Download
  directory [13], so it works for a Music folder and not for songs kept in Download.
- "All files access". The documentation warns that declaring it "can affect your ability
  to publish and update your app on Google Play" [13]. Not worth it for lyrics.

#### Requirements, and where Mellow meets them

| Requirement | Where Mellow meets it today | Gap |
|---|---|---|
| Know where the audio file is | Not part of `Track`, but the data layer already looks up a song's path from its id (the `_data` column) | A lookup by id inside the lyrics code; no change to `Track` needed |
| Read the sibling on Android 11+ | Permission already held | The read itself, and the device test |
| Read the sibling on Android 10 | Nothing | `requestLegacyExternalStorage="true"` (decision 6.6) |
| Decode with unknown encoding | Nothing | Section 3.1 |
| Parse LRC, offset, A2 | Nothing | Parser, pure Kotlin, with unit tests |
| What the user sees when it fails | Nothing | No file found is silent. A file that cannot be decoded shows "This lyrics file could not be read" with "Choose encoding" and "Choose another file" |

### 2.4 LRCLIB

"LRCLIB is a free, open lyrics database" [19][21]. Its server is open source under the MIT
licence and was last updated in November 2026 [25]. The documentation, both sets of terms
and the privacy policy were read in full on 5 December 2026; the site's terms and privacy
policy are dated December 4, 2026, the API terms "Version 2026-09-30".

Test on 5 December 2026, four read-only requests with a generic client name: the
documented example returned a record with plain and synced lyrics; a search for an Arabic
artist name returned 20 records, 19 with lyrics in Arabic script and 14 of them synced; a
search for a French song returned 20 records, 18 synced and 17 with word timings; a
made-up title returned `404` with the documented body. Also seen in those answers: `duration` comes as a
decimal number (226.758875), `albumName` can be `null`, some records are junk (a title
doubled, a track number in front of the title), and a search answer was about 600 KB
because each of the 20 records carries its full lyrics three times over.

#### Every requirement in the documentation and terms, mapped to Mellow

| # | Requirement (source) | What Mellow has | Gap and what the user sees on failure |
|---|---|---|---|
| 1 | All endpoints are under `https://lrclib.net` [19] | No `INTERNET` permission in any of the four manifests. No HTTP client: Coil is included without a network module | Add the permission and a small client. The platform's own `HttpsURLConnection` and `org.json` (already used for the backup) are enough for two GET calls |
| 2 | "We require you to identify your client in requests. Set the User-Agent header with your application's name, version, and a link to its homepage or project page, or an email address" [19] | Version name comes from the release tag. No public homepage or contact is recorded anywhere in the project | Owner must choose the link or address that goes out with every request (decision 6.3) |
| 3 | Rate limits "are approximations of the current settings and may change at any time without notice": about 45 requests a minute per IP for a generic client, about 90 for an identified one, about 180 for a registered client-side app [19] | Nothing | One request at a time through a single gate. A single listener never comes near these figures |
| 4 | On `429`: "Your client must honor Retry-After. Wait at least the given number of seconds before retrying, and add a small random jitter". "Ignoring Retry-After and continuing to send requests may result in a temporary ban." Also `503 ServerOverloaded` with `Retry-After` [19] | Nothing | The gate remembers "not before" and refuses to send earlier. User sees "The lyrics service is busy. Try again in a moment." |
| 5 | "send requests sequentially", with "a short delay between requests (200–500 ms), especially for batch operations like scanning a full music library" [19] | Nothing | No library-wide fetching in the first online version; if ever added, sequential with that delay |
| 6 | `GET /api/get`: `track_name` and `artist_name` required; `album_name` optional, "recommended"; `duration` optional, in seconds, "must be between 1 and 3600" [19] | `Track` has title, artist, album and duration in milliseconds. Unknown names are replaced by the placeholders "Untitled", "Unknown artist", "Unknown album" when tracks are read | Never send a placeholder: with no real artist, skip `get` and use search on the title. Round the duration to seconds; leave it out above 3600 |
| 7 | "LRCLIB will attempt to provide the lyrics only when the duration matches the record in LRCLIB's database, or at least with a difference of ±2 seconds" [19] | Duration from the media index, and the player's own once the file is open (`PlaybackState.durationMs`) | Prefer the player's figure when available. A miss here is normal: fall through to search |
| 8 | `404 TrackNotFound` when nothing matches; "Missing tracks can be picked up by the background lyrics fetching service and may become available in a later request" [19] | Nothing | Remember the miss with its date so the same question is not asked on every play. User sees "No lyrics found" with "Search by hand" and "Paste lyrics" |
| 9 | `GET /api/search`: "At least ONE of the two parameters, q OR track_name, must be present"; "a maximum of 20 results and does not support pagination" [19] | Nothing | Used when `get` misses and for the manual search screen |
| 10 | `GET /api/v2/search` (beta) returns the same matches without lyrics text; the text is then fetched with `GET /api/get/{id}`. Its response shape "may change while it is being tested" [19] | Nothing | Start with v1 search; move to v2 only when it is declared stable |
| 11 | Record fields: `id` ("unique, stable"), `trackName`, `artistName`, `albumName`, `duration`, `instrumental`, `hasWordSync`, `plainLyrics` (null for instrumentals), `syncedLyrics` ("LRC-formatted lyrics with line timestamps"), `lyricsfile` (YAML) [19] | Nothing | Store `id`, both texts, the flags and the date. `instrumental: true` is an answer, shown as "Instrumental" |
| 12 | "Always check the status code and Content-Type before assuming the body is JSON"; malformed queries get a plain-text answer; rejections at the network edge "are not guaranteed to be JSON" [19] | Nothing | Decide on the status code first; parse only `application/json` |
| 13 | Errors: `400 ValidationError`, `401` for a wrong `Lrclib-App-Id` or key, `404`, `429`, `500 UnknownError` ("try again later"), `503` [19] | Nothing | One plain sentence per class of error, in the lyrics view; never a toast over the music |
| 14 | Registration is optional. A client-side app would send the public `Lrclib-App-Id` header, which "is not a secret, so it is safe to ship in a client" [19]. Registering needs an email address, a permanent choice of access model, an application name that "appears on your public authorization document", and the platforms [23] | Nothing | Optional. See the disagreement below and decision 6.3 |
| 15 | API terms, 2: "Honor Retry-After, limit concurrent requests, cache results where appropriate, and follow the API documentation. Do not evade limits, disrupt the service, or submit deliberately false or abusive content" [20] | The app already keeps its own SQLite databases and files | A lyrics store (section 4.3). Caching is what the provider asks for |
| 16 | API terms, 3: "This permission covers use of the LRCLIB API only. Lyrics may be protected by third-party copyright. You are responsible for obtaining any rights required for your use, display, distribution, or other processing of lyrics and for complying with applicable law" [20]. Site terms, 4, say the same and that "LRCLIB does not claim ownership of third-party lyrics" [21] | Nothing | Cannot be met by code. Owner's decision 6.1 |
| 17 | API terms, 5 and 6: service "provided as available"; LRCLIB "may suspend registration or withdraw this permission" [20] | Not applicable | The feature must keep working with the provider gone: saved lyrics still show, and the switch can simply stay off |
| 18 | What the provider records: "Our servers and proxy may record standard request information such as your IP address, browser or client user agent, the requested URL, and the time of the request" [22]. The requested URL contains the title, artist, album and duration | No consent screen, no settings switch, no privacy text | Section 4.4 |
| 19 | Publishing and flagging lyrics need a proof-of-work token from `POST /api/request-challenge`, valid 5 minutes, one use [19] | Not applicable | Not used. Mellow only reads |

Two points where the provider's own pages disagree:

- Does registration raise the limits? The documentation says a registered client-side
  application gets about 180 requests a minute per IP [19]. The API terms say
  "Registration does not grant higher rate limits" [20], and the developer portal says
  registration "currently provides no additional rate limits" [23]. Plan for the
  unregistered figures.
- Are searches made through the API logged with their terms? The privacy policy says that
  on the website "the query is sent to the LRCLIB API. A copy is also sent to our
  search-analytics service", and that "Search terms may be shown publicly in suggestions
  and popular-search lists" [22]. It reads as a description of the website, not of API
  calls from an app, but the text does not say so outright (unverified).

Not found in any LRCLIB page: a statement that its lyrics are licensed from publishers.
The database is filled by contributors and by "the background lyrics fetching service"
[19]; the terms push the rights question to the developer (row 16).

### 2.5 Musixmatch

Read in full on 5 December 2026: getting started, API methods, content restrictions,
views tracking, implementation guidelines, the go-live checklist, the reference pages of
the matcher and lyrics calls, the API Terms of Service (dated 24 June 2025) and the
pricing page.

| # | Requirement (source) | What Mellow has | Gap |
|---|---|---|---|
| 1 | A paid plan. Basic 49 USD a month: "500 lyrics calls / day", "Static lyrics"; not included: "Time-synced lyrics", "Lyrics caching". Grow 199 USD: adds time-synced lyrics. Scale 499 USD. Enterprise "starting from $2,000/mo": the only plan with "Lyrics caching" [35]. No free plan is listed | Nothing | A monthly bill for a free app |
| 2 | An API key in every call, as the `apikey` query parameter [26][27]. The terms require the holder to "keep confidential all passwords received from Musixmatch including the API Authentication Key" [34] | Nothing | A key inside an APK is not confidential. Mellow would need its own server to hold it |
| 3 | Licence "solely (unless otherwise agreed in writing between you and us) for non-commercial purposes" [34] | Mellow is free today | Fine now; closes the door on ever charging |
| 4 | "obtain the prior written approval of Musixmatch before making web pages which contain Musixmatch Data accessible to the public" [34] | Not applicable | Wording is about web pages; whether an app needs approval is not stated (unverified) |
| 5 | "you are required to track the lyrics usage/views": the `script_tracking_url` or the `pixel_tracking_url` image must be loaded whenever content is displayed [29] | Nothing | A network call on every display. With no connection the lyrics could not be shown compliantly |
| 6 | "every time a lyrics is present in a page the lyrics_copyright field must also be clearly visible" [29][31] | Nothing | A copyright line under the lyrics |
| 7 | "Add the 'Lyrics powered by' image provided by Musixmatch and link it to the backlink_url field" [31]; "credit Musixmatch and include links to the Site each time you use the Musixmatch Data" [34] | Nothing | Third-party logo inside the glass interface |
| 8 | "Implement the country restrictions you receive within every copyrighted content": a restricted lyric comes back with an empty body and "Unfortunately we're not authorized to show these lyrics." [28][31] | Nothing | A per-country empty state |
| 9 | No caching below the enterprise plan [35]. On termination "you must delete all Musixmatch Data obtained from the API" [34] | Nothing | Conflicts with an offline player |
| 10 | Must not "use Musixmatch Data in connection with any marketing, karaoke, video games" and must not "incorporate or fix Musixmatch Data into new audio or audiovisual works" [34] | Not applicable | A highlighted sing-along view may count as karaoke under these default terms (unverified; the provider sells time-sync on paid plans, so it would need asking) |
| 11 | Matching: `matcher.lyrics.get` needs `q_track` and `q_artist`, or `track_isrc` [32]; "The most effective match is possible using the ISRC" [30]. For synced lyrics, `f_subtitle_length` with `f_subtitle_length_max_deviation`, and "Choose the one that most closely matches your track's duration" [30][33] | Title, artist and duration. No ISRC: Mellow never reads that frame | ISRC would need reading from the file's tag |
| 12 | Status codes in the answer: 200, 400, 401, "402 The usage limit has been reached", 403, 404, 405, 500, 503 [27] | Nothing | Error mapping |
| 13 | "Disable the 'copy and paste' function of web traffic from Japan" [31] | Not applicable | Web only as written |

Verdict: properly licensed, and for exactly that reason not realistic here. The cheapest
plan with synced lyrics is 199 USD a month, lyrics may not be kept on the phone, a secret
key forces a server, and every display must report to the provider.

### 2.6 Genius

The documentation (`docs.genius.com`) and the terms (`genius.com/static/terms`) refuse
automated reading, so neither was read in the original. What could be established:

- The API requires a token. An unauthenticated call to `api.genius.com/search` answers
  `401` with "This call requires an access_token. Please see:
  https://genius.com/developers" [36].
- The API does not return lyrics text. This comes from second-hand sources: the
  documentation of a well-known client library says Genius "won't allow you to re-use
  their lyrics without explicit licensing" and that it "shouldn't come as a surprise if
  they don't provide lyrics in calls to the API"; the library gets the text by reading the
  song's web page, and states: "Scraping the lyrics in this way violates Genius' terms of
  service" [37].

Verdict: no. The official route gives links, not lyrics, and the unofficial route is
against the site's terms by the account of the people who do it. The owner should read
the two pages in a browser before relying on any of this (unverified in the original).

### 2.7 NetEase Cloud Music, QQ Music, Kugou

No public documentation of a lyrics API for outside developers was found for any of the
three. What exists are endpoints observed by the community, for example a NetEase call
that takes a song id and returns an `lrc` object and a `tlyric` object (a translation),
according to several open client libraries (unverified; not called for this document).
The best-known open wrapper for the NetEase endpoints was archived by its owner; its last
push was in February 2024 [38]. The reason is not stated in what was read. NetEase's
service terms are published as a script-driven page and could not be read (unverified).

Verdict: no. Coverage of Chinese, Japanese and Korean songs with translations is the
attraction, but there is no documented permission, no stability, and no terms that could
be checked.

### 2.8 Others looked at

- LyricFind: a licensed aggregator that sells by contract. A partner page (seen only as a
  search excerpt) says its API is free for development under an evaluation licence and
  that commercial use goes through its terms and sales team [40]. Its own site refused
  automated reading (unverified). Not realistic for a free app.
- lyrics.ovh: `GET https://api.lyrics.ovh/v1/{artist}/{title}` returns `{ "lyrics": ... }`
  or a 404. Plain text only. Its own README says that LRCLIB is asked first and other
  sites after that [39]. It adds nothing over asking LRCLIB directly.
- Apple Music and Spotify: no public lyrics endpoint is known for third-party apps (not
  checked for this document; unverified).
- Vagalume (Brazil): has a public API; its documentation answered with a server error on
  the day (unverified).
- "lrcmux": listed among the default sources of the beets lyrics plugin [41]. Not
  assessed.

### 2.9 Lyrics the user supplies

Not a provider, but a source with the highest priority, and the remedy for every wrong or
missing result: paste text, edit it, pick a `.lrc` or text file with the system picker,
or mark a song "Instrumental, do not look again". Requirements: a multi-line editor (the
design system's `TextField` is single-line today), the system picker (already used for
backups), and a place to keep the result (section 4.3).

### 2.10 Matching a local track to an online record, and judging the result

How careful tools do it, from their own documentation and code:

- LRCLIB's own rule: title and artist required, album recommended, and the duration within
  ±2 seconds [19].
- Musixmatch's advice: ISRC first; otherwise artist and title, "ranking the most effective
  result by popularity"; for synced lyrics, "Choose the one that most closely matches your
  track's duration" [30].
- The beets library manager, whose lyrics plugin is the most worked-out open example found
  [41][42]:
  - It asks LRCLIB's search first and its exact `get` second, with this note in the code:
    "I found that the /get endpoint sometimes returns inaccurate or unsynced lyrics, while
    search yields more suitable candidates."
  - A candidate is valid only if it has something to offer (text, or the instrumental
    flag) and its duration is within 5 percent of the track's (`DURATION_DIFF_TOLERANCE =
    0.05`).
  - Synced text is accepted "only when the final timestamp fits duration".
  - Among valid candidates, those with synced lyrics come first, then the smallest
    duration difference.
  - It generates alternative queries: the artist without "featuring" names; the title
    without "a parenthesized suffix" ("Common examples include (live), (remix), and
    (acoustic)"), without featured artists, without the part after a colon; both halves of
    a title joined by " / "; and the artist's sort name "to help in cases where artist
    name includes special characters or is in a non-latin script". Various-artists names
    are skipped.
  - For sources other than LRCLIB it compares artist and title by a string distance with
    a default threshold of 0.11 [41].
  - "Instrumental" is recorded as its own state rather than as missing lyrics [41].

Proposed for Mellow, in this order, stopping at the first acceptable result:

1. Exact `get` with the names as the user sees them (their own edits included), album and
   duration. Accept only if the record has text or is instrumental.
2. Exact `get` with the cleaned title and the main artist only (rules in section 3.7).
3. Search with the cleaned title and artist. Keep candidates whose duration is within
   2 seconds, or 5 percent for long tracks; prefer synced; then closest duration; reject a
   synced text whose last time tag lies beyond the track's end.
4. Nothing acceptable: remember the miss, show the manual actions.

Quality controls for the user, all of them needed because a community database contains
duplicates and junk (seen in the test, section 2.4):

- "Wrong lyrics?" opens the list of candidates with title, artist, album, duration and
  whether each is synced; choosing one replaces the saved result.
- A manual search box, prefilled, for when titles differ too much.
- A per-song timing adjustment, in steps of 100 ms, for lyrics made for another master.
- "Instrumental" and "No lyrics" as choices that stop further lookups for that song.
- The source is always named under the text ("From the file", "From a .lrc file", "From
  LRCLIB", "Entered by you").

## 3. The many-languages problem

Once text is a correctly decoded Kotlin string, Android handles nearly every script by
itself. The work is in three places: getting the bytes decoded right, telling the layout
which way a line runs, and matching names across scripts.

### 3.1 Bytes to text: encodings in tags and `.lrc` files

What goes wrong:

- A tag declares ISO-8859-1 (byte $00) but holds a legacy code page: Windows-1256 for
  Arabic, Windows-1251 for Cyrillic, GBK or Big5 for Chinese, Shift_JIS for Japanese. Old
  taggers did this routinely (unverified, from experience); the result decodes to rows of
  accented Latin letters.
- A tag declares "Unicode" (byte $01) with no byte order mark, although the specification
  says such strings "must begin with the Unicode BOM" [3].
- An `.lrc` file declares nothing at all [11]. It may be UTF-8 with or without a mark,
  UTF-16 with a mark, or any legacy code page.

How to handle it, in order, stopping at the first that fits:

1. Vorbis comments and MP4 text are UTF-8 by specification or by parser [4][6]. Decode as
   UTF-8.
2. A byte order mark at the start decides (UTF-8, UTF-16 little or big endian).
3. An ID3 encoding byte of $01, $02 or $03 is believed. For $01 without a mark, try
   little endian first (unverified which is commoner; check the result as in step 5).
4. Bytes that are valid UTF-8 throughout and contain at least one multi-byte sequence are
   UTF-8, whatever the tag claims. Legacy code-page text almost never passes this test by
   accident.
5. Otherwise use the platform's ICU character set detector (`android.icu.text.
   CharsetDetector`; the `android.icu.text` package is available from API 24, the class's
   own level was not confirmed, unverified). It recognises, among others, "windows-1256:
   Arabic", "ISO-8859-6: Arabic", "windows-1251: Russian", "Shift_JIS: Japanese",
   "GB18030: Chinese", "Big5: Traditional Chinese", "EUC-KR: Korean", "windows-1255:
   Hebrew", "windows-1252" for western European languages [48]. Its own guide warns: "This
   is, at best, an imprecise operation using statistics and heuristics", and "detection
   works best if you supply at least a few hundred bytes of character data that's mostly
   in a single language" [48]. Lyrics are usually long enough; a three-line file is not.
   Strip the time tags before detecting so that digits and brackets do not dilute the
   sample.
6. Always offer "Wrong characters? Choose encoding" on lyrics that came from a file, with
   a short list (UTF-8, Windows-1252, Windows-1256, Windows-1251, GB18030, Big5,
   Shift_JIS, EUC-KR) and a live preview. Remember the choice for that song.

After decoding: normalise line ends, drop a leading mark, and store the text in one
canonical form (NFC) so comparisons are stable.

Where Mellow stands: nothing reads lyric bytes yet, so nothing is wrong yet. The gap is
the decoder itself, the override screen, and a column to remember the chosen encoding.

### 3.2 Right-to-left lyrics in a left-to-right app

The rule the platform follows is the Unicode Bidirectional Algorithm. A paragraph's
direction is found like this: "In each paragraph, find the first character of type L, AL,
or R"; "If a character is found in P2 and it is of type AL or R, then set the paragraph
embedding level to one"; otherwise zero. A higher-level protocol may "Override P3, and set
the paragraph embedding level explicitly" [43].

Compose exposes that choice as `TextDirection`: `Content` "Resolves direction using the
first strong directional character according to the Unicode Bidirectional Algorithm";
`ContentOrLtr` does the same and "Falls back to Left-to-Right if no strong directional
characters are found" [44].

Where Mellow stands:

- The app sets `android:supportsRtl="false"`, which means "your layouts are always
  left-to-right" [18], and the main activity pins the layout direction to left-to-right on
  purpose, because parts of the interface are drawn by hand. Both can stay. Lyrics do not
  need the layout mirrored; they need each line of text to know its own direction.
- The design system's `Text` passes no direction. In Compose's source, an unspecified
  text direction under a left-to-right layout resolves to plain left-to-right [45]: an
  Arabic line is then shaped correctly but is treated as a left-to-right paragraph, so it
  hugs the left edge and its punctuation and any Latin words inside it can land on the
  wrong side. The Compose guide describes the default differently ("Right edge of the
  Text container for right-to-left alphabets such as Arabic or Hebrew") [46]. Source and
  guide disagree; one look at an Arabic title on the phone settles it. If the source is
  right, song titles and artist names in Arabic or Hebrew are already affected today.

How to handle it:

- Each lyric line is its own paragraph with `TextDirection.Content`. An Arabic line then
  runs right to left and a French line in the same song runs left to right.
- Alignment: centred lyrics avoid the question entirely. If lines are aligned to an edge,
  use `TextAlign.Start`, which the guide recommends over left and right because start and
  end "resolve to the right edge of the Text composable depending on the preferred
  language text orientation" [46].
- Mixed lines (an Arabic line with a Latin brand name, or "(feat. X)" after an Arabic
  title) are ordered correctly by the algorithm once the paragraph direction is right. For
  strings assembled by the app, such as "Title · Artist", wrap each inserted part in the
  isolate characters: FSI, "Treat the following text as isolated and in the direction of
  its first strong directional character", closed by PDI [43].
- Word-by-word highlighting must not assume that progress moves left to right. Ask the
  laid-out text for the area of a character range and fill that, so the fill follows the
  script.
- The same one-line change (`TextDirection.Content`) fixes titles and artists across the
  app.

### 3.3 Chinese, Japanese, Korean, Thai and line breaking

- Lyrics are short lines, and most fit the width. When a line wraps, Compose's line
  breaker follows rules "defined based on locale". The presets are `Simple`, `Heading`
  ("looser breaking rules. Recommended for short text, such as titles") and `Paragraph`.
  The `Strictness` and `WordBreak` settings "were designed specifically for CJK
  languages"; with `WordBreak.Phrase`, "Line breaking is based on phrases" [46]. For
  lyrics, `LineBreak.Heading` is the fitting preset; phrase breaking is a refinement for a
  later phase.
- Chinese and Japanese share code points for characters that are drawn differently in
  each country. Compose's text style has a locale list, "used to select region-specific
  glyphs" [45]. A line that contains kana can be marked Japanese, one with hangul Korean;
  a line of Han characters alone cannot be told apart reliably and should follow the
  phone's own language order. This is a refinement, not a first-version need.
- Thai, Lao and Khmer are written without spaces between words. Breaking them needs a
  dictionary, which the platform's ICU supplies (unverified for this document). Nothing
  for the app to do except not to break lines by hand.
- Never cut a string by counting `Char`s. Emoji, combining marks and many Indic
  characters span several. Anything that slices text (a word highlight, an ellipsis)
  should work on the laid-out text or on grapheme boundaries.

### 3.4 Fonts and missing glyphs

Mellow ships one font, Figtree, which is a Latin design. Android's text renderer has two
fallback mechanisms: "The custom font fallback is a simple ordered list. The text renderer
tries to see if it can render a character with the first font and if that font does not
support the character, try next one and so on"; and "The system font fallback is a system
pre-defined fallback chain. The system fallback is processed only when no matching font is
found in the custom font fallback" [47].

So an Arabic or Chinese line set in Figtree is drawn with the phone's system font for
that script. That this path is taken for a Compose font family built from a resource file
follows from Compose using the platform's typefaces, and was not tested (unverified; one
look at an Arabic title on the phone confirms it).

Consequences to plan for:

- Mixed looks: Latin words in Figtree and other scripts in the system font will differ in
  weight and height. Line height has to be generous enough for Arabic marks, Thai tone
  marks and Devanagari; Figtree's tight metrics are not. Give lyric lines their own text
  style with more leading rather than reusing `body`.
- Weights: Figtree is used at 500 to 800. System fonts for other scripts may have only
  regular and bold. Emphasise the current line with colour and opacity, not weight alone.
- Negative letter spacing, which the type scale uses, must be zero for lyrics: it breaks
  Arabic joining and crowds CJK.
- A script the phone has no font for shows empty boxes. Rare on current phones; nothing
  sensible to do in the app beyond not shipping 20 MB of fonts.

### 3.5 Romanisation and transliteration

What exists on the phone: ICU's `Transliterator`, which "transliterates text from one
format to another", for example "a Russian to Latin transliterator changes Russian text
written in Cyrillic characters to phonetically equivalent Latin characters. It does not
translate Russian to English!" [50]. It is part of Android from Android 10 (API 29)
according to the platform's ICU guide, which also warns that the set of available ids
varies between releases and devices, so the app must check `getAvailableIDs()` (read as a
search excerpt; unverified in the original). ICU lists conversions between Latin and
Arabic, Armenian, Bopomofo, Cyrillic, Georgian, Greek, Han, Hangul, Hebrew, Hiragana,
Indic scripts, Jamo, Katakana, Syriac, Thaana and Thai, and cautions: "Standard
transliteration methods often do not follow the pronunciation rules of any particular
language in the target script" [49].

Honest quality, by script (general knowledge of how these systems work, not measured;
unverified):

- Cyrillic, Greek, Korean hangul, Japanese kana: rule-based and readable.
- Chinese: gives pinyin, but characters with several readings are guessed.
- Japanese with kanji: wrong. The Han rules give Chinese readings; real Japanese readings
  need a dictionary-based analyser of several megabytes.
- Arabic and Hebrew: poor. Short vowels are not written, so the Latin output is a
  consonant skeleton.

Cost: none in money, none in app size, works offline, Android 10 and later only.

Is it worth it? Not in the first versions. Later, as a per-song switch ("Show Latin
letters") offered only for the scripts in the first bullet. For Arabic, the owner's
likely case, it would produce text nobody wants to read. The better source of a
romanised version is the lyrics database itself, where romanised versions of popular songs
are often separate records (unverified), reachable through the manual candidate list.

### 3.6 Translation

- On the phone: ML Kit's translation supports "more than 50 different languages" and
  states that "On-device translation is intended for casual and simple translations";
  translation between two non-English languages goes through English. It works by
  "dynamically downloading and managing language packs" [51]. Its terms require following
  Google's translation attribution rules and restrict use to phones, tablets and
  computers [51]. It would add a Google library and model downloads to an app that has
  neither.
- In the cloud: paid per character at the large providers (prices not checked for this
  document; unverified), needs a key and therefore a server, and sends whole lyrics off
  the phone.
- From the lyrics providers: Musixmatch sells curated translations on its paid plans
  [35]; NetEase is reported to return community translations (unverified).
- From files: some `.lrc` files carry a translation as a second line with the same time
  tag (unverified convention). Showing two lines that share a time tag as a pair costs
  little and involves no service.

Is it worth it? Machine translation of lyrics is weak exactly where lyrics are hard
(idiom, wordplay), costs money or a large dependency, and turns one copyrighted text into
two. Leave it out. Support paired lines from files in the language phase.

### 3.7 Matching when titles are in other scripts or carry extra words

Two different problems.

Extra words. Titles such as "Song (feat. X)", "Song - Remastered 2011", "Song (Live)",
"Song [Official Video]", and artists such as "A feat. B", "A & B", "A, B". The remedy is
the list of alternative queries in section 2.10: try the title as it is, then without a
trailing bracketed part, without featured artists, without a " - ..." suffix made of words
like remaster, version, edit, live, mono, stereo; try the first artist alone. Each
alternative costs a request, so stop at the first acceptable answer and keep the list
short.

Different scripts. The file says "فيروز" and the database says "Fairuz", or the other way
round. No rule converts one into the other reliably (section 3.5). What does help:

- Compare names in a folded form: Unicode compatibility normalisation with case folding
  (NFKC), punctuation and spaces collapsed, and for Arabic the usual foldings (remove
  tatweel and vowel marks, unify the forms of alef, of yeh and alef maksura, and teh
  marbuta with heh). The Arabic foldings are common practice in search software and were
  not taken from a cited source (unverified).
- Rely on duration when names disagree. beets does exactly this for LRCLIB: its name
  distance threshold does not apply there, because that source is matched on duration
  [41]. A candidate found through a title search whose
  duration is within two seconds is very likely right even when the artist is spelled in
  another script.
- Search by title alone when the artist finds nothing, and the other way round.
- In the test, LRCLIB held Arabic records under the Arabic artist name (section 2.4), so
  a file tagged in Arabic has a fair chance as it is.
- Let the user fix it: the manual search box (section 2.10), which accepts either script.

Where Mellow stands: `Track` has the title, artist, album and duration that matching
needs. It has no ISRC, no year, no track number and no sort names; none is required for
LRCLIB. The user's own corrections to names (kept in the song-edits database and laid over
the file's values) should be tried first, since a person fixed them, and the file's values
second.

## 4. What the app lacks today

### 4.1 The flow from end to end

| Step | What has to exist | What exists | Gap |
|---|---|---|---|
| The user opens the player on a song | A lyrics control and a lyrics view | The player has a top bar with two buttons, the cover with titles, the spectrum and the controls panel. No lyrics control, no lyrics view | Yes |
| The player asks for this song's lyrics | A lyrics repository reachable from the player | `PlayerViewModel` receives only `PlaybackController`; `:feature:player` does not depend on `:core:data`; `AppContainer` has no lyrics entry | Yes |
| Saved lyrics are looked up | A store keyed so that it survives re-indexing | SQLite is used for playlists and song edits; nothing for lyrics | Yes |
| The file is read (tag, then sibling `.lrc`) | Tag readers, path lookup, per-version access rule, decoder | Path lookup exists. Readers, decoder and the Android 10 flag do not | Yes |
| If allowed, the provider is asked | Network permission, client, identification, rate gate, matching, consent, switch | None of these | Yes |
| The provider answers | Status-first parsing, candidates ranked, instrumental and miss states | Nothing | Yes |
| The result is stored | Store with source, record id, date, offset, encoding choice | Nothing | Yes |
| The lyrics are shown, in step | Parser output, position, auto-scroll, tap to seek | `PlaybackController.position` (sampled every 60 ms while playing) and `seekTo` exist | View and logic |
| Something fails | A place and words for each failure | A toast component and sheets exist in the design system | Wording and states |
| The user corrects it | Candidate list, manual search, paste, pick file, offset, "instrumental" | System file picker is used for backups; `TextField` is single-line | Yes |

### 4.2 Synced lyrics on screen

The timing model. Each line starts at its time tag and lasts until the next line's tag;
tags are in hundredths of a second [11]. That is all a line-synced file says: there are no
end times, so a long instrumental passage looks like a very long last line unless the
file marks it with an empty line.

Keeping the highlight in step.

- Parse once into a list sorted by start time. For a position, the current line is the
  last one whose start is not after the position: a binary search, redone from scratch
  after a seek.
- The position is already available. `PlaybackController.position` samples the player
  every 60 ms while something collects it, and the player screen collects it only while
  visible. Sixty milliseconds is finer than the hundredths in the file are accurate.
- Apply the file's offset and the user's per-song adjustment before the search.
- Compose's guidance for a value that changes often but matters rarely: "Derived state
  lets you tell Compose which changes of state actually should trigger recomposition"
  [52]. Derive the current line index from the position, so the list recomposes when the
  line changes (every few seconds) and not on every sample.
- Scrolling: a lazy column with stable item keys ("Providing a stable key for each item
  lets Compose avoid unnecessary recompositions" [52]), brought to the current line with
  an animated scroll that places it about a third of the way down. When the user drags
  the list, stop following for a few seconds, then resume.
- Tap a line to seek: call `seekTo` with the line's start. Already possible.

Word-level timing. Needs word times (A2 tags in a file, or LRCLIB's YAML form [24]) and a
different drawing technique: the current line is redrawn every frame with a fill that
advances through the word being sung. The guidance is to keep such work out of
composition: "When you are passing frequently changing State variables into modifiers, you
should use the lambda versions of the modifiers whenever possible", so that "Compose can
skip the composition and layout phases entirely" [52]. It also needs a position smoother
than one sample per 60 ms, interpolated between samples on each frame. Cost: one line of
text redrawn per frame, which is small, but it is the one part that is easy to get wrong
and stutter. Later phase.

What it costs to do smoothly here. Mellow's player already draws a lit background, glass
and a live spectrum. Lyrics add a scrolling list of plain text on top. Keep lyric lines
free of per-line glass or blur; change emphasis with colour and opacity in the draw phase;
keep the list off screen entirely while the lyrics view is closed, the way the player
already stops all work when `visible` is false. With that, line-synced lyrics are cheap.

Small things that decide whether it feels right: keep the screen on while synced lyrics
are showing and music plays (nothing in the app does this today); do not auto-scroll plain
lyrics; show the next line dimmed so the eye can run ahead; leave the transport controls
reachable.

### 4.3 Storage, offline and backup

- Where: a third SQLite database next to `playlists.db` and `song-edits.db`, in the same
  plain style. Lyrics are a few kilobytes each; five thousand songs come to tens of
  megabytes at most.
- What to store per song: the text (plain and synced), the source, the provider's record
  id and the date for online results, the flags (instrumental, not found and when), the
  user's timing adjustment, a chosen encoding for file lyrics, and whether the user
  entered or chose it by hand.
- What not to store: lyrics read from the file or from a sibling `.lrc`. They are read
  again on demand and kept in memory while the song is on; the file is the truth.
- The key. The id the phone gives a track is not permanent: the data layer already notes
  that it "can come to name a different file if Android rebuilds its index". Store the id
  together with a signature (normalised title, artist, album, duration in seconds), check
  the signature on every read, and fall back to finding a row by signature. The backup
  file already identifies songs this way.
- Offline: once saved, lyrics show with no connection. Misses are remembered too, with a
  date, and asked again only after a while or when the user asks.
- Backup. The manifest sets `allowBackup="false"`, so "no backup or restore of the
  application is ever performed" by the system [18]. Lyrics leave the phone only through
  Mellow's own backup file, which is at format version 2 and knows playlists and song
  edits. Lyrics the user typed or chose exist nowhere else and belong in it (a version 3);
  fetched lyrics can be fetched again and would put copyrighted text into a file the user
  may share (decision 6.8).
- Writing lyrics into the audio file. Possible for MP3 with the existing safe-write
  machinery (copy, write, verify, replace), as one more USLT frame. Against it: every
  write needs the user's approval on Android 11 and later, is impossible in this app on
  older versions, changes the file for every other program and sync tool, cannot be taken
  back, and for fetched lyrics copies third-party text into the user's files. Not in the
  first phases (decision 6.7). Writing a sibling `.lrc` instead is restricted too: the
  platform lets an app create subtitle files only under the Music and Movies folders [17].

### 4.4 Privacy and legal

What leaves the phone on an online lookup: the song's title, artist, album and duration,
inside the address of an HTTPS request to one host; the phone's IP address; the app's name
and version in the `User-Agent`; the time. No account and no device identifier. The
provider says its "servers and proxy may record" the IP address, user agent, requested
address and time, used "to operate the service, diagnose problems, and prevent abuse", and
that it does "not sell personal information" [22]. Over time such requests describe what a
person listens to.

Consent and an off switch.

- Off by default. The first time the user asks for an online search, one screen says in
  plain words what is sent, to whom and why, and asks. Google Play's rule for data use
  that "may not be within the reasonable expectation of the user" is a disclosure inside
  the app that describes the data being accessed or collected and explains how it will be
  used or shared, followed by consent given through a clear affirmative action [54]. A
  local music player suddenly contacting a server is such a case, and the same screen is
  simply the decent thing to do outside any store.
- A switch in Settings ("Look up lyrics online"), a second one for looking up
  automatically rather than on request, and "Delete downloaded lyrics".
- Never look up a whole library in the background by default.

Copyright. Lyrics are protected works in general, and the publishers' associations have
gone after unlicensed lyric sites: the US Music Publishers Association "launched a legal
campaign against such websites in December 2005", and a US federal court ordered one
network "to cease operating four sites offering unlicensed song lyrics"; licences are said
to be obtainable "through one of the two aggregators: LyricFind and Musixmatch" (that last
sentence carries a "citation needed" mark in the article) [57]. Musixmatch states on its
own API site that showing lyrics "without a valid license can result in rejection or
removal from the App Store" [35], which is a seller's statement but shows where the risk
is seen. LRCLIB's terms leave the rights with the developer [20]. In short:

- Showing lyrics already in the user's file, in a sibling file, or typed by the user is
  the app displaying the user's own material. No lyrics are distributed by Mellow.
- Fetching from LRCLIB and displaying to the one user who asked is what many open players
  do; it is not licensed, and nobody found here says it is. The risk for a small free app
  distributed outside the stores is low and not zero. This is not legal advice.
- Things that would raise the risk: bundling lyrics in the app, running a server that
  redistributes them, sharing or exporting fetched lyrics, charging for the feature.

What app stores expect.

- Today Mellow is published as a signed APK through GitHub releases (the release
  workflow); no store reviews it.
- Google Play, if it ever goes there: "Collect means transmitting data from your app off
  a user's device", and "Even developers with apps that do not collect any user data must
  complete this form" and "provide a link to their privacy policy" [53]. Which data type a
  lyrics lookup falls under (candidates: "In-app search history", or "Files and docs",
  defined to include "information about their files or documents such as file names") was
  not settled (unverified). Play's copyright policy says "We don't allow apps that
  infringe copyright" and gives no example about lyrics [55].
- F-Droid marks apps that "track you and/or report your activity to somewhere, either
  without your permission or by default" and apps that "promote or depend entirely on a
  proprietary network service" [56]. An opt-in lookup at an open-source service fits
  neither.
- A short privacy text in the repository and in Settings is needed in every case.

### 4.5 The gap list

Network

1. No `INTERNET` permission in any manifest (app, playback, data, widget were checked).
2. No HTTP client. Coil 3 is present as `coil-compose` only, with no network module.
3. No request gate: nothing to keep requests sequential, honour `Retry-After`, or back
   off.
4. No client identification: no recorded homepage, repository link or contact address to
   put in the `User-Agent`.

Data

5. No lyrics type in `:core:model` (lines, times, words, source, language).
6. No lyrics repository in `:core:data`, and no entry for one in `AppContainer`.
7. No store for lyrics; no key that survives the phone re-indexing its media.
8. The backup format (version 2) has no place for lyrics.
9. No reader for USLT or SYLT: `Mp3Tag` keeps frames opaque and private, refuses flagged
   tags and ID3v2.2, and handles MP3 only. Nothing reads FLAC or M4A tags.
10. `:core:data` has no Media3 dependency, and the retriever it would use is unstable API.
11. No text decoder for unknown or mislabelled encodings.
12. No LRC parser.
13. The manifest does not set `requestLegacyExternalStorage`, so a sibling `.lrc` cannot
    be read on Android 10.
14. Reading a sibling `.lrc` with the audio permission on Android 11 and later is verified
    in source only, not on a device.
15. Unknown names are replaced by "Untitled", "Unknown artist" and "Unknown album" when
    tracks are read; a lookup needs to know that these are placeholders.
16. No ISRC is read from files (only matters for providers that match by it).

Interface

17. No place on the player to open or show lyrics.
18. `PlayerViewModel` knows only the playback controller, and `:feature:player` does not
    depend on `:core:data`.
19. The design system's `Text` takes a plain string only (no styled spans, needed for
    word highlight and paired lines) and sets no text direction; with the layout pinned
    left-to-right, right-to-left text gets a left-to-right paragraph direction.
20. The type scale has no style suited to lyrics (leading, zero tracking).
21. `TextField` is single-line; there is no multi-line editor.
22. No Settings entries for lyrics; settings so far are appearance, equalizer, backup.
23. No wording or states for: no lyrics, instrumental, searching, offline, busy, wrong
    match.
24. Nothing keeps the screen on.

Process

25. No consent screen and no privacy text.
26. No tests at all. Parsers, the decoder and the matcher are the kind of code that fails
    quietly on unusual input.

## 5. A phased plan

Sizes are rough: working days for one developer who knows the codebase, and new Kotlin
lines including tests. The whole app is about 17,800 lines today.

### Phase 1: lyrics without a network (about 9 to 12 days, 2,200 to 3,000 lines)

Goal: every song that already has lyrics, in its tag or in a `.lrc` beside it, shows them,
synced when they are, in any language; and the user can add lyrics by hand to any song.
No permission is added.

1. Decide the questions in section 6 that this phase depends on (6.5, 6.6, 6.8).
2. Test on the phone, before writing the reader: an MP3 with an `.lrc` beside it in Music
   and in Download, and an Arabic title on the player (settles gap 14 and the disagreement
   in 3.2).
3. Model and parsers in pure Kotlin, with unit tests: lyrics type; LRC with multiple tags,
   offset, A2 words, tolerant of real files; USLT and SYLT payload decoders.
4. Text decoder: declared encoding, marks, strict UTF-8, ICU detection, override.
5. Embedded reader for MP3, FLAC and M4A through Media3's retriever.
6. Sibling `.lrc` reader with the per-version rule, and the manifest flag for Android 10.
7. Lyrics store and repository, wired in `AppContainer` and into the player.
8. Lyrics view on the player: plain and line-synced, auto-scroll, tap to seek, per-line
   direction, a lyrics text style, screen kept on, all states and wording.
9. By hand: paste and edit (multi-line editor), pick a file, timing adjustment, mark
   instrumental, choose encoding.
10. `TextDirection.Content` on titles and artists across the app, if the test in step 2
    shows the problem.

### Phase 2: online lookup, opt-in (about 5 to 7 days, 1,000 to 1,400 lines)

Goal: a song with no local lyrics can get them from LRCLIB when the user has agreed, and
keeps them.

1. Decide 6.1 to 6.4 first. Without a yes on 6.1 this phase does not happen.
2. `INTERNET` permission; a small client on the platform's HTTPS classes; `User-Agent`;
   the request gate with `Retry-After` and jitter; status-first parsing.
3. Matching: name cleaning and folding with unit tests; `get`, then search; ranking by
   duration and synced; instrumental and miss handling.
4. Consent screen, Settings switches, "Delete downloaded lyrics", privacy text.
5. "Wrong lyrics?": candidate list and manual search.
6. Source line under the lyrics.

### Phase 3: language polish (about 3 to 5 days, 500 to 800 lines)

1. Paired lines (original and translation that share a time tag).
2. Script-aware styling: locale hints for Japanese and Korean lines, phrase line breaking,
   tuned line heights per script.
3. "Show Latin letters" for Cyrillic, Greek, hangul and kana, on Android 10 and later.
4. Several lyric versions in one file (USLT frames in different languages): a switch.

### Phase 4: optional, each on its own

- Word-by-word highlight from A2 files and from LRCLIB's word-synced records (3 to 4
  days; the YAML form needs a small reader).
- Lyrics in the backup file, format version 3 (1 day).
- Saving lyrics into an MP3's tag on request, through the existing safe-write path (2 to 3
  days, MP3 only).
- Registering the app with LRCLIB and sending its app id (half a day, plus the owner's
  email address and a public app name).

### Left out, on purpose

- Musixmatch, Genius, LyricFind: cost, licence terms or no lyrics at all (2.5, 2.6, 2.8).
- NetEase, QQ, Kugou and any scraping of lyric websites: no permission that could be
  checked (2.7).
- Machine translation (3.6).
- Romanising Arabic, Hebrew, Chinese and Japanese kanji (3.5).
- Publishing or flagging lyrics on LRCLIB from the app.
- Fetching lyrics for the whole library in the background.
- Lyrics on the widget, the lock screen or a floating window.

## 6. Risks, and the decisions the owner has to make

### Risks

- Legal: fetched lyrics are unlicensed text; the provider's terms put the responsibility
  on the developer. Reduced by keeping the lookup opt-in, per user, never redistributed,
  and by the offline phase standing alone.
- One provider: LRCLIB is a free service run on donations, whose limits "may change at
  any time without notice" and which "may change, suspend, or discontinue any part of the
  service at any time" [19][21]. Its terms and privacy policy were revised the day before
  this research. Reduced by caching, by a provider boundary in the code, and by the
  feature being useful without it.
- Wrong matches: a community database has duplicates and junk. Reduced by duration checks
  and the correction tools; never fully removed.
- Device differences: reading a sibling `.lrc` rests on source code, not on a device test,
  and on the file being indexed.
- Encoding guesses fail on short texts. Reduced by the override.
- The identity of the app changes: today it has no network permission at all, which is a
  quality some users choose a player for.
- Media3's retriever is unstable API; the app pins Media3 at 1.8.0 for an unrelated
  reason, so a later upgrade may need this code touched.
- Track ids change when the phone rebuilds its index; lyrics attached to the wrong song
  would be worse than none. Reduced by the signature check.

### Decisions

1. Should Mellow go online for lyrics at all, knowing they are not licensed?
   Recommendation: yes, as an opt-in that is off by default, after phase 1 has shipped
   and proved useful on its own. If the answer is no, phases 1 and 3 still make a
   complete feature.
2. Which providers? Recommendation: LRCLIB only.
3. What identifies the app to LRCLIB? The provider requires a name, a version and "a link
   to its homepage or project page, or an email address". Recommendation: the public
   repository link if the repository is public; otherwise an address made for this
   purpose, not a personal one. Register the app later, when it has users beyond the
   owner.
4. Look up automatically or only on request? Recommendation: only when the user opens the
   lyrics view of a song that has none, and only for that song; a separate switch for
   "also when a song starts", off by default. Never the whole library.
5. Where do lyrics live on the player? Options: the cover area turns into lyrics at the
   press of a button, keeping the controls where they are; or a sheet that rises like the
   queue. Recommendation: the first, with a button beside the queue button.
6. Support sibling `.lrc` files on Android 10 by setting `requestLegacyExternalStorage`?
   Recommendation: yes. One manifest attribute, honoured only on Android 10.
7. Write lyrics into the audio files? Recommendation: no, keep them in Mellow's own
   store. Revisit as an explicit per-song action for MP3 in phase 4.
8. What goes into the backup file? Recommendation: lyrics the user typed or picked, with
   their text; for fetched lyrics only the provider's record id, so they can be fetched
   again, not the text.
9. Word-by-word highlight? Recommendation: later (phase 4). Line by line first.
10. Romanisation and translation? Recommendation: no translation. Latin letters later, and
    only for scripts where it reads well.
11. Will Mellow ever be published on Google Play? If yes, a privacy policy page and the
    Data safety form become necessary as soon as phase 2 ships, and the copyright
    question gets a reviewer. Recommendation: decide before phase 2, not after.
12. Keep the screen on while synced lyrics show? Recommendation: yes, only while music is
    playing and the lyrics view is open.
13. Add tests with this feature? The project has none. Recommendation: yes, for the
    parsers, the decoder and the matcher only; they are pure functions and cheap to test.

## 7. References

All pages were read on 5 December 2026 unless marked otherwise.

Formats

1. ID3v2.4.0 native frames (mirror of the id3.org specification).
   https://mutagen-specs.readthedocs.io/en/latest/id3/id3v2.4.0-frames.html
   Supports: USLT and SYLT definitions and layouts, time stamp formats, content types,
   "only one with the same language and content descriptor", newlines allowed.
2. ID3v2.4.0 main structure (same mirror).
   https://mutagen-specs.readthedocs.io/en/latest/id3/id3v2.4.0-structure.html
   Supports: the four text encodings and their terminators, "XXX" for unknown language,
   newline rule, unsynchronisation flag.
3. ID3v2.3.0 (same mirror). https://mutagen-specs.readthedocs.io/en/latest/id3/id3v2.3.0.html
   Supports: two encodings, mandatory byte order mark, ISO-639-2 language field, USLT
   (4.9) and SYLT (4.10) in version 2.3.
4. Ogg Vorbis I format specification: comment field and header specification.
   https://xiph.org/vorbis/doc/v-comment.html
   Supports: UTF-8 field contents, case-insensitive and repeatable field names, the list
   of proposed names (no lyrics field).
5. Media3 1.8.0, `Id3Decoder.java`.
   https://github.com/androidx/media/blob/1.8.0/libraries/extractor/src/main/java/androidx/media3/extractor/metadata/id3/Id3Decoder.java
   Supports: which ID3 frames are decoded, everything else becoming `BinaryFrame`,
   encoding byte 0 mapped to ISO-8859-1.
6. Media3 1.8.0, `MetadataUtil.java` (MP4).
   https://github.com/androidx/media/blob/1.8.0/libraries/extractor/src/main/java/androidx/media3/extractor/mp4/MetadataUtil.java
   Supports: `©lyr` parsed into a text frame with id "USLT".
7. Media3 1.8.0, `VorbisUtil.java`.
   https://github.com/androidx/media/blob/1.8.0/libraries/extractor/src/main/java/androidx/media3/extractor/VorbisUtil.java
   Supports: Vorbis comments exposed as `VorbisComment` key and value.
8. Media3 1.8.0, `Mp3Extractor.java`.
   https://github.com/androidx/media/blob/1.8.0/libraries/extractor/src/main/java/androidx/media3/extractor/mp3/Mp3Extractor.java
   Supports: all ID3 frames parsed unless `FLAG_DISABLE_ID3_METADATA` is set.
9. Media3 1.8.0, `MetadataRetriever.java` (exoplayer module).
   https://github.com/androidx/media/blob/1.8.0/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/MetadataRetriever.java
   Supports: the class, its builder and `retrieveTrackGroups()` exist in 1.8.0 and are
   unstable API.
10. Android Developers, "Retrieving metadata" (Media3).
    https://developer.android.com/media/media3/exoplayer/retrieving-metadata
    Supports: metadata without playback through the retriever.
11. Wikipedia, "LRC (file format)". https://en.wikipedia.org/wiki/LRC_(file_format)
    Supports: definition, time tag syntax, ID tags and offset, A2 word tags, history. The
    article carries notices that it needs more citations.

Android storage and manifest

12. Android Developers, "Access media files from shared storage".
    https://developer.android.com/training/data-storage/shared/media
    Supports: direct file paths from Android 11, the Android 10 opt-out, what the files
    collection shows.
13. Android Developers, "Storage updates in Android 11".
    https://developer.android.com/about/versions/11/privacy/storage
    Supports: the legacy flag ignored on Android 11 and kept for Android 10, limits of the
    folder picker, the warning about all-files access.
14. AOSP, `frameworks/base`, `mime/java-res/android.mime.types` (branches `main` and
    `android11-release`).
    https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/mime/java-res/android.mime.types
    Supports: the line `?application/lrc lrc`.
15. AOSP, MediaProvider, `util/MimeUtils.java` (`main` and `android11-release`).
    https://android.googlesource.com/platform/packages/providers/MediaProvider/+/refs/heads/main/src/com/android/providers/media/util/MimeUtils.java
    Supports: `application/lrc` listed as a subtitle type, giving the media type subtitle.
16. AOSP, MediaProvider, `AccessChecker.java` (`main`).
    https://android.googlesource.com/platform/packages/providers/MediaProvider/+/refs/heads/main/src/com/android/providers/media/AccessChecker.java
    Supports: an app with audio access sees audio, playlist and subtitle rows of the files
    collection.
17. AOSP, MediaProvider, `MediaProvider.java` (`android11-release`).
    https://android.googlesource.com/platform/packages/providers/MediaProvider/+/refs/heads/android11-release/src/com/android/providers/media/MediaProvider.java
    Supports: the same rule in Android 11; the path-open check and its comment; subtitle
    files may be created only under Music and Movies.
18. Android Developers, the `<application>` manifest element.
    https://developer.android.com/guide/topics/manifest/application-element
    Supports: meaning of `supportsRtl`, `allowBackup`, `requestLegacyExternalStorage`.

LRCLIB

19. LRCLIB API documentation. https://lrclib.net/docs (plain text: https://lrclib.net/docs.md)
    Supports: base address, required client identification, rate limits and `Retry-After`,
    throttling advice, every endpoint, parameter, field and error quoted in 2.4.
20. LRCLIB API terms of use, version 2026-09-30. https://lrclib.net/developers/terms
    Supports: permission to integrate, responsible use and caching, third-party rights,
    "Registration does not grant higher rate limits", suspension.
21. LRCLIB Terms of Use, updated December 4, 2026. https://lrclib.net/terms
    Supports: "free, open lyrics database", acceptable use, lyrics and copyright, service
    may change or stop.
22. LRCLIB Privacy Policy, updated December 4, 2026. https://lrclib.net/privacy
    Supports: what request information is recorded, search terms, no sale of personal
    information.
23. LRCLIB developer portal. https://lrclib.net/developers
    Supports: what registration asks for; "currently provides no additional rate limits".
24. LRCLIB, Lyricsfile format. https://lrclib.net/lyricsfile
    Supports: the YAML form with lines and optional words, each with start and end in
    milliseconds.
25. LRCLIB server source. https://github.com/tranxuanthang/lrclib
    Supports: open source, MIT licence, recent activity.
    Items 20 to 24 are pages drawn by script; their text was read from the site's script
    files.

Musixmatch

26. "Getting started". https://docs.musixmatch.com/getting-started
    Supports: key required, non-commercial notice, the two-call integration.
27. "API methods". https://docs.musixmatch.com/api-methods
    Supports: parameters and status codes.
28. "Content Restrictions (self-serve plans)". https://docs.musixmatch.com/content-restrictions
    Supports: restricted lyrics returned empty with a notice.
29. "Lyrics views tracking". https://docs.musixmatch.com/lyrics-views-tracking
    Supports: tracking required on display; copyright field must be visible.
30. "Implementation guidelines". https://docs.musixmatch.com/implementation-guidelines
    Supports: ISRC first, duration for synced lyrics, display rules.
31. "Checklist before going live". https://docs.musixmatch.com/checklist
    Supports: the go-live list, including the logo and backlink.
32. `matcher.lyrics.get` reference.
    https://docs.musixmatch.com/api-reference/lyrics-catalog/matcher-lyrics-get
    Supports: required parameters of the matcher.
33. `matcher.subtitle.get` reference.
    https://docs.musixmatch.com/api-reference/lyrics-catalog/matcher-subtitle-get
    Supports: length and deviation parameters for synced lyrics.
34. Musixmatch API Terms of Service, last updated 24 June 2025.
    https://about.musixmatch.com/apiterms
    Supports: every quoted clause in 2.5.
35. Musixmatch Pro API pricing. https://www.musixmatch.com/pro/api/pricing
    Supports: plan names, prices, daily limits, what each plan includes, the statement
    about app store rejection. The page is drawn by script; the figures were read from its
    script file.

Other providers

36. Genius API, live answer of `https://api.genius.com/search` without a token (5 December
    2026). Documentation https://docs.genius.com and terms https://genius.com/static/terms
    refused automated reading and were not read.
    Supports: a token is required. Nothing else.
37. LyricsGenius documentation, "How it works".
    https://lyricsgenius.readthedocs.io/en/master/how_it_works.html
    Supports (second-hand): the API gives no lyrics; reading the page violates the terms.
38. Binaryify/NeteaseCloudMusicApi. https://github.com/Binaryify/NeteaseCloudMusicApi
    Supports: the repository is archived; last push February 2024.
39. NTag/lyrics.ovh. https://github.com/NTag/lyrics.ovh
    Supports: endpoint, plain text answer, LRCLIB queried first.
40. Music Story, partner page on LyricFind (seen as a search excerpt only).
    https://developers.music-story.com/partners/lyricfind
    Supports (second-hand): evaluation licence, commercial use through sales.

Matching

41. beets, lyrics plugin documentation.
    https://beets.readthedocs.io/en/stable/plugins/lyrics.html
    Supports: sources, synced option, distance threshold 0.11, LRCLIB matched on duration,
    instrumental state.
42. beets, lyrics plugin source.
    https://github.com/beetbox/beets/blob/master/beetsplug/lyrics.py
    Supports: search before `get`, 5 percent duration tolerance, last-timestamp check,
    ranking, alternative queries.

Languages and text

43. Unicode Standard Annex #9, Unicode Bidirectional Algorithm.
    https://www.unicode.org/reports/tr9/
    Supports: rules P2, P3 and HL1; the isolate characters.
44. Compose, `TextDirection` reference.
    https://developer.android.com/reference/kotlin/androidx/compose/ui/text/style/TextDirection
    Supports: meaning of `Content`, `ContentOrLtr`, `ContentOrRtl`.
45. Compose source, `TextStyle.kt`.
    https://github.com/androidx/androidx/blob/androidx-main/compose/ui/ui-text/src/commonMain/kotlin/androidx/compose/ui/text/TextStyle.kt
    Supports: an unspecified direction resolves from the layout direction; the locale list
    selects region-specific glyphs.
46. Android Developers, "Style paragraph" (Compose).
    https://developer.android.com/develop/ui/compose/text/style-paragraph
    Supports: default alignment as described by the guide, `TextAlign.Start`, line break
    presets, the settings designed for CJK.
47. Android reference, `Typeface.CustomFallbackBuilder`.
    https://developer.android.com/reference/android/graphics/Typeface.CustomFallbackBuilder
    Supports: custom and system font fallback.
48. ICU user guide, "Character Set Detection".
    https://unicode-org.github.io/icu/userguide/conversion/detection.html
    Supports: accuracy caveats and the list of detectable character sets.
49. ICU user guide, "General Transforms".
    https://unicode-org.github.io/icu/userguide/transforms/general/
    Supports: scripts with Latin conversions; the caution about pronunciation.
50. Android reference, `android.icu.text.Transliterator`.
    https://developer.android.com/reference/android/icu/text/Transliterator
    Supports: what a transliterator is. The API level and the note on varying ids come
    from the Android ICU4J guide,
    https://developer.android.com/guide/topics/resources/icu4j-framework , read as a
    search excerpt only.
51. ML Kit, on-device translation and its terms.
    https://developers.google.com/ml-kit/language/translation and
    https://developers.google.com/ml-kit/language/translation/translation-terms
    Supports: language count, intended quality, language packs, attribution and device
    restrictions.

Display

52. Android Developers, "Follow best practices" (Compose performance).
    https://developer.android.com/develop/ui/compose/performance/bestpractices
    Supports: derived state, lazy list keys, deferring state reads to layout and draw.

Privacy and legal

53. Google Play, "Provide information for Google Play's Data safety section".
    https://support.google.com/googleplay/android-developer/answer/10787469
    Supports: definition of collecting, the data types quoted, form and privacy policy
    required.
54. Google Play, User Data policy.
    https://support.google.com/googleplay/android-developer/answer/10144311
    Supports: prominent disclosure and consent.
55. Google Play, Intellectual Property policy.
    https://support.google.com/googleplay/android-developer/answer/9888072
    Supports: "We don't allow apps that infringe copyright"; no mention of lyrics.
56. F-Droid, Anti-Features. https://f-droid.org/docs/Anti-Features/
    Supports: definitions of Tracking and Non-Free Network Services.
57. Wikipedia, "Lyrics". https://en.wikipedia.org/wiki/Lyrics
    Supports: the publishers' campaign of 2005, the court order against a lyric network,
    the two licensing aggregators (the last marked "citation needed" there).

### Not verified

- Genius documentation and terms; NetEase, QQ and Kugou terms and field names; LyricFind's
  own pages; Vagalume; the absence of public lyrics endpoints at Apple Music and Spotify.
- Reading a sibling `.lrc` on a real phone (source code only), and manufacturer changes.
- Whether registration with LRCLIB raises rate limits (its pages disagree), and whether
  API searches are logged with their terms.
- Whether Musixmatch's default terms count a synced lyric view as karaoke, and whether it
  offers any free trial.
- That Android's media index and `MediaMetadataRetriever` expose no lyrics.
- The field name UNSYNCEDLYRICS, LRC text stored inside USLT, translations as paired lines
  in `.lrc` files, the sign of a negative LRC offset, and tolerance details of LRC files
  in the wild.
- API levels of the ICU classes named, and which transliterator ids a given phone has.
- Whether Compose falls back to system fonts for a font family built from a resource file
  (expected, not tested), and which default alignment right-to-left text really gets in
  this app (guide and source disagree).
- Quality of romanisation per script, the Arabic name foldings, cloud translation prices.
- Which Data safety category a lyrics lookup belongs to.
- All sizes in section 5 are estimates.
