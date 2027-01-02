# Sorted for Android

[![Android Unit Tests](https://github.com/Shigarui/sorted-android/actions/workflows/ci.yml/badge.svg)](https://github.com/Shigarui/sorted-android/actions/workflows/ci.yml)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

**Manage files, sync saves and track emulator releases from your Android handheld.** Browse a microSD card and a NAS side by side, convert a disc image to CHD or check for a new emulator build without reaching for a PC.

**[Download the latest Sorted APK](https://github.com/Shigarui/sorted-android/releases/latest)** · Android 10+ · [All release notes](https://github.com/Shigarui/sorted-android/releases)

**Recently added** · An Updates tab with Update all, Power Rename in plain English, long-press range selection, card screens for Game Tools and themes, and Nintendo Switch file sorting. See **Manual** in the app for how each one works.

[Quick start](#get-started) · [App Updates](#app-updates) · [Controller guide](docs/handheld-controls.md) · [Cloud setup](docs/cloud-setup.md) · [Feature list](#feature-rundown)

![Two folders side by side in Sorted](docs/images/files.png)

## App Updates

**New since 1.0.10** · Follow up to 50 release channels across public projects and emulator feeds. Choose when to check, which build to keep and when to install. Android asks you to approve each installation.

From **Files**, open a local folder and press **Select** or **R2**, then choose **Game Tools → App Updates**. On touch, start with **+ → Game tools**.

### Find handheld projects in your GitHub stars

1. Choose **Add / import → Import from GitHub**. Enter a public username and choose **Browse**. You can remember the username locally without signing in.
2. Choose **Starred** or **Owned**. Combine **Retro gaming** with **Android hints**, or search for a label such as `GPU drivers`, `Controllers` or `Frontends`.
3. Check the projects you want. Choose **Selected → Preview**, review duplicates and available slots, then **Track** the new sources.
4. Choose **Check all**. Open **Details** to see whether the publisher offers a standalone APK for your device.

![GitHub picker with Owned and Retro gaming selected, showing GPU drivers and emulation projects](docs/images/github-picker.png)

Labels come from project names, descriptions and topics. A desktop ROM utility may be useful even without an Android build. Turn off **Android hints** to include those projects.

### Track an emulator and keep a working version

| 1 · Choose a publisher | 2 · Choose a channel |
| --- | --- |
| [![Emulator directory with Track buttons for Dolphin, RetroArch and PPSSPP](docs/images/emulators.png)](docs/images/emulators.png) | [![Azahar with Stable, Beta, Nightly, pin and skip controls](docs/images/channels.png)](docs/images/channels.png) |
| Open **Emulators**, select **Track** beside an emulator, then go back and choose **Check all**. | Open **Channels & controls**. Keep Stable and add a Nightly watch, skip a release or pin the installed version. |

**3 · Set your update schedule.** Open **Background checks**. For example, choose **24h**, **Unmetered only** and **Require charging**. Set the minimum age to **3 d** to give releases a few days before they appear in alerts and bulk updates. You can still check manually.

![App Updates showing intervals, network and charging options and minimum release age](docs/images/update-checks.png)

**4 · Review before installing.** In **Details**, select the APK variant and choose **Download and verify**. Follow progress in the Files queue, then return to **Review downloads**. Check the package and signer, especially on a first install. Use **Backup** to protect selected save folders before updating.

## Go back to an older version

Every published version stays on the [releases page](https://github.com/Shigarui/sorted-android/releases). Android does not install an older version over a newer one, so you have to uninstall Sorted first:

1. Wait for transfers and rules to finish. In Sorted, choose **Settings → Backup & Transfer → Export settings** and check that you can find the file.
2. Download the older APK from the releases page.
3. Uninstall Sorted. Your own files stay where they are, and so do items in Sorted's trash.
4. Install the older APK with another file manager or your browser.
5. Open Sorted, tap **Import settings** and pick the exported file.

The export has no passwords, keys or sign-ins, so enter those again. Activity history is lost. Android permissions and picked folders need to be allowed again. Versions before 1.0.42 ignore the list of tracked apps in the file. If you track Sorted in App Updates, choose **Skip this release** in its details so the version you left is not offered again.

## What makes Sorted different

| On your handheld | What you can do |
| --- | --- |
| **Keep games and saves together** | Match games against No-Intro and Redump catalogs. Rename related RetroArch saves, states and screenshots alongside games and update CUE sheets and M3U playlists. |
| **Convert discs on the device** | Create, verify and extract supported CHD v5 images. Choose Fast, High or Maximum with LZMA and keep the original disc files. |
| **Teach a folder a routine** | Describe a rule in plain English offline, browse for both folders and check the generated rule. Run it on demand, on a schedule or when a download finishes. Sync the rules as readable Markdown. |
| **Let a small transfer jump the line** | Open the Files queue while a large archive is unpacking. Start a different job, then resume the extraction from its checkpoint. |
| **Clear out duplicate files** | Find identical files of any type on phone storage, SD cards and USB drives, whatever they are called. Every copy is compared again byte for byte before it goes to the trash, and one always stays. |
| **Clean up a whole folder by example** | Pick an unwanted tag from a filename and let Sorted match variations. Preview every rename before applying it. |
| **Make the interface yours** | Navigate with the sticks and buttons, switch to touch at any time and tune 15 theme colors. Generate a contrast-checked palette and undo it in one tap. |

## Get started

1. On Android 10 or newer, download the APK above. Open it and allow installation from your browser or file manager if Android prompts you.
2. Grant file access for the folders you want to manage. Start with local storage or an SD card. Network connections and advanced access are optional.
3. Use the D-pad to browse. Press **X** to mark items and **Y** for actions. See the searchable manual in the app for more controls.

If you installed a development build signed with a different certificate, export your settings and back up app data first. Android requires removing that build before installing this one. Removing the app clears its local data.

## Try it with your game library

**Clean up names in bulk.** Mark local files, open **Y → Bulk rename** and pick a suggested fragment. For example, select `[Rev 2]`, enable **Vary numbers** and leave the replacement blank to remove tags like `[Rev 10]` too. Preview the changes and skip individual rows. Undo is available until you dismiss the result. Check external playlists and saves separately.

### Convert a disc without losing the original

1. Open the disc folder. Choose **Game tools → Disc tools · CHD**, or press **Y** on the image.
2. Select the CUE sheet for a set of BIN tracks, or choose an ISO. Keep the CUE and its tracks together.
3. Choose **Fast**, **High** or **Maximum**. Maximum also tries LZMA. Sorted verifies the new CHD and keeps the source files. Test playback before removing any originals.

![Game tools for catalog matching, duplicates, CHD conversion and cartridge compression](docs/images/games.png)

*Game Tools and App Updates shown on an Android handheld running Sorted 1.0.23. Project labels are suggestions, not compatibility checks.*

## Feature Rundown

### 1. Files, transfers and documents

- **Controller navigation** — Press the left stick (L3) to shrink the visible header and bottom tabs together. Press again to restore them. Move with the D-pad or left stick. Jump by letter with the right stick in Files. In supported forms, move the right stick left or right to change fields and up or down to scroll.
- **Expandable transfer queue** — Tap the Files banner or press **Select → Transfer queue**. See progress for each copy, move, ZIP creation, extraction, disc job and installer preparation. Android handles the final install prompt.
- **Pause, Start now, Resume and Cancel** — Switch at the next safe checkpoint. Resume parked jobs manually. Jobs touching overlapping paths wait for each other. Cancelling one item leaves completed files in place. Pauses live in memory and long network pauses may time out. Game Tools batches have separate controls.
- **Built-in PDF, TXT and Markdown reader** — Press **A** to open, **L/R** to turn pages, **X/Y** to adjust zoom or text size and **Select** to switch between rendered Markdown and source.
- **Document conversion** — Press **R3** in the reader to save a copy in either of the other formats. Markdown appears first when available. Extracting PDF text requires Android 15+ and selectable text. Scanned pages need external OCR. PDF output is capped at 500 pages. Reader limits are 4 MiB and 100,000 lines for text and 128 MiB for PDFs copied into cache.

- **Adaptive Dual-Pane Layout:** Side-by-side Pane 1 & Pane 2 on wide screens (`>=720dp`, e.g., landscape handhelds, tablets, unfolded foldables) plus a quick Pane 1/2 switcher and optional stacked split on compact screens.
- **Drag-and-Drop & Cross-Storage Clipboard:** Drag files directly from one pane to the other (Copy/Move), or Cut/Copy and Paste across Local storage, SD cards, USB OTG drives, `/Android/data`, SAF folders, NAS, SFTP/FTP, and Cloud drives.
- **Two-Zone Niagara Alphabet Wave Scroller:** Right-edge touch wave with floating `DIR` / `FILE` letter bubble, haptic ticks, proportional compaction for huge directories, and a **Folders first** toggle.
- **Everything-Style Whole-Device + Drives Instant Search:** In-memory filename index across phone storage and all plugged-in SD cards / USB drives (up to 600k items), with query filters (`ext:`, `type:`, `size:`, `dm:`, `path:`, `regex:`, wildcards, `a|b`, `!` exclusions, quotes, accent-insensitive matching), quick-filter chips, cheat sheet, and search history.
- **Start Folders & Per-Folder Sort Memory:** Pin a default start folder for each pane on fresh launch and keep independent sort orders (Name, Newest, Largest, etc.) per folder.
- **Recursive Folder Size Index:** Persistent bottom-up folder size cache so every folder row displays its full recursive size and item count, sortable by **Largest**.
- **Used and Total Space in the Side Menu:** Shown under phone storage, SD/USB drives, the NAS, cloud accounts, SFTP and WebDAV when the service reports it. A NAS that leaves its size out of WebDAV is read through your saved SFTP connection to it. **Storage overview** breaks the space down by file type. Tap a type to list its files, sort them by size or age, and delete the ones you don't need.
- **30-Day Trash (`.SortedTrash`) & Low-Space Warnings:** Reversible deletes on phone storage AND per-drive `.SortedTrash` on SD cards and USB OTG drives (with `.nomedia`), plus low-space warnings. In Files, Storage overview and both duplicate finders, check **Delete permanently** and confirm **Delete for good** to skip Sorted's trash once. This also removes folder contents and cannot be undone.
- **In-App `.apk` / `.apks` / `.xapk` Installer:** Install single APKs and split bundles directly from local storage, SD/USB, `/Android/data`, SAF, or straight off your NAS.
- **Shortcuts, Quick Settings Tile & Deep Links:** App icon shortcuts (*Search*, *Downloads*, *Sort now*, *Trash*), a **"Sort now"** Quick Settings tile, and `sorted://` deep links (`open`, `search`, `run-rules`, `trash`, `tab/...`; non-browsable so web pages cannot trigger them).

### 2. Auto-Sort Rules ("If That, Then This")
- **Folder sync:** Choose separate phone, SD or USB folders. One-way sync copies new files and source edits. Two-way sync also brings changes back. Neither propagates deletions. If both versions changed or already differ on first use, compare them in Files before resolving the conflict. Move tree verifies each copy before removing the source and skips occupied names. Enable Include subfolders to keep relative paths. Preview with Dry Run, then run manually or enable Scheduled in Settings.
- **Source and destination pickers** — Browse folders from the rule editor, including connected Google Drive folders, without typing paths.
- **Auto-extract downloads** — Give each matching archive its own local folder. Skip existing folders or choose overwrite. Optionally remove the source archive and its RAR volumes after successful extraction. Both ends must be local.
- **1-Tap Quick Rules:** Tap ⋮ on any file to pre-fill a rule with its extension, source folder, and the other pane as destination.
- **Offline Plain-Words Rule Builder:** Type plain English at the top of the rule editor (e.g. *"delete all files but leave folders and subfolders"*, *"move pdfs older than 30 days to Documents"*, *"extract zips and delete the archive"*) — parsed 100% on-device with zero external AI calls.
- **Flexible Matching & Actions:** Match by extensions, file categories, name glob, regex (with live syntax check + filename tester + path matching via `/`), size range, and file age. Actions include **Move**, **Copy**, **Delete** (files only, with drive-root safety guards), **Extract** (with optional delete-after-extract + multi-part `.partN.rar` cleanup), and **Sort games**.
- **Per-Folder ON/OFF Toggles:** Pause or resume rules for any folder directly from its header or the Rules screen.
- **Instant & Scheduled Execution:** `FileObserver` instant watching (waits out partial `.crdownload`/`.tmp`/`.part` downloads) + WorkManager periodic schedule (15m–24h, optional Wi-Fi-only), with an optional interval (15 minutes to a week) or time of day for each rule or folder + **Dry-Run** preview.
- **Failure Queue, 14-Day Audit Log & 1-Tap Undo:** Automatic retry queue for failed transfers, 14-day pruned activity log, and one-tap **Undo** on rule actions (with a 7-day hold so instant rules don't immediately re-sort restored files).
- **Rules Markdown Sync (`sorted-rules.md`):** Mirrors rules and folder toggles as human-readable Markdown to a SAF folder (for Syncthing/FolderSync), NAS, or connected Cloud Drive — and pulls external edits back into Room.

### 3. Retro Gaming & Emulation Toolkit (Game Tools)
- **[App Updates](#app-updates)** — Track up to 50 watches, including independent channels. Use GitHub owner/repository names or HTTPS project links for GitLab.com and Codeberg.org. Stable GitHub checks can look beyond the 20 most recent releases when no stable release appears there. Sorted can skip newer releases without a matching APK and reuse cached responses.
- **Public GitHub profiles** — Browse up to 1,000 public repositories and 1,000 stars per profile. The picker combines duplicates, marks forks and archived projects, and keeps selections across filters. It reuses complete lookups for up to ten minutes. If a later page fails, review the partial list or retry. Your own private projects are listed first when you save a GitHub key that can see them.
- **Import existing lists** — Preview pasted links, URL lists or Obtainium JSON. Review package IDs, channel mappings and simple APK filters. Unsupported settings can put a watch on hold. Credentials and custom headers are never imported.
- **Scheduled checks** — Choose 6, 12 or 24 hours and optionally require charging or an unmetered network. The minimum age for alerts and bulk updates can be off, 1, 3 or 7 days. Android may delay scheduled work.

- **Emulator presets** — In Game Tools → App Updates → Add / import, tap [Dolphin](https://dolphin-emu.org/download/) for stable Android builds, [PPSSPP](https://www.ppsspp.org/download/) for the free standard edition, or [RetroArch](https://www.retroarch.com/index.php?page=platforms) for stable and nightly APKs. Match your installed RetroArch variant before downloading.
- **Independent release channels** — Use Channels & controls to track stable, beta and nightly builds side by side. Skip a specific release, including a particular nightly build, or pin a working version. Known package pins block installation through other watches in Sorted. Manual checks remain available.
- **Version detection** — Compare prereleases, build numbers and dated nightlies. Sorted labels uncertain comparisons and prefers verified Android version codes for matching single-APK releases. Final installation checks still compare the actual packages.
- **Emulator directory** — Track Dolphin, RetroArch, PPSSPP, [Azahar](https://github.com/azahar-emu/azahar), [Flycast](https://github.com/flyinghead/flycast), [melonDS](https://github.com/rafaelvcaetano/melonDS-android) and [SkyEmu](https://github.com/skylersaleh/SkyEmu) with one press in Game Tools → App Updates → Emulators.
- **Share your watch list** — Choose Sync list on each handheld and select the same Google Drive, NAS WebDAV, SFTP or FTPS folder. Review the merge and resolve channel conflicts. Manual sync adds entries in both directions. Only public source addresses and channels go into `sorted-apps.json`.
- **Back up before installing** — Choose local save and configuration folders per app or opt into package-specific Android/data backups with the necessary access. Sorted verifies ZIPs in `Download/Sorted Update Backups` before opening the installer. A failed backup stops installation. Close the emulator first. Keep these unencrypted archives private.
- **Update health and preferred builds** — Filter repeated failures, skipped newer releases, newer versions, archived projects and older releases. Use Details → Remember variant to keep a particular APK flavor for this source and channel on this handheld. An ambiguous match requires review.
- **Grouped alerts and bulk updates** — Tap a release notification to open App Updates. Review suggested APKs, resolve ambiguous builds, check the total size and queue the selection together. Return to Review downloads to approve each installation. Background checks are opt-in and can read portions of an APK for package and version hints. Retry an interrupted download within 24 hours to resume on compatible servers.
- **See what has an update** — In Manage watches, a green **UPDATE AVAILABLE** label marks apps with a newer version, with a short *What's new* taken from the publisher's release notes.
- **APK review** — Sorted checks the APK signature, published SHA-256 when present, Android version and CPU compatibility. Once the package is known and visible, compare the installed version and signing certificate before requesting an update. Confirm first-install fingerprints independently with the publisher. Android handles the final installation. Sorted blocks downgrades and unrelated signers. A verified signing-key rotation can be accepted. Only standalone APKs up to 2 GiB are supported in App Updates. Beta and Nightly search the 20 most recent GitHub releases.

#### Library tools for local, SD card and USB folders

- **35 Consoles Recognized (ES-DE Folder Names):** 25 cartridge systems (NES, FDS, SNES, N64, GB, GBC, GBA, NDS, Virtual Boy, Pokémon Mini, Mega Drive/Genesis, Master System, Game Gear, SG-1000, 32X, PC Engine, Atari 2600/7800/Lynx/Jaguar, ColecoVision, Neo Geo Pocket/Color, WonderSwan/Color) + 9 disc systems (PS1, PS2, PSP, Saturn, Mega-CD/Sega CD, Dreamcast, GameCube, Wii, PC Engine CD) + Nintendo Switch files (`.nsp`, `.nsz`, `.xci`, `.xcz`: sorted only, never converted or compressed), with deep `.bin`/`.iso`/`.cue`/`.zip`/`.7z` content sniffing.
- **No-Intro & Redump Fingerprint Renaming:** Matches games by single-pass CRC32/MD5/SHA-1 (full and headerless) against on-demand `libretro-database` `.dat` lists (60-day cache). Never overwrites existing files. Automatically renames matching **saves, save states, and screenshots** (next to the game AND inside RetroArch's `saves/`, `states/`, and `screenshots/` per-core subfolders), rewrites **`.cue` sheets**, and updates **`.m3u` playlists**.
- **Compress all cartridges** — Review the scan, then create a separate verified ZIP or 7z for each eligible cartridge. Skip disc images, BIN/CUE sets, existing archives and existing outputs. Saves stay put. Keep originals or send them to Trash after verification.
- **Trim all Nintendo DS images** — Review estimated savings before starting. Sorted checks the header CRC and padding, processes eligible images one at a time and verifies the results. Originals stay in Trash or beside the trimmed file as `.untrimmed` backups. Reclaim the space after testing your games and removing those backups.
- **Streaming ROM fixes** — Process large supported cartridge images in chunks, lifting the former 128 MiB scan limit.
- **CHD v5 Reading:** Pure-Kotlin CHD v5 reader (`cdlz`, `cdzl`, `lzma`, `zlib`, stored/repeated hunks + ECMA-130 P/Q ECC regeneration) unlocking RetroAchievements disc checks, Redump track-1 renaming, and instant header-SHA-1 duplicate matching directly on `.chd` files without needing `chdman`.
- **Sort Into Console Folders (`Sort games` Rules):** Files ROMs and discs into ES-DE folders (`snes/`, `psx/`, `gba/`, `switch/`, etc.), moving `.cue` tracks and matching `.srm` saves alongside their games.
- **Duplicates & 1G1R (ROM-Hack Safe):** Finds byte-identical copies (including differently compressed CHDs of the same disc) and reduces multi-region/revision sets to one best version using your preferred region priority. **ROM hacks, fan translations, patches, randomizers, Kaizo, and non-standard tags are never grouped or offered for removal**; multi-disc games and cross-console titles stay untouched.
- **Verified Per-Game Compression:** Packs each loose game (and `.cue` + tracks) into its own `.zip` or native solid `.7z`, reads back and verifies every CRC32 before renaming, and optionally trashes originals only after verification.
- **ROM Fix-Ups & Header Checksums:** Safe byte-verified conversions (N64 `.v64`/`.n64` -> `.z64`, Mega Drive `.smd` -> `.md`, SNES/PCE 512-byte copier header removal, NDS trim preserving RSA signature) plus read-only header integrity checks (N64 CIC 6101–6106, SNES LoROM/HiROM/ExHiROM, Mega Drive, NDS).
- **RetroAchievements Checker:** Implements `rc_hash` hashing for cartridges plus PlayStation 1, PlayStation 2, Saturn, and Sega CD discs (`.cue`/`.bin`/`.iso`/`.chd`), checks against your RetroAchievements account (API key encrypted in Keystore, 7-day console cache), links directly to `/hashes` when you have an unsupported revision, and exports an HTML report.
- **Offline HTML Collection Report:** Generates a searchable dark/light-mode HTML catalog of your library with console filters and a *"On more than one console"* toggle.

### 4. External Drives, Deep Access (`/Android/data`), Archives & Remote Storage
- **First-Class microSD & USB OTG Support:** Auto-detected volumes with live free-space readout, per-drive `.SortedTrash`, unplugged-drive rule pausing, `FileObserver` re-attach on plug-in, partial-copy cleanup, and FAT32 4 GB limit warnings.
- **Built-In `/Android/data` & `/Android/obb` Overrides (No External Shizuku Required):**
  1. Permanent per-folder SAF `DocumentsProvider` overrides.
  2. Built-in Wireless ADB UID 2000 loopback helper (one-time 6-digit Wireless Debugging pair with mDNS auto-port, Keystore-encrypted RSA-2048 cert, optional `WRITE_SECURE_SETTINGS` silent post-reboot Wi-Fi reconnect).
  3. Optional Shizuku `UserService` fallback.
- **Off-Heap Native Archive Engine:** Native C++ 7-Zip via `sevenzipjbinding` JNI extracts multi-gigabyte solid `.7z` and `.rar` archives outside the Java heap to reduce memory pressure, with pure-Java fallback and TAR/GZ/BZ2/XZ browsing, Zip-Slip protection, and foreground-service progress + Cancel.
- **NAS, Remote Servers & Cloud Drives:**
  - **Synology / NAS WebDAV** with parallel LAN + Tailscale URL auto-selection, Basic/Digest auth, CPU & low-latency Wi-Fi locks, and optional 25s background heartbeat.
  - **Saved Connections:** Unlimited SFTP (host-key TOFU pinning, password or RSA/ECDSA keys), FTP/FTPS, custom WebDAV, **Google Drive**, **Dropbox**, and **OneDrive** (setup guide in [docs/cloud-setup.md](docs/cloud-setup.md)).

### 5. Security, Diagnostics & Customizable Themes
- **Android/data backup and restore** — Export selected app folders to a ZIP in Downloads or upload dated backups to Google Drive, Dropbox or OneDrive. Schedule daily or weekly uploads, set an optional expiry and protect a minimum number of recent cloud copies. Restore from a ZIP on a device with the required folder access. **Backup ZIPs are unencrypted.** Keep them private.
- **Settings migration** — Export and import settings and rules, or schedule automatic settings backups with a retention limit. Re-enter credentials and grant folder permissions again on the new device. Exports can include paths and server addresses.
- **Zero-Plaintext Secret Storage:** NAS passwords, SFTP keys/passphrases, cloud refresh tokens, RetroAchievements API keys, and Wireless ADB private keys are encrypted with **Android Keystore AES-256-GCM** and scrubbed from logs, Markdown sync, and Diagnostics exports.
- **Built-In Searchable User Manual** (including runtime Signing SHA-1 copy for Google Drive setup and in-app **Credits & Open-Source Licenses**) & rolling 512 KB `AppLog` Diagnostics exporter.
- **15-Slot Live `ThemeStore` + Contrast-Checked Theme Randomizer:** 5 built-in presets (*Ember to Ocean*, *Teal & Rust*, *Graphite & Umber*, *Midnight Blue*, *OLED Black*), full per-slot HSV/opacity editor, frosted-glass toggle, and a **Randomize** button (with 1-tap **Undo**) that builds colour-harmonious dark palettes while enforcing WCAG-style contrast ratios (`>=7:1` main text, `>=4.5:1` secondary text/buttons/highlights, `>=3:1` controls) on every surface.

---

## Building & Testing

**Toolchain:** Kotlin `2.3.21` · AGP `8.10.1` · Gradle `8.11.1` · JDK `17` · Compose BOM `2025.02.00` · `minSdk 29` · `targetSdk 35` · `compileSdk 36`

```powershell
# Build debug APK
powershell -ExecutionPolicy Bypass -File .\build.ps1

# Run JVM unit test suite
powershell -ExecutionPolicy Bypass -File .\build.ps1 -Test

# Build and install to connected ADB device
powershell -ExecutionPolicy Bypass -File .\build.ps1 -Install

# Build R8-minified release APK
powershell -ExecutionPolicy Bypass -File .\build.ps1 -Release
```

**CI release builds.** The current workflow only runs JVM tests. To avoid the Kotlin 2.3 metadata warning when running `assembleRelease`, use Android Studio's `plugins/android/lib/r8.jar` (8.13.19 or newer in the 8.x series, or 9.0.28 and above). Without this override, AGP 8.10.1 uses its bundled R8 and the build can still succeed with the warning.

- **Direct Gradle invocation on CI** — Set `SORTED_R8_JAR` to the jar's absolute path and pass `"-PsortedR8Jar=$SORTED_R8_JAR"` to Gradle. The environment variable alone has no effect on Gradle.
- **Windows** — `build.ps1 -Release` checks `SORTED_R8_JAR` or, if unset, the default Android Studio installation under `%ProgramFiles%\Android`. Look for `Using R8 <version> for Kotlin 2.3 metadata` in the build output.

---

## Release builds and limits

The release task produces an unsigned, optimized APK. Sign `app/build/outputs/apk/release/app-release-unsigned.apk` externally using Android SDK `apksigner` and your own private keystore. Verify the result with `apksigner verify --verbose --print-certs`. Keep signing material outside the checkout. Download publisher-signed builds from this project's GitHub Releases page.

- **Disc tools** support a subset of CHD v5. Unsupported formats include FLAC audio, Zstandard, Huffman data, parent images, GD-ROM and older CHD versions. Keep your originals until you have tested playback.
- **Network storage** supports WebDAV, SFTP, FTP and FTPS. Prefer SFTP or HTTPS for private data. Plain FTP and HTTP do not encrypt transfers. There is no SMB client.
- **Cloud connections** use the [provider setup guide](docs/cloud-setup.md). The official APK uses Sorted’s Google Drive client and requests full Drive access. Dropbox and OneDrive require your own app registrations. Test rules on copies before enabling automatic moves or deletes.

## License & Compliance

Sorted is licensed under the **Apache License, Version 2.0** — see [LICENSE](LICENSE), [NOTICE](NOTICE), and [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) (included in the APK assets and summarized in chapter 10 of the manual).

- **`7-Zip-JBinding-4Android` (GNU LGPL-2.1):** Dynamically linked unmodified via JNI (`lib7-Zip-JBinding.so`). Users may substitute a modified version and rebuild Sorted from this repository.
- **`junrar` & 7-Zip unRAR module (UnRAR License):** Used strictly for archive extraction; Sorted never creates `.rar` archives.
- **`libadb-android`:** Dual-licensed `GPL-3.0-or-later OR Apache-2.0`; used by Sorted under **Apache-2.0**.
- **Runtime External Data:** No copyrighted ROMs, BIOS files, or `.dat` files are bundled in this repository or APK.

---

## Accreditations & Credits

Designed and maintained by **Shigarui** with development assistance from Claude, Gemini, Antigravity, OpenAI Codex, Perplexity Computer and ucas. Microsoft [PowerRename](https://learn.microsoft.com/windows/powertoys/powerrename) and [Flut Renamer](https://play.google.com/store/apps/details?id=net.sunjiao.renamer) informed the bulk rename workflow.

See [third-party notices](THIRD_PARTY_LICENSES.md) for transitive dependencies including SPAKE2 Android, Bouncy Castle, Okio and SLF4J.

### Third-Party Open-Source Libraries (Bundled via Gradle)

| Library / Artifact | Version | Author / Organization | License | Usage in Sorted |
|---|---|---|---|---|
| **AndroidX / Jetpack** *(Compose BOM, Material3, Icons Extended, Activity, Core KTX, Lifecycle, DocumentFile, Room, WorkManager)* | Compose `2025.02.00`, Room `2.8.5`, Work `2.10.0` | Google / AOSP | Apache-2.0 | UI, Room DB, background rule worker, SAF file access |
| **Kotlin & `kotlinx-coroutines`** | `2.3.21` / `1.9.0` | JetBrains s.r.o. | Apache-2.0 | Language runtime, Compose compiler, async execution |
| **KSP** (`com.google.devtools.ksp`) | `2.3.6` | Google | Apache-2.0 | Compile-time Room DAO/DB code generation |
| **Android apksig** (`com.android.tools.build:apksig`) | `8.10.1` | Android Open Source Project | Apache-2.0 | Verify downloaded APK signatures before opening the installer |
| **OkHttp** (`com.squareup.okhttp3:okhttp`) | `4.12.0` | Square, Inc. | Apache-2.0 | WebDAV, Cloud APIs, `.dat` downloads, RA Web API |
| **JSch** (`com.github.mwiede:jsch`) | `2.28.9` | Matthias Wiedemann (orig. Atsuhiko Yamanaka / JCraft) | Revised BSD-3-Clause *(+ BSD/ISC components)* | SFTP connections & host-key pinning |
| **Apache Commons Net** (`commons-net:commons-net`) | `3.13.0` | Apache Software Foundation | Apache-2.0 | FTP & explicit FTPS connections |
| **Google Play Services Auth** (`play-services-auth`) | `22.0.0` | Google LLC | Android SDK / Google APIs ToS | Google Drive `AuthorizationClient` sign-in |
| **Shizuku API & Provider** (`dev.rikka.shizuku`) | `13.1.5` | RikkaApps (RikkaW) | MIT | Optional privileged UID 2000 `UserService` fallback |
| **libadb-android** (`com.github.MuntashirAkon:libadb-android`) | `3.1.1` | Muntashir Al-Islam | GPL-3.0-or-later OR Apache-2.0 *(used under Apache-2.0)* | Built-in Wireless ADB pairing & mDNS discovery |
| **Conscrypt Android** (`org.conscrypt:conscrypt-android`) | `2.5.3` | Google / Conscrypt | Apache-2.0 | TLS provider for Wireless ADB |
| **7-Zip-JBinding-4Android** (`com.sorrowblue.sevenzipjbinding`) | `16.02-2.03.1` | SorrowBlue / Boris Brodski / Igor Pavlov (7-Zip) | LGPL-2.1 *(with unRAR restriction)* | Off-heap native C++ `.7z`/`.rar` extraction & `.7z` creation |
| **junrar** (`com.github.junrar:junrar`) | `7.5.5` | Edmund Wagner & maintainers *(from UnRAR)* | UnRAR License | Pure-Java RAR extraction fallback |
| **Apache Commons Compress** (`org.apache.commons:commons-compress`) | `1.27.1` | Apache Software Foundation | Apache-2.0 | TAR/GZ/BZ2/XZ archives & pure-Java `.7z` fallback |
| **XZ for Java** (`org.tukaani:xz`) | `1.10` | Lasse Collin / Tukaani Project | 0BSD | XZ/LZMA2 codec & raw LZMA compression and decoding for CHD |
| **JUnit 4** (`junit:junit`, test only) | `4.13.2` | JUnit Team | EPL-1.0 | JVM unit testing (not shipped in APK) |

### Clean-Room Rewrites, Format Specifications & External Databases
No source files from the projects below were copied directly into Sorted; all Kotlin code was written from scratch against the public format specifications, algorithms, or catalogs credited here:

- **`libchdr` (`rtissera/libchdr`, BSD-3-Clause) & MAME `chdman` (MAMEdev, BSD-3-Clause / GPL-2.0+):** Format reference for Sorted's CHD v5 reader and writer (`games/ChdFile.kt`, `CdEcc`, `TestChd.kt`), including compressed hunk-map Huffman/RLE decoding, CRC-16/CCITT verification, and ECMA-130 Annex A CD-ROM P/Q ECC regeneration.
- **RetroAchievements `rcheevos` (`RetroAchievements/rcheevos`, MIT) & RetroAchievements Web API:** Reference for cartridge and disc `rc_hash` algorithms (`games/RetroAchievements.kt`, `games/DiscHash.kt`) and online hash compatibility lookups.
- **GameForge (`tpt-solutions/gameforge` / `tschertel/gameforge`, MIT):** Feature blueprint and workflow inspiration for the Game Tools suite, rewritten from scratch in Kotlin for Android.
- **`libretro-database` (`libretro/libretro-database`, CC-BY-SA-4.0), No-Intro & Redump:** On-demand ClrMamePro `.dat` fingerprint catalogs (`metadat/no-intro`, `metadat/redump`) used for official game naming and release-tag parsing.
- **ES-DE (EmulationStation Desktop Edition) & RetroArch (libretro):** Standard console folder naming conventions, RetroArch save/state/screenshot folder layout, and `.m3u` playlist compatibility.
- **ISO 9660 & ECMA-130 (Annex A):** Open optical-disc standards implemented for disc filesystem walking and CD-ROM P/Q parity regeneration.

### UI / Architectural Inspiration & In-House Foundations (No Code Copied)
- **[Obtainium](https://github.com/ImranR98/Obtainium) by ImranR98 and contributors** inspired Sorted’s App Updates workflow and support for importing Obtainium lists. Sorted implements these features independently in Kotlin. Obtainium is licensed under the [GNU General Public License v3.0](https://github.com/ImranR98/Obtainium/blob/main/LICENSE.txt).
- **Solid Explorer (NeatBytes):** Architectural inspiration for dual-pane Android file management and adopting native off-heap `sevenzipjbinding` JNI extraction.
- **Everything (voidtools):** Design inspiration for the whole-device filename index (`storage/FileIndex.kt`) and search filter syntax (`storage/SearchQuery.kt`).
- **Niagara Launcher:** Visual/interaction inspiration for the right-edge Gaussian wave alphabet scroller (`ui/NiagaraAlphabetScroller.kt`).
- **Author's Android App Framework:** Shared patterns for the Ember-to-Ocean 15-slot `ThemeStore`, Synology WebDAV LAN/Tailscale auto-selection, Android Keystore AES-256-GCM encryption, `AppLog`, and scrubbed `Diagnostics` exports.
