# Third-Party Licenses & Attribution

Sorted (`com.shigarui.sorted`) is licensed under the **Apache License, Version 2.0** (see [LICENSE](LICENSE)).

This document lists every third-party library bundled with Sorted, together with its copyright attribution, license text or terms, and upstream source links required for open-source compliance (including GNU LGPL v2.1 dynamic-linking notice and UnRAR restrictions).

---

## Summary of Bundled Dependencies

| Component | Artifact & Version | License | Upstream Source |
|---|---|---|---|
| AndroidX / Jetpack | `androidx.compose:compose-bom:2025.02.00`, `activity-compose:1.9.3`, `core-ktx:1.15.0`, `lifecycle-runtime-ktx:2.8.7`, `documentfile:1.0.1`, `room-*:2.8.5`, `work-runtime-ktx:2.10.0` | Apache-2.0 | https://android.googlesource.com/platform/frameworks/support |
| Kotlin & Coroutines | Kotlin `2.3.21`, `kotlinx-coroutines-android:1.9.0` | Apache-2.0 | https://github.com/JetBrains/kotlin |
| KSP | `com.google.devtools.ksp:2.3.6` | Apache-2.0 | https://github.com/google/ksp |
| OkHttp | `com.squareup.okhttp3:okhttp:4.12.0` | Apache-2.0 | https://github.com/square/okhttp |
| Apache Commons Net | `commons-net:commons-net:3.13.0` | Apache-2.0 | https://commons.apache.org/proper/commons-net/ |
| Apache Commons Compress | `org.apache.commons:commons-compress:1.27.1` | Apache-2.0 | https://commons.apache.org/proper/commons-compress/ |
| Conscrypt Android | `org.conscrypt:conscrypt-android:2.5.3` | Apache-2.0 | https://github.com/google/conscrypt |
| libadb-android | `com.github.MuntashirAkon:libadb-android:3.1.1` | GPL-3.0-or-later OR **Apache-2.0** *(elected)* | https://github.com/MuntashirAkon/libadb-android |
| Shizuku API & Provider | `dev.rikka.shizuku:{api,provider}:13.1.5` | MIT | https://github.com/RikkaApps/Shizuku-API |
| JSch (mwiede fork) | `com.github.mwiede:jsch:2.28.9` | Revised BSD-3-Clause *(+ BSD/ISC)* | https://github.com/mwiede/jsch |
| XZ for Java | `org.tukaani:xz:1.10` | 0BSD | https://tukaani.org/xz/java.html |
| 7-Zip-JBinding-4Android | `com.sorrowblue.sevenzipjbinding:7-Zip-JBinding-4Android:16.02-2.03.1` | GNU LGPL-2.1 *(+ unRAR restriction)* | https://repo.maven.apache.org/maven2/com/sorrowblue/sevenzipjbinding/7-Zip-JBinding-4Android/16.02-2.03.1/ |
| junrar | `com.github.junrar:junrar:7.5.5` | UnRAR License | https://github.com/junrar/junrar |
| Google Play Services Auth | `com.google.android.gms:play-services-auth:22.0.0` | Android SDK / Google APIs ToS | https://developers.google.com/android/guides/setup |
| JUnit 4 *(test only)* | `junit:junit:4.13.2` | EPL-1.0 | https://github.com/junit-team/junit4 |

---

## 1. Apache License 2.0

Applies to: **AndroidX / Jetpack**, **Kotlin & kotlinx.coroutines**, **KSP**, **OkHttp**, **Apache Commons Net**, **Apache Commons Compress**, **Conscrypt Android**, and **libadb-android** (used under its Apache-2.0 dual-license election).

See the full text of the Apache License, Version 2.0 in [LICENSE](LICENSE).

---

## 2. MIT License

Applies to: **Shizuku API & Provider** (Copyright RikkaApps / RikkaW). Also credited as the license of clean-room references **RetroAchievements `rcheevos`** and **GameForge** (no source copied).

```text
Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

---

## 3. Revised BSD 3-Clause License

Applies to: **JSch (`com.github.mwiede:jsch`)** (Copyright Matthias Wiedemann; originally Copyright (c) 2002-2015 Atsuhiko Yamanaka, JCraft, Inc.). Also credited as the license of clean-room format reference **`libchdr`** (`rtissera/libchdr`, no source copied).

```text
Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are met:

  1. Redistributions of source code must retain the above copyright notice,
     this list of conditions and the following disclaimer.

  2. Redistributions in binary form must reproduce the above copyright
     notice, this list of conditions and the following disclaimer in
     the documentation and/or other materials provided with the distribution.

  3. The names of the authors may not be used to endorse or promote products
     derived from this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED ``AS IS'' AND ANY EXPRESSED OR IMPLIED WARRANTIES,
INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND
FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE AUTHORS
OR ANY CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS;
OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY,
WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR
OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF
ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```

---

## 4. BSD Zero Clause License (0BSD)

Applies to: **XZ for Java (`org.tukaani:xz:1.10`)** (Copyright Lasse Collin / Tukaani Project).

```text
Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES WITH
REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF MERCHANTABILITY
AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY SPECIAL, DIRECT,
INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES WHATSOEVER RESULTING FROM
LOSS OF USE, DATA OR PROFITS, WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR
OTHER TORTIOUS ACTION, ARISING OUT OF OR IN CONNECTION WITH THE USE OR
PERFORMANCE OF THIS SOFTWARE.
```

---

## 5. GNU Lesser General Public License v2.1 (LGPL-2.1) & Relinking Notice

Applies to: **`7-Zip-JBinding-4Android`** (`com.sorrowblue.sevenzipjbinding:7-Zip-JBinding-4Android:16.02-2.03.1`), wrapping **7-Zip-JBinding** (Copyright Boris Brodski) and **7-Zip / p7zip** (Copyright Igor Pavlov).

### Compliance Notice
- Sorted uses `7-Zip-JBinding-4Android` **unmodified** as a dynamically linked JNI shared library (`lib7-Zip-JBinding.so`).
- Because Sorted's full source code and Gradle build files are published in this repository, any user may substitute a modified or rebuilt version of `7-Zip-JBinding-4Android` in `app/build.gradle.kts` and rebuild Sorted using `./build.ps1` or Gradle.
- Complete corresponding source code for `7-Zip-JBinding-4Android`, `7-Zip-JBinding`, and `7-Zip` is available at:
  - https://repo.maven.apache.org/maven2/com/sorrowblue/sevenzipjbinding/7-Zip-JBinding-4Android/16.02-2.03.1/
  - https://sourceforge.net/projects/sevenzipjbind/
  - https://www.7-zip.org/
- The full text of the GNU Lesser General Public License, Version 2.1 is available at: https://www.gnu.org/licenses/old-licenses/lgpl-2.1.txt (and bundled in the upstream library's license documentation).
- **unRAR Restriction:** The RAR decompression component inside 7-Zip is governed by the unRAR license restriction below (it may not be used to reconstruct the RAR compression algorithm or develop a RAR-compatible archiver). Sorted uses it strictly for extraction and never creates RAR archives.

---

## 6. UnRAR License

Applies to: **`junrar`** (`com.github.junrar:junrar:7.5.5`, Copyright Edmund Wagner & junrar maintainers, derived from Alexander Roshal's UnRAR sources) and the unRAR decompression module of **7-Zip**.

Key conditions complied with by Sorted:
- Source code and binaries may be freely distributed provided this notice and copyright statements remain intact.
- **Restriction:** The UnRAR source code may **not** be used to develop a RAR (WinRAR) compatible archiver or to recreate the RAR compression algorithm. Sorted uses `junrar` and `7-Zip-JBinding` strictly for reading/extracting archives and never writes `.rar` files.
- Full UnRAR license text: https://github.com/junrar/junrar/blob/master/LICENSE

---

## 7. Runtime External Data & APIs (Not Bundled in Repository or APK)

- **`libretro-database` (`libretro/libretro-database`, CC-BY-SA-4.0), No-Intro, and Redump:** No `.dat` files or copyrighted ROMs are included in this repository or APK. When the user runs *Rename to official names*, Sorted downloads the needed ClrMamePro `.dat` file on demand from `https://raw.githubusercontent.com/libretro/libretro-database/master/metadat/` directly onto the user's device.
  - CC-BY-SA-4.0 License: https://creativecommons.org/licenses/by-sa/4.0/
- **RetroAchievements Web API:** Accessed only when the user supplies their own RetroAchievements username and Web API key (`retroachievements.org/settings`).
- **Google Drive, Dropbox & OneDrive APIs:** Accessed only when the user configures and signs into their own OAuth app/account (see [docs/cloud-setup.md](docs/cloud-setup.md)).

## 8. Additional runtime components

- SPAKE2 Android 2.2.1 by Muntashir Al-Islam, LGPL-3.0, provides wireless pairing through libadb. Source https://github.com/MuntashirAkon/spake2-java/tree/2.2.1
- Bouncy Castle bcprov-jdk15to18 1.81 by The Legion of the Bouncy Castle Inc. and SLF4J API 1.7.36 by QOS.ch use the permissive terms in licenses/BouncyCastle.txt and licenses/SLF4J.txt.
- Apache-2.0 dependencies include Square Okio 3.6.0, Guava ListenableFuture 1.0, JetBrains annotations 23.0.0, JSpecify 1.0.0, Apache Commons IO 2.21.0, Codec 1.17.1 and Lang 3.16.0.
- The Android archive binding and SPAKE2 may be replaced by building from source with substitute dependencies in app/build.gradle.kts and signing your own APK. Modification for personal use and reverse engineering for debugging those modifications are permitted. See licenses/ for LGPL 2.1, LGPL 3.0, GPL 3.0 and component notices.
