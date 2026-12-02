# Twig

Snappy bullet lists for Android, organised like folders: a top-level bullet with bullets in it
is a list, and lists hold plain bullets (two levels). Kotlin + Jetpack Compose, raw SQLite, whole tree in memory.

- Versions: every change request is a new version. `versionCode` is the number, `versionName` the
  number spelled out with spaces (7 → "seven", 22 → "twenty two"), Hyperion Launcher style.
- Build: `./gradlew assembleRelease` (needs Android SDK 37.2; set `sdk.dir` in `local.properties`)
- Keyboard: each move of the cursor to another bullet must reconnect the keyboard once. A second reconnect
  (e.g. handing a field a new transformation when it gains focus) drops the keyboard on newer Compose.
  `KeyboardTest` counts Compose's keyboard calls for taps, Enter and Backspace.
- Tests: `./gradlew testDebugUnitTest` (Robolectric; screenshots land in `app/build/shots/`)
- Signing: `keystore.properties` + `twig-release.jks` in the project root.
  Updates must be signed with the same key, or Android makes you uninstall (and lose notes).
  Without them the release build falls back to the debug key.
- Import/export: Markdown bullets, one tab per level (`data/TextFormat.kt`). Bold is `**…**` in the text itself.
- Sync (`data/Gist.kt`): that same Markdown in a secret gist, `twig.md`, via a fine-grained token
  with Gists read and write (Settings). Runs on open/close, after edits and every 15 minutes in the
  background; when both sides changed, this phone wins and Undo takes the gist's copy.
- Site-specific link looks (GitHub repos, YouTube videos/channels/playlists, osu! beatmaps, Twitter handles, Steam): add a rule in `share/Sites.kt`.
- Link icons (`data/Favicons.kt`): each site's own, a small PNG per host in `icons.db`, a cache apart from the
  notes. YouTube, GitHub, Twitter (the blue bird, x.com too) and osu! ship in `res/raw`; any other site is asked once (home-screen icon
  first, then `/favicon.ico`): when a link is shared to Twig or first shows, and again with "use page title & refresh favicon".
- Settings (swipes, text size, font, share target, read-only, sync token) live in the `meta` table.

Layout: `data/` (Node, Store, Db, TextFormat, Markup, Gist, Favicons), `share/` (share sheet, link parsing, site rules),
`ui/` (main screen + keyboard bar + settings, page, rows + gestures, drag to reorder, search, picker).
