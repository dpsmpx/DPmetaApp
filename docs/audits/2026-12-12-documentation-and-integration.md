# Сверка документации и веток DP_IDE — 12 декабря 2026

Исходная ревизия `main` — `6cb25c4ef70579ae53fdd1c793a33240375bba19`.
В этой ревизии версия в `gradle.properties` — `0.4.0-dev.85`.
На том же SHA прошли строгая проверка, регрессия восстановления,
проверка интерфейса и сборка обоих APK. [Результаты CI](https://github.com/dpsmpx/DPmetaApp/actions/runs/48936522977)

## Документация

| Область | Источник актуальных сведений |
|---|---|
| Возможности приложения и устройство модулей | [README](../../README.md), [архитектура DP_IDE](../ARCHITECTURE.md), [архитектура AI](../../dpai/docs/ARCHITECTURE.md) |
| Чаты, модели, права и файлы | [Чаты](../CHAT_WORKSPACE.md), [быстрый старт](../AI_QUICK_START.md), [маршрутизация](../MODEL_ROUTING.md), [справка в приложении](../../app/src/main/assets/help.md) |
| Проверки, CI и сборка | [Процесс студии](../PROCESS.md), [процесс AI](../../dpai/docs/PROCESS.md), [сборка на устройстве](../BUILD_ON_DEVICE.md), [места сборки](../ANDROID_BUILD_TARGETS.md), [выпуски](../RELEASE.md) |
| Контракты, разрешения и данные | [Контракт AI](../../dpai/docs/INTEGRATION_CONTRACT.md), [конфиденциальность](../PRIVACY.md), [подготовка Google Play](../PLAY_RELEASE.md) |
| План и критерии приёмки | [ROADMAP](../../ROADMAP/ROADMAP.md), [TODO студии](../../TODO.md), [остаток AI](../../dpai/docs/REMAINING_WORK.md), [проверка на устройстве](../../dpai/docs/DEVICE_CHECK.md) |

Текущие руководства сверены с манифестами, настройками Gradle, workflow,
кодом и результатами проверок. В датированных срезах сохранены условия и
результаты исходных испытаний. Полная физическая приёмка, проверки живых
API и запуски на 24/48 ч остаются открытыми.
[Сценарии приёмки](../../TODO.md) · [План устойчивости](../../dpai/docs/direction/ROADMAP/19-stability-audit.md)

## Ветки и перенос наработок

На момент сверки было 307 удалённых веток и 0 открытых PR. Вершины 291
ветки входят в историю исходного `main`. У 16 веток вне его истории 14
уникальных вершин. Сверка использовала историю коммитов и содержимое
отличий от общего предка.

| Ветки вне истории исходного `main` | Результат сверки |
|---|---|
| `build/api-acceptance-intent-20261202` | Долговечное намерение и привязка к точному объекту Git реализованы в `ApiTaskRunStore` и `Orchestrator`. Соответствующие регрессии входят в текущие `ApiTaskRunStoreTest` и `ReviewFlowTest`. [Отличия ветки](https://github.com/dpsmpx/DPmetaApp/compare/6cb25c4ef705...432374ffe5b0) |
| `build/api-session-model-20261202`, `work/api-session-model-20261202` | Чтение API-привязки из исходного JSON есть в `SessionCodec`. Проверка обязательного CLI-слота есть в `SessionCommandsTest`. [Отличия ветки](https://github.com/dpsmpx/DPmetaApp/compare/6cb25c4ef705...77bad6dffdbc) |
| `build/api-task-launch-preparation-20261202`, `work/api-task-launch-preparation-20261202` | Единственное отличие повторяет уже включённую проверку CLI-слота. [Отличия ветки](https://github.com/dpsmpx/DPmetaApp/compare/6cb25c4ef705...284875b031db) |
| `build/native-android-jdk-20261123` | Исходный прототип заменён установщиком `AndroidNativeJdk` с изолированным bootstrap, проверкой JDK и профилями Android SDK. [Отличия прототипа](https://github.com/dpsmpx/DPmetaApp/compare/6cb25c4ef705...874a36aa7286) · [Текущий установщик](../../dpai/ui/src/main/kotlin/com/dpsmpx/dpai/ui/AndroidNativeJdk.kt) |
| `build/token-quota-integrity-20261210` | Проверки отрицательных счётчиков, переполнения и отсутствующей привязки входят в `TaskQuota` вместе с регрессиями. [Отличия ветки](https://github.com/dpsmpx/DPmetaApp/compare/6cb25c4ef705...957415a125bf) |
| `apk-0.1.0-dev.1-2026-10-11`, `apk_debug`, `linux-debug`, `linux_debug`, `windows_debug` | Вершины хранят архивы агента, APK или сборки DPpass с суммами. Источник сборок хранится в истории соответствующего проекта. [Порядок выпусков](../RELEASE.md) |
| `ccr-2310d434-reminder-answers`, `ccr-dc77131a-debts`, `ccr-dc77131a-dppass`, `ccr-dc77131a-dppass-subname` | Отличия относятся к DPpass, который ведётся в своём репозитории по D-174. Долг геоданных закреплён в корневом `TODO.md` со ссылкой на исходный коммит. [Границы репозиториев](../direction/REPOSITORY_HANDOFFS.md) · [Долг DPpass](../../TODO.md) |

Сверка семи веток разработки DP_IDE подтвердила, что их применимые
изменения уже представлены в `main`. Итоговая рабочая ветка содержит
актуализацию документации и справки приложения поверх `6cb25c4ef`.
