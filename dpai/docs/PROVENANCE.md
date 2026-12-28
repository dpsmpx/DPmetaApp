# Происхождение

Откуда взято всё, что в репозитории написано не здесь: зависимости,
инструменты сборки, двоичные файлы, идеи из других проектов (D-16,
D-17). `tools/verify/check_dependencies.py` сверяет таблицу §2 с
`gradle/libs.versions.toml`.

## 1. Правила

- Код неизвестного происхождения не принимается.
- Зависимость — с версией, лицензией, источником и датой проверки.
- Двоичный файл — только записанный здесь с SHA-256.
- Идея из другого репозитория экосистемы — со ссылкой `Проект:номер` или
  `Проект:путь`; код закрытых репозиториев сюда не переносится (D-16).

## 2. Зависимости

17 ноября 2026 проверена недостающая сумма транзитивного POM
`org.jetbrains.kotlinx:kotlinx-coroutines-bom:1.8.0` сборочных плагинов:
SHA-256 `1239e9dbe1397cd5971342956b2511bc3ace7b641842e4372a088dcfa8b9ad55`.
Файлы из Maven Central (`repo.maven.apache.org`) и его зеркала Google
(`maven-central.storage-download.googleapis.com`) совпали побайтно.
Сумма добавлена в реестры корня и подсистемы; строгая проверка зависимостей
сохранена. Версии прямых зависимостей не менялись.

Тем же способом сверены метаданные холодной сборки: POM
`com.google.guava:guava-parent:33.4.0-jre`, Gradle module metadata
`org.junit:junit-bom:5.10.2` и `org.junit:junit-bom:5.11.0-M2`.
Оба источника совпали; SHA-256 записаны в обоих реестрах проверки.
Дополнительно сверены POM `org.apache.groovy:groovy-bom:4.0.29`, POM и
module metadata `org.junit:junit-bom:5.10.1`, POM
`org.jetbrains.kotlinx:kotlinx-coroutines-bom:1.6.4`.

10 декабря 2026: после CI #278 convention-сборка для Kotlin DSL 6.7.6
использует правило Gradle `useModule` для уже присутствующей реализации
`org.gradle.kotlin:gradle-kotlin-dsl-plugins:6.7.6` вместо отдельного маркера.
Версия выбирается по запросу Gradle; правило ограничено ровно 6.7.6.
В обоих реестрах до изменения были SHA-256 jar
`25f9dfe83fee8d12408aca94c8b596d2ebdb7331730fad815d5470ccb92aaeb0`
и module metadata
`9e6127e1412675f5294b5324ccfde26f12a95c024e230353da2f9fe6318f43f1`.
Новые репозитории, зависимости и исключения проверки не добавлены.
Кеш CI содержит файлы и метаданные Gradle, сохраняется только после
успешной строгой проверки; ключ зависит от версий, конфигурации сборки
и реестров проверки. Кеш не заменяет проверку SHA-256.
Приёмка холодной сборки с прямым правилом ещё не проведена.

<!-- provenance: begin -->
| Компонент | Версия | Лицензия | Куда попадает | Источник | Проверено |
|---|---|---|---|---|---|
| `re2j` (RE2/J) | 1.8 | BSD-3-Clause (Go License) | только модель правил пульта DPmetaApp (`:core:model`); ядро dpai не зависит от библиотеки (`DPmetaApp:D-141`) | Maven Central, `com.google.re2j:re2j`; лицензия поставляется пультом | 14 ноября 2026 |
| `kotlin` (Kotlin Gradle Plugin, плагин компилятора Compose, stdlib, kotlin-test) | 2.4.20 | Apache-2.0 | stdlib — во время выполнения; остальное — сборка и тесты | Maven Central, `org.jetbrains.kotlin` | 6 октября 2026 |
| `junit` (JUnit BOM, Jupiter, Platform Launcher) | 6.1.3 | EPL-2.0 | только тесты | Maven Central, `org.junit` | 6 октября 2026 |
| `agp` (Android Gradle Plugin) | 9.4.1 | Apache-2.0 | только сборка: classpath `build-logic` (D-102), модули Android | Google Maven, `com.android.tools.build` | 7 октября 2026 |
| `compose-bom` (Compose BOM: Material 3, UI, Foundation, Runtime) | 2026.09.00 | Apache-2.0 | приложение Android во время выполнения | Google Maven, `androidx.compose` | 7 октября 2026 |
| `activity-compose` (AndroidX Activity Compose) | 1.13.0 | Apache-2.0 | приложение Android во время выполнения | Google Maven, `androidx.activity` | 7 октября 2026 |
| `androidx-core` (AndroidX Core: `FileProvider`, `toUri`) | 1.18.0 | Apache-2.0 | пульт (`:app`) для экспорта и уведомлений (`DPmetaApp:D-67`). Для `chatui` только транзитивно через `activity-compose` | Google Maven, `androidx.core` | 28 ноября 2026 |
| `vosk-android` (Vosk Android; с ним JNA 5.18.1) | 0.3.75 | Apache-2.0; JNA доступна под Apache-2.0 или LGPL-2.1-or-later | `chatui`: резервное распознавание речи в приложении Android. Модели загружаются отдельно | Maven Central, `com.alphacephei:vosk-android`, `net.java.dev.jna:jna` | 4 декабря 2026 |
| `jgit` (Eclipse JGit; с ним JavaEWAH 1.1.13 — Apache-2.0, SLF4J API 1.7.30 — MIT) | 5.13.5.202508271544-r | EDL-1.0 (BSD-3-Clause) | пульт DPmetaApp (`:core:git` → приложение) во время выполнения — клоны репозиториев (`DPmetaApp:D-65`); ветка 5.13 — последняя для Java 8, на Android без недостающих API JDK 11+ | Maven Central, `org.eclipse.jgit` | 4 ноября 2026 |
| `jsch` (JSch, форк mwiede) | 2.28.7 | BSD-3-Clause, ISC | модуль `jsch` → приложение Android во время выполнения | Maven Central, `com.github.mwiede` | 7 октября 2026 |
| `sora` (Sora Editor и language-textmate) | 0.24.7 | LGPL-2.1-or-later; tm4e — EPL-2.0, Joni/JCodings — MIT, Gson — Apache-2.0, SnakeYAML Engine — Apache-2.0 | только Android: нативное поле и локальная подсветка (D-136); исходные грамматики проекта, без внешнего кода | Maven Central, `io.github.rosemoe`; исходники Rosemoe/sora-editor | 12 ноября 2026 |
| `apksig` (Android apksig) | 9.4.1 | Apache-2.0 | только Android во время выполнения: подпись APK ключом автора из Android Keystore и проверка подписи (D-157); та же версия уже приходит с `agp` в сборку и проверена в `verification-metadata.xml` | Google Maven, `com.android.tools.build` | 13 ноября 2026 |
| `robolectric` (Robolectric) | 4.17 | MIT; транзитивные — как у DPpass (`DPpass:docs/PROVENANCE.md`) | только тесты `:shell` корня DPmetaApp и только по свойству `dpmeta.screenshots` — снимки экранов на JVM (`DPmetaApp:docs/SCREENSHOTS.md`); в APK и обычную сборку не попадает | Maven Central, `org.robolectric` | 13 ноября 2026 |
| `junit4` (JUnit 4) | 4.13.2 | EPL-1.0 | там же: API запускателя Robolectric; запуск — `junit-vintage-engine` из JUnit BOM | Maven Central, `junit` | 13 ноября 2026 |
| `robolectric-android-all` (образ «Android целиком», SDK 36) | 16-robolectric-13921718-i7 | Apache-2.0 | там же: образ, который ждёт Robolectric 4.17; берётся Gradle со сверкой суммы в `verification-metadata.xml` | Maven Central, `org.robolectric` | 13 ноября 2026 |
| `robolectric-android30` (образ SDK 30) | 11-robolectric-6757853-i7 | Apache-2.0 | только тесты виджета `:shell` DPmetaApp при `dpmeta.test.sdk=30`, в APK не попадает; SHA-256 закреплены в проверке Gradle корня | Maven Central, `org.robolectric`; версия из DefaultSdkProvider 4.17 | 14 ноября 2026 |
<!-- provenance: end -->

Модели резервной диктовки скачиваются по запросу. Студия включает движок
и его лицензию, а перед распаковкой модели проверяет размер архива и
SHA-256. У моделей лицензия Apache-2.0. [Каталог Vosk](https://alphacephei.com/vosk/models)

| Модель | Размер архива, байт | SHA-256 |
|---|---:|---|
| `vosk-model-small-ru-0.22` | 46236750 | `961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4` |
| `vosk-model-small-en-us-0.15` | 41205931 | `30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498` |

Предпросмотр на ПК (D-169) кладёт в домашний каталог ПК init-скрипт, который
на один запуск добавляет тестам модуля проекта Robolectric 4.17 и JUnit 4.13.2
(версии закреплены в ресурсе `ui/src/main/resources/com/dpsmpx/dpai/ui/preview/dpai-preview.init.gradle.txt`).
Скачивает их Gradle на ПК из репозиториев самого проекта; суммы сверяет только
`verification-metadata.xml` проекта, если он есть, — приложение их не проверяет
(угроза T27). В APK DPmetaApp они не попадают.

Версии совпадают с теми, что закреплены в `DPpass:gradle/libs.versions.toml`
на 6 октября 2026: одна связка Kotlin и JUnit на экосистему проще в
сопровождении.

Зависимости модуля `android` (D-34) — последние стабильные на 7 октября
2026; ядро от них не зависит. Compose BOM 2026.09.00 требует compileSdk 37
(платформа `android-37.0`); targetSdk остаётся 36.

Инструменты Android SDK для нативного кода модуля `android` (D-75, шаг 3;
D-17 — только в нём): NDK 28.2.13676358 и CMake 3.22.1 — версии, которые
AGP 9.4.1 берёт по умолчанию; Apache-2.0 и другие свободные лицензии
инструментов, в APK попадает только собранный `libdpai-native.so` из
своего кода (`android/src/main/cpp/`). Ставятся через `sdkmanager
"ndk;28.2.13676358" "cmake;3.22.1"` (23 октября 2026).

Установка SDK пользователем (D-185) подтверждает только лицензию явно
выбранных платформы, build-tools и NDK. Глобальный `sdkmanager --licenses`
не вызывается: лицензии прочих пакетов каталога не принимаются.

## 3. Gradle

| Что | Значение |
|---|---|
| Версия | 9.8.0 |
| Дистрибутив | `gradle-9.8.0-bin.zip`, SHA-256 `bafd5ce9cfaea0fbccfdc8439a1ac42fbd4cd9c89dc9a988228d8a2639a58e6c` (по `services.gradle.org`; совпадает с `DPpass:gradle/wrapper/gradle-wrapper.properties`) |
| `gradle/wrapper/gradle-wrapper.jar` | SHA-256 `238e777fcddd7e34f9708186085def2abd6e08e658505b38718d79d74c21abd5` (по `gradle-9.8.0-wrapper.jar.sha256`) |
| Мастер нового проекта (D-181) | `gradlew`, `gradlew.bat`, `gradle-wrapper.jar` и `gradle-wrapper.properties` этой сборки (Apache-2.0) копируются задачей `newProjectAssets` в assets `newproject/` APK и оттуда — в Gradle-шаблоны; второй копии в репозитории нет |

## 4. Двоичные файлы

| Файл | SHA-256 | Откуда |
|---|---|---|
| `gradle/wrapper/gradle-wrapper.jar` | `238e777fcddd7e34f9708186085def2abd6e08e658505b38718d79d74c21abd5` | Gradle 9.8.0, §3 |
| `providers/src/test/resources/chat-images/static.heic` | `0d5c930fa558e7a17f5bda6758c85ab175bdc4ededba2f2c9ae8fa1fd7fec494` | Однотонное изображение RGB 16×16 сгенерировано Pillow 13.0.0 и pillow-heif 1.9.0. Только JVM-тесты. |
| `providers/src/test/resources/chat-images/static.heif` | `498af9002d02644afa6c2155426a368ff0c1a3123a437eed1f5d3ba4bdb68bb7` | То же изображение с общим профилем `mif1` в `ftyp`. Только JVM-тесты. |

Загружаемые сборкой приложения для Linux-среды (D-75, D-115; прежде —
пробника B2, D-80) — в репозитории их нет: задача `linuxFiles` в
`android/build.gradle.kts` загружает файлы в `~/.gradle/caches/dpai-linux`
и сверяет по суммам ниже, иначе сборка падает (`docs/EXECUTION_MODEL.md`,
§8). minirootfs — в APK без изменений; proot — собран из исходников форка
Termux скриптом `tools/linux/build-proot.sh` (D-115): код proot не изменён,
к каждой единице подключён `tools/linux/proot-musl-compat.h`. Текст GPL-2.0 —
`android/linux/GPL-2.0.txt`, ссылки на исходники и лицензии вшитого —
`android/linux/NOTICE.txt`.

| Файл | SHA-256 | Лицензия | Откуда и как проверено |
|---|---|---|---|
| `alpine-minirootfs-3.24.3-aarch64.tar.gz` | `4d3f80afaebd447c5591a63a73bde380a149fe8b2d85488cafabb2ff97551f50` | пакеты Alpine (busybox GPL-2.0-only, musl MIT, apk-tools GPL-2.0-only и др.) | `dl-cdn.alpinelinux.org/alpine/v3.24/releases/aarch64`; сумма совпала с `latest-releases.yaml` и `.sha256` выпуска (подписи GPG у minirootfs нет), 23 октября 2026 |
| исходники proot: `github.com/termux/proot`, коммит `52d65a4dc140ca554d241a1438ddd4f6b00c9813` (тег `v5.1.107.102`) | — (закрепляет коммит git) | GPL-2.0-or-later | версия, которую выпускает пакет proot Termux (`termux-packages:packages/proot/build.sh`), 9 ноября 2026; загружается `git fetch` по коммиту, правленое дерево — отказ сборки |

Sysroot сборки proot — пакеты Alpine 3.24 `main` (в APK из них — только то,
что статически вшито в proot: `libc.a` musl и `libtalloc.a`). Суммы — по
загрузке `apk fetch` 9 ноября 2026 (talloc обновлён 28 декабря 2026, Actions 52230740786): подпись `APKINDEX` ключом Alpine своей
архитектуры и контрольную сумму пакета в индексе проверил apk.

| Пакет | SHA-256 aarch64 (APK) | SHA-256 x86_64 (проверки на хосте) | Лицензия |
|---|---|---|---|
| `musl-dev-1.2.6-r3` | `45afe0a9f78de3402b6b5d11f5153ed955bf59d59b45344d9c3fed9f4bbf2f66` | `310b51cff12e1d5ce5f135c558a82e2550427da5465bbd16c9ff9b05e63ee3d9` | MIT |
| `linux-headers-7.0.0-r1` | `d61656e81116040ebac0bc8d9046a3ba97f01a00ee085809103576e8a437468f` | `c4535f3f0dc6fd4d80efa7ff2a7a72a2d3f8dae31e2587c0785cc3243889cdf2` | GPL-2.0-only (заголовки — только для сборки) |
| `talloc-dev-2.6.0-r0` | `9612b557103036026e2dd425291221da419c8da2b7887d563d48da4de1f47f9f` | `44d7b8efbe70b1a363ee59e39df68a29cf6bc5710043cf74cc04ea49309b748b` | LGPL-3.0-or-later |
| `talloc-static-2.6.0-r0` | `86dc8131d334a4778c4b0e44b20dea85d1122ee7ad6a7c958e2d5986eee66d2a` | `9143c9b0761edd1a51d8b9d0d8529b6098e2f72bec32f27392596a64379b5938` | LGPL-3.0-or-later |
| `bsd-compat-headers-0.7.2-r6` | `16b7f8b09b067649dfcfb25e366ffcf781fffb9a60e96fc14001f88035b10389` | `185af20c670894721f8b5bc9be1294bd42cc698b4ab6b782880ff5cedbf98b98` | BSD-2-Clause AND BSD-3-Clause (`sys/queue.h` — только для сборки) |

Компилятор — clang из NDK (`android/build.gradle.kts`, `ndkVersion`); его
`libclang_rt.builtins` вшиты в proot (Apache-2.0 WITH LLVM-exception).
Сборка воспроизводима: пути машины сборки в итог не попадают
(`-ffile-prefix-map`), и две сборки из разных каталогов совпали байт в байт.
Итог с NDK 28.2.13676358 на Linux x86_64, 9 ноября 2026: `libproot.so` —
`c046291a578e5f0a8b6af66b13fd2b848364f15a9bba4be9ef67288a23f05195`,
`libproot-loader.so` — `54cf685e738b8c362badf98a4c01fb67c0a7b292de5d0dad91735fced80abd50`
(сверка, а не замок сборки: другой clang даёт другие байты).

Для проверок на машине сборки — те же выпуски для x86_64; в APK и в
репозиторий не идут: `tools/linux/host-env.sh` загружает их в каталог
среды, сверяет по суммам ниже и собирает proot для x86_64 тем же скриптом
(`docs/TESTING.md`, «Слои»). Суммы — по загрузке по HTTPS 9 ноября 2026,
цепочка подписей Alpine для minirootfs не сверялась: среда — только для тестов.
Списки фильтра seccomp приложений Android (Apache-2.0, AOSP) читает
`tools/linux/android-seccomp.py` — имитация фильтра телефона для проверок.

| Файл | SHA-256 | Лицензия | Откуда |
|---|---|---|---|
| `alpine-minirootfs-3.24.3-x86_64.tar.gz` | `f8e1cafba9b1b283b5d30d06f9885c8d2bc161ffe9083ade8e2e157813a53407` | как у aarch64 выше | `…/v3.24/releases/x86_64` |
| `SYSCALLS.TXT` | `c3c72838cf1d4e8832941fe50ff520eae5d34829e20d2fbf5d3368bdd3209216` | Apache-2.0 | `android.googlesource.com/platform/bionic`, `libc/`, коммит `361ba86734fb2821a6adcfdf775db8abd04e0de0` (ветка `android15-release`) |
| `SECCOMP_ALLOWLIST_COMMON.TXT` | `e7a43bd655a012562770d84891e1f2671321f19a1395eb2df924a6f9262e234c` | Apache-2.0 | там же |
| `SECCOMP_ALLOWLIST_APP.TXT` | `399da338f268dd52d9fe5ad66a023317158f28b4889d7d110c3c54f3a3d44f43` | Apache-2.0 | там же |
| `SECCOMP_BLOCKLIST_COMMON.TXT` | `41861b21a4471444a9987386726f93bac546921dd1b3ec912f20cdc53b2ac761` | Apache-2.0 | там же |
| `SECCOMP_BLOCKLIST_APP.TXT` | `e263498e629301339a121703960458bf305ec6e559907bf6ae12d4b56c275d96` | Apache-2.0 | там же |
| `SECCOMP_PRIORITY.TXT` | `69719591740fe41a2d9662579d93a7874364fea9d341f348d0cba71ade5411da` | Apache-2.0 | там же |

### Android SDK в Linux приложения по кнопке (D-185)

В APK и репозиторий не входит: загружается в госте по согласию автора с
лицензией Android SDK (`developer.android.com/studio/terms`).

Перед SDK устанавливается отдельный Android/Bionic JDK 21 в виртуальном
префиксе PRoot (`AndroidNativeJdk`): не копируется из данных Termux и не
зависит от установки Termux на телефоне. Официальный bootstrap
`bootstrap-2026.02.12-r1+apt.android-7/bootstrap-aarch64.zip` из
`termux/termux-packages` имеет SHA-256
`ea2aeba8819e517db711f8c32369e89e7c52cee73e07930ff91185e1ab93f4f3`
(закреплён самим `termux/termux-app/app/build.gradle`). Ссылки восстанавливаются
из `SYMLINKS.txt` по процедуре `TermuxInstaller.java`, затем APT устанавливает
пакет `openjdk-21` и транзитивные зависимости из подписанного репозитория
Termux. Исходный код OpenJDK — GPL-2.0 с Classpath Exception; у отдельных
пакетов bootstrap свои лицензии. Дистрибутивы скачиваются в данные приложения
после действия пользователя, в APK не включены. См.
`dpai/docs/research/2026-11-23-native-jdk-termux.md`.

| Что | Версия | SHA-256 | Откуда и как проверено |
|---|---|---|---|
| `commandlinetools-linux-14742923_latest.zip` | cmdline-tools 20.0 | `04453066b540409d975c676d781da1477479dde3761310f1a7eb92a1dfb15af7` | `dl.google.com/android/repository`; архив и запуск `sdkmanager --version` проверены 23 ноября 2026. В 23.0 sdkmanager скачивает отдельный Android CLI; в 20.0 — запускается в JVM без CLI |
| `platforms;android-37.0`, `build-tools;36.1.0`, `ndk;29.0.14206865` (x86_64) | — | суммы сверяет `sdkmanager` по манифесту Google | `dl.google.com`; для compileSdk 37 идентификатор платформы содержит `.0` |
| `aapt2-arm64-v8a` | статический AndroidIDE-Dev platform-tools v35.0.2 | `db737b3bbee99dd8a9e56108cc05d032597874d3f8ac557a69f3c5de5efaf57f` | `https://github.com/AndroidIDE-Dev/platform-tools/releases/download/v35.0.2/aapt2-arm64-v8a`; SHA-256 GitHub Release + независимое скачивание и сверка 23 ноября 2026; AAPT2 из AOSP, Apache-2.0 |
| `build-tools-34.0.4-aarch64.tar.xz` | статические `zipalign`, `aidl`, `aapt`, `split-select` AndroidIDEOfficial v34.0.4 | `4bbbdeee608ff8d3a2c1534d0a5270305a02b1f200403a536c75ac84c41e52fa` | `https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/v34.0.4/build-tools-34.0.4-aarch64.tar.xz`; скачано и SHA-256 сверена 23 ноября 2026, ELF-программы без PT_INTERP, исходники инструментов AOSP Apache-2.0 |
| NDK для linux-arm64, альтернативный AAPT2 | по выбору автора | вводит автор вместе с адресом | сборки сообщества; приложение сверяет SHA-256, совместимость доказывает отдельная проба |

## 5. Идеи из экосистемы

ТЗ, §5 велит взять проверенные идеи других репозиториев автора. Здесь —
что взято и откуда; код не переносился, написан заново.

| Идея | Откуда | Где здесь |
|---|---|---|
| `Outcome` и `Diagnostic` с причинами, коды — публичный контракт | `DPpass:docs/direction/DECISIONS.md`, D-22 | `core`, D-05 |
| `Secret` и `Redactor` по умолчанию | `DPpass:docs/direction/DECISIONS.md`, D-11 | `core`, D-14 |
| `Clock` и тесты без сна | `DPpass:docs/direction/DECISIONS.md`, D-21 | `core`, D-07 |
| Журнал решений с проверкой у каждого, план с критериями выхода, прогресс в README строит скрипт | `DPpass:docs/direction/` | `docs/direction/`, `tools/verify/readme_progress.py` |
| Таблица модулей как источник направлений зависимостей | `DPpass:docs/ARCHITECTURE.md`, §2 | `docs/ARCHITECTURE.md`, §2 |
| Уровни проверки static/affected/full, plan, report | `DP-Verify:README.md` | `tools/verify/`, D-16 |
| Ссылки `Проект:номер`, общие принципы E-01…E-13 | `DPmeta:docs/NAMING.md`, `DPmeta:docs/PRINCIPLES.md` | `CLAUDE.md`, D-18 |
| Хук начала сессии с ветками невлитой работы | `DPlang:.claude/hooks/session-start.sh` | `DPmetaApp:.claude/hooks/session-start.sh` (D-55) |
| Подпись APK ключом автора на телефоне: пароли из `~/.gradle/gradle.properties` только в окружение, сверка сертификата | `~/dppass-build/build.sh` автора (вне репозитория, `DPmetaApp:D-31`), `DPpass:tools/release/sign_apks.py` | [resign-apk.sh — прежний код](https://github.com/dpsmpx/DPmetaApp/blob/944db715280cd6aee065e01a3ecc69edfaf24215/dpai/tools/termux/resign-apk.sh) |

## 6. Идеи из внешних проектов

### Агент проекта, 13 декабря 2026

Сравнение с [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness/tree/bb6cdc38265d7e445b9ae6e18ff025cc918a9b87/.agents/notes/archived/architecture)
(MIT, материалы об архитектуре). Реализация на Kotlin собственная.

| Область | Ориентир | Решение DP_IDE |
|---|---|---|
| План | `2026-07-20-todo-event-ownership` | Разбор графа и предложение модели остаются в TaskPlan. Панель хранит результаты отдельно от очереди задач, пользователь подтверждает выполнение. |
| Контекст | `2026-08-11-trajectory-conversation-context-assembly` | Сведения о шаге и заметки проходят существующие проверки контекста и вложений. Предпросмотр показывает только выбранные данные. |
| Навыки | `2026-08-09-layered-skill-registry`, [Agent Skills](https://agentskills.io/specification) | Локальные инструкции ограничены деревом и профилем. Загружается текст явно выбранного навыка. Автозапуск стороннего кода из проекта исключён. |

### Результаты инструментов и циклы, 13 декабря 2026

Сравнили три открытых проекта на закреплённых ревизиях. Реализация на
Kotlin собственная, без внешнего кода, подсказок и новых зависимостей.

| Источник | Наблюдение | Решение DP_IDE |
|---|---|---|
| [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness/blob/bb6cdc38265d7e445b9ae6e18ff025cc918a9b87/.agents/notes/implemented/architecture/2026-11-13-ptc-output-truncation.md) | Переполнение вывода не должно обрывать выполнение и скрывать ошибку | Ограничиваем представление для модели после вызова, сохраняем статус и код завершения. Временные полные логи на телефоне не создаём. |
| [Codex](https://github.com/openai/codex/blob/002f77520466e64bb3bf522eed542608409a394a/codex-rs/utils/string/src/truncate.rs) | При сокращении полезны начало, конец и явная граница | Собственный расчёт по UTF-16 с учётом маркера, без разрыва суррогатных пар. Общий бюджет на раунд для нескольких инструментов. |
| [Gemini CLI](https://github.com/google-gemini/gemini-cli/blob/1ae374fd57f77d95d0860c506b7e0c235cc0e085/packages/core/src/services/loopDetectionService.ts) | Повторяться может цепочка разных действий | Сравниваем отпечатки только полностью неудачных раундов. Порядок вызовов внутри раунда и новые ID не маскируют повтор. Дополнительный запрос модели для классификации не нужен. |

Продолжение, передача шага и отзыв прав опираются на собственные механизмы
DP_IDE — статусы ChatEntry, хранилище AgentBook, постановку NewTaskForm
и проверку режима ApiChatAccess при вызове инструментов. Для приёмки файлов
используются ContextTree и TextFile. Сравнение фактических ходов опирается
на существующие записи ChatWork и ChatTools, отдельно от симуляции затрат
в EfficiencyBenchmarkTest.

Открытые проекты вне экосистемы автора. Берётся идея, код и тексты
пишутся здесь заново; дата — когда проект прочитан.

| Идея | Откуда | Лицензия, дата | Где здесь |
|---|---|---|---|
| Роли ревью (код, безопасность) отдельно от исполнителя; оценка попыток pass@k | `https://github.com/affaan-m/everything-claude-code` (`agents/code-reviewer.md`, `agents/security-reviewer.md`, `skills/eval-harness/SKILL.md`); прочитан форк `WorldFlowAI/everything-claude-code`, коммит `432485b` | MIT (файл `LICENSE` — в исходном проекте, у форка его нет), 22 октября 2026 | D-73 |

## Закреплённые npm-установщики (аудит A-05, 11 ноября 2026)

Кнопка установки использует точные версии из публичного npm registry;
существующие установки автоматически не обновляются. Лицензии: Codex —
Apache-2.0, Gemini CLI — Apache-2.0, Claude Code — собственная лицензия
Anthropic. Метаданные `dist.integrity` (SHA-512) опубликованных пакетов:

| Пакет | Версия | dist.integrity |
|---|---|---|
| @openai/codex | 0.167.1 | sha512-39uApTRT9bkhE8tMXTIfZxaZ27oi7hPqWoF2Coyp+iQFAD3NVHgH838IYVUfJaX85leMSP2s4JOmVw0mMSCN5Q== |
| @google/gemini-cli | 0.68.0 | sha512-eq7AWY+YCijNGKVwyiRjN+GuOdXU/djuOZhX18p+HDmNyUqFdqH7C5V6vDJLl1uffhRPhGijePV+YvY8lymrbQ== |
| @anthropic-ai/claude-code | 2.1.322 | sha512-oP7oW4vM5DREWfL1jn4JSGlmLcrJ5QmppgADrVNJBUPiC1mQ5YvRrke0on+YZ/3QhKIaCJtdr6jPvehcAQIHLQ== |

Источники: https://registry.npmjs.org/@openai/codex/0.167.1 ,
https://registry.npmjs.org/@google/gemini-cli/0.68.0 ,
https://registry.npmjs.org/@anthropic-ai/claude-code/2.1.322 .
Это закрепление пакетов верхнего уровня, не полный lock всех транзитивных
зависимостей npm. Скрипты установки не отключены: Claude устанавливает
нативный исполнитель через install.cjs. Проверка APK на телефоне требуется.

## Поле редактора Sora

12 ноября 2026: выбран стабильный 0.24.7 (Maven metadata, обновление
17 октября 2026). Исходники изучены по sources.jar того же выпуска;
лицензия LGPL-2.1-or-later, уведомление и текст лицензии включаются в APK.
Нативное поле подключается как библиотека, исходники Sora не изменены.
Грамматики/темы в android/src/main/assets/editor написаны в этом проекте.

| Артефакт | SHA-256 |
|---|---|
| editor-0.24.7.aar | cdfdacdb3ac8605b190768d93f504935400c9aa37b773dc6f6c840311faf2b4c |
| language-textmate-0.24.7.aar | eca50e81595cd4cf1f677cca12c5fa2203d6051eaf87dabc7e7489413dd098f1 |

## Контракт дополнения kotlin-lsp 271

D-211 использует контракт команды jetbrains.kotlin.completion.apply,
изученный в официальном исходнике выпуска 271.2085.0, commit
ce29f8446ba2d60ba914d23dd8ddf2f1b410dc6e:
[LSCompletionProviderHelper](https://github.com/Kotlin/kotlin-lsp/blob/ce29f8446ba2d60ba914d23dd8ddf2f1b410dc6e/features-impl/common/src/com/jetbrains/ls/api/features/impl/common/completion/LSCompletionProviderHelper.kt)
и Kotlin FileForModificationProvider. Заголовок исходника — Apache-2.0.
Код не копировался: реализован ограниченный клиент протокола, с честным
отказом от немедленной записи и последующей проверкой правки буфера.
Новая закреплённая сборка проверяется живым сценарием заново.

D-213: --help закреплённой 271.2085.0 отделяет --system-path от баз индекса.
Публичная InitializeOptions.indexDir и подтверждение
capabilities.experimental.indexDir используются её официальным клиентом:
[vscode-extension-core](https://github.com/Kotlin/kotlin-lsp/blob/ce29f8446ba2d60ba914d23dd8ddf2f1b410dc6e/vscode-extension-core/src/lspClient.ts).
Каталог выбирает приложение; произвольный путь ответа не используется
для удаления. Живой тест проверяет и ответ, и реальные файлы RocksDB.

### Проектный режим API, D-214

Собственная обвязка официальных протоколов, без новых библиотек:
[OpenAI function calling](https://platform.openai.com/docs/guides/function-calling),
[stateless Responses](https://platform.openai.com/docs/guides/reasoning),
[Gemini function calling](https://ai.google.dev/gemini-api/docs/function-calling).
Responses использует store=false и сохраняет reasoning.encrypted_content
в памяти продолжения; Gemini возвращает исходные parts с thoughtSignature.
Ключ передаёт прежний HTTP-транспорт, инструменты исполняет общая защита проекта.
