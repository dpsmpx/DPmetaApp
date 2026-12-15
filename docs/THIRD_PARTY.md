# Third-party notices / Сторонние компоненты

Repository: https://github.com/dpsmpx/DPmetaApp

Основные источники: [PROVENANCE.md](PROVENANCE.md) и
[dpai/docs/PROVENANCE.md](../dpai/docs/PROVENANCE.md).
Код DP_IDE — автор dpsmpx, все права защищены; сторонние лицензии действуют
отдельно. Разрешённый Gradle runtime-граф конкретного варианта добавляется
в APK при сборке. Он включает платформы/BOM и может содержать модули,
удалённые оптимизатором; это не SBOM всех файлов после R8. Неизвестные
лицензии помечаются, а не угадываются. Перед публичным распространением
нужно проверить полные тексты лицензий, NOTICE, исходники и обязательства
GPL/LGPL/EPL, включая возможность замены/перелинковки. Раздел не является
утверждением полного юридического соответствия.

## Bundled and embedded components

| Компонент | Версия | Лицензия | Source / Источник |
|---|---|---|---|
| JavaEWAH | 1.1.13 | Apache-2.0 | https://github.com/lemire/javaewah |
| SLF4J API | 1.7.30 | MIT | https://www.slf4j.org/ |
| JNA | 5.18.1 | Apache-2.0 OR LGPL-2.1-or-later | https://github.com/java-native-access/jna |
| TextMate for Eclipse (tm4e) | bundled with Sora 0.24.7 | EPL-2.0 | https://github.com/eclipse-tm4e/tm4e |
| Joni | 2.2.7 | MIT | https://github.com/jruby/joni |
| JCodings | 1.0.64 | MIT | https://github.com/jruby/jcodings |
| Gson | 2.14.0 | Apache-2.0 | https://github.com/google/gson |
| SnakeYAML Engine | 3.2 | Apache-2.0 | https://bitbucket.org/snakeyaml/snakeyaml-engine |
| Eclipse JDT annotations | 2.4.100 | EPL-2.0 | https://github.com/eclipse-jdt/eclipse.jdt.core |
| JZlib | bundled notice | BSD-3-Clause | APK META-INF/LICENSE.JZlib.txt |
| jBCrypt | bundled notice | ISC | APK META-INF/LICENSE.jBCrypt.txt |
| PRoot loader | 5.1.107.102 | GPL-2.0-or-later | https://github.com/termux/proot |
| talloc (static) | 2.4.4 | LGPL-3.0-or-later | https://www.samba.org/ftp/talloc/ |
| musl (static) | 1.2.6 | MIT | https://musl.libc.org/ |
| LLVM compiler builtins | NDK 28.2.13676358 | Apache-2.0 WITH LLVM-exception | https://github.com/llvm/llvm-project |
| Gradle wrapper (project templates) | 9.8.0 | Apache-2.0 | https://github.com/gradle/gradle |

Sources for editor, voice and Linux: APK assets/editor/NOTICES.txt,
assets/voice/licenses/NOTICE.txt and assets/linux/NOTICE.txt; RE2/J text
assets/licenses/re2j-1.8.txt. Both source documents are bundled as assets/about/.

## Audit of full notices — 15 December 2026

Both APKs from CI 399, commit 9d782246e516b2b4f7bebed2b63c52ad4e4555f0,
contain the same 112 Gradle coordinates and 16 Alpine packages. The current
family mapping identifies every coordinate; this is not per-artifact license
verification. The old APKs contained editor LGPL-2.1 and EPL-2.0,
Linux GPL-2.0, voice Apache-2.0, RE2/J, JSch embedded JZlib/jBCrypt notices,
and five AndroidX license entries. No standalone LGPL-3.0 or MPL-2.0 text
was found. The Alpine archive contains package metadata but no separate
license/copyright files found by name.

The following upstream texts are additionally bundled in the
licenses/upstream assets (line endings and trailing whitespace normalized):

- LGPL-3.0.txt: https://github.com/samba-team/samba/blob/talloc-2.4.4/lib/talloc/LICENSE (git blob 65c5ca88a67c30becee01c5a8816d964b03862f9).
- GPL-3.0.txt: https://github.com/spdx/license-list-data/blob/v3.26.0/text/GPL-3.0-only.txt (git blob f6cdd22a6c1fbc887e08a215cb4beb3c47048041).
- MPL-2.0.txt: https://github.com/spdx/license-list-data/blob/v3.26.0/text/MPL-2.0.txt (git blob ee6256cdb62a765749a71aae3abea32884301cd1).
- JGit-5.13.5.txt: https://github.com/eclipse-jgit/jgit/blob/v5.13.5.202508271544-r/LICENSE (git blob 1b85c64665f461a1ac948345c5f8034b751eda93).
- Joni-2.2.7.txt: https://github.com/jruby/joni/blob/joni-2.2.7/LICENSE (git blob 9341f05eee9c62c574656ff3c64f6463ce61bdde).
- JCodings-1.0.64.txt: https://github.com/jruby/jcodings/blob/jcodings-1.0.64/LICENSE.txt (git blob ed2a963f745f5b403e70ad96495331a5505fe12c).
- SLF4J-1.7.30.txt: https://github.com/qos-ch/slf4j/blob/v_1.7.30/LICENSE.txt (git blob 315bd4979f1558116a47bf33cea913c2b60c39f3).
- zlib-1.3.2.txt: https://github.com/madler/zlib/blob/v1.3.2/LICENSE (git blob b7a69d058e616651eae27b3f90c0b7fd36c099b2).
- musl-1.2.6.txt: https://github.com/ifduyue/musl/blob/v1.2.6/COPYRIGHT (git blob 2f15edc7a17936b15d563363a1e9b70aa3bcbc2b).
- JSch-2.28.7.txt: https://github.com/mwiede/jsch/blob/jsch-2.28.7/LICENSE.txt (git blob 303096bf35298ed19a9fc42c8fc91d1b955337ce).

New builds copy actual LICENSE/NOTICE/COPYRIGHT/COPYING/DEPENDENCIES/about.html
entries from resolved external JAR/AAR (also embedded classes.jar/libs jars)
into a content-addressed asset index, without downloading new artifacts.
Identical texts are stored once; all original paths remain in the index.
An offline reader opens these texts and the existing packaged notices.
The new APK must still pass the packaging checks.

### Audit of CI 401 APKs

Exact commit fbf0b5491c356485c02527c9293188a7f0cdfeba: both primary and
modern APKs were opened and compared independently. Both contain 112
runtime coordinates, 50 notice origins referring to 8 distinct texts
(32,228 bytes total), all ten previously added upstream files, and
22 identical native libraries across seven ABI directories. All eight
content-addressed texts matched their SHA-256 filenames.

ELF inspection of the ARM64 binaries shows defined ffi_call, ffi_prep_cif
and ffi_closure_alloc in libjnidispatch.so; the JNA 5.18.1 source tag has
the corresponding libffi copyright notice in native/libffi/LICENSE.
The libvosk.so exports Kaldi and OpenFst symbols, cblas_sgemm, sgetrf_
and dgesvd_; it contains CLAPACK diagnostics and identifies Android clang
19.0.1. DT_NEEDED contains only liblog, libm, libdl, libc. These findings
establish embedded code families, not exact static archive revisions.

The following texts are included from source. JNA is version-matched;
the Vosk-source files are evidence from the upstream build recipe
(blob ee538ebca8ace9599246c3256af0e66468f54b43), not proof of the exact
published 0.3.75 native build.

- JNA-5.18.1-LICENSE.txt: https://github.com/java-native-access/jna/blob/5.18.1/LICENSE (git blob 9d95afbeb58a153669393e633af39b48fd4ca94c).
- JNA-5.18.1-Apache-2.0.txt: https://github.com/java-native-access/jna/blob/5.18.1/AL2.0 (git blob f433b1a53f5b830a205fd2df78e2b34974656c7b).
- JNA-5.18.1-LGPL-2.1.txt: https://github.com/java-native-access/jna/blob/5.18.1/LGPL2.1 (git blob 3b204400cf3d548f93a0f4f8e85d41d7e39ecb59).
- JNA-5.18.1-libffi.txt: https://github.com/java-native-access/jna/blob/5.18.1/native/libffi/LICENSE (git blob 75d1bce11f9118ccfd96b24a2e49af078da1b469).
- Vosk-source-OpenBLAS-0.3.20.txt: https://github.com/OpenMathLib/OpenBLAS/blob/v0.3.20/LICENSE (git blob 22745000fc9132da66655b83e0a1659155db4f51).
- Vosk-source-CLAPACK-3.2.1.txt: https://github.com/alphacep/clapack/blob/v3.2.1/COPYING (git blob d7bf9538203d9f42681b2caf23010a97c4eac49b).
- Vosk-source-OpenFst.txt: https://github.com/alphacep/openfst/blob/master/COPYING (git blob d88414a46bf43c550cc8291827b40455c384c41e).
- Vosk-source-Kaldi.txt: https://github.com/alphacep/kaldi/blob/vosk-android/COPYING (git blob 5a5cab00a293b0056809fadf7498be9a7840d1dd).

### Native library inventory

| File / Файл | Компонент | Лицензия | Provenance status |
|---|---|---|---|
| libandroidx.graphics.path.so | AndroidX graphics path | Apache-2.0 | AndroidX |
| libdpai-jvm-compat.so | DP_IDE | Project code; linked toolchain notices apply | Local source |
| libdpai-native.so | DP_IDE | Project code; linked toolchain notices apply | Local source |
| libjnidispatch.so | JNA with libffi | Apache-2.0 OR LGPL-2.1-or-later; libffi MIT | Source tag; binary ffi symbols |
| libproot-loader.so | PRoot loader | GPL-2.0-or-later; linked toolchain notices apply | Pinned build |
| libproot.so | PRoot, talloc, musl, LLVM builtins | GPL-2.0-or-later; LGPL-3.0-or-later; MIT; Apache-2.0 WITH LLVM-exception | Pinned build |
| libvosk.so | Vosk with Kaldi/OpenFst/BLAS/LAPACK | Apache-2.0; upstream OpenBLAS/CLAPACK BSD-3-Clause; other notices require review | Embedded families confirmed; exact revisions unresolved |

The native table is checked against every packaged .so name. Each upstream
text named above is also checked for presence and byte equality with its
repository copy. These checks do not claim all per-file copyrights or
link-time obligations have been satisfied.

### Outstanding distribution checks

The Vosk Android AAR contains libvosk.so. The upstream Android build script
uses Kaldi, OpenFst and OpenBLAS/CLAPACK; upstream source:
https://github.com/alphacep/vosk-api/blob/master/android/lib/build-vosk.sh
and https://github.com/alphacep/vosk-api/blob/master/src/Makefile .
Exact embedded revisions, architecture-specific static dependencies
and required third-party notices have not yet been established for the
published Vosk Android 0.3.75 binary. Do not equate its Apache-2.0 label
with proof of compliance for every embedded component.

Remaining: verify exact native Vosk revisions and full static-dependency
notices, JNA/libffi binary-to-source mapping across ABIs, the source
and reproducible build mapping of the shipped Alpine packages, LLVM
exceptions and component copyrights, and distribution obligations for
GPL/LGPL/EPL/MPL including corresponding source and relinking where
applicable. No public release is authorized by this audit.

## Alpine rootfs 3.24.3

Extracted from both APKs of CI 394 (c0f1062fb2b5ed5370a8df86d4da67875f4fd13c),
assets/linux/rootfs.tgz, SHA-256
`4d3f80afaebd447c5591a63a73bde380a149fe8b2d85488cafabb2ff97551f50`.
The 16 rows are the P/V/L fields in lib/apk/db/installed, not estimates.
The APK check compares these rows and the hash against each built archive.
Source: https://gitlab.alpinelinux.org/alpine/aports (3.24-stable).

| Компонент | Версия | Лицензия |
|---|---|---|
| alpine-baselayout | 3.7.2-r1 | GPL-2.0-only |
| alpine-baselayout-data | 3.7.2-r1 | GPL-2.0-only |
| alpine-keys | 2.6-r0 | MIT |
| alpine-release | 3.24.3-r0 | MIT |
| apk-tools | 3.0.8-r0 | GPL-2.0-only |
| busybox | 1.37.0-r31 | GPL-2.0-only |
| busybox-binsh | 1.37.0-r31 | GPL-2.0-only |
| ca-certificates-bundle | 20261020-r0 | MPL-2.0 AND MIT |
| libapk | 3.0.8-r0 | GPL-2.0-only |
| libcrypto3 | 3.5.9-r0 | Apache-2.0 |
| libssl3 | 3.5.9-r0 | Apache-2.0 |
| musl | 1.2.6-r3 | MIT |
| musl-utils | 1.2.6-r3 | MIT AND BSD-2-Clause AND GPL-2.0-or-later |
| scanelf | 1.3.9-r1 | GPL-2.0-only |
| ssl_client | 1.37.0-r31 | GPL-2.0-only |
| zlib | 1.3.2-r1 | Zlib |

## Optional downloads (not in APK)

| Компонент | Версия | Лицензия | Source / Источник |
|---|---|---|---|
| Vosk Russian model | vosk-model-small-ru-0.22 | Apache-2.0 | https://alphacephei.com/vosk/models |
| Vosk English model | vosk-model-small-en-us-0.15 | Apache-2.0 | https://alphacephei.com/vosk/models |
| Python/JDK/pip guest packages | selected Alpine packages | package-specific; see installed database | https://pkgs.alpinelinux.org/ |
| Kotlin/JVM | 2.4.10 | Apache-2.0 and distribution notices | https://github.com/JetBrains/kotlin |
| python-lsp-server | 1.14 | MIT | https://github.com/python-lsp/python-lsp-server |
| ruff | 0.15.15 | MIT | https://github.com/astral-sh/ruff |
| pyright | 1.1.414 | MIT | https://github.com/microsoft/pyright |
| kotlin-lsp | 271.2085.0 | Apache-2.0 and proprietary JetBrains Air/Fleet parts | https://github.com/Kotlin/kotlin-lsp |
| Termux native JDK | OpenJDK 21 | GPL-2.0 WITH Classpath-exception-2.0 | https://github.com/termux/termux-packages |
| Android SDK | selected SDK tools | Android SDK License Agreement | https://developer.android.com/studio/terms |
| AAPT2 and AndroidIDE build tools | 35.0.2 / 34.0.4 | Apache-2.0 (AOSP) | https://github.com/AndroidIDE-Dev/platform-tools |

User-installed packages, provider CLIs and project dependencies vary; their
license terms are not automatically asserted by DP_IDE. See provenance for
pinned installers, source references and version-specific conditions.
