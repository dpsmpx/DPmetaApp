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
