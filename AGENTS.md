# AGENTS.md (он же 4llm.md)

Правила для любого агента, работающего с этим репозиторием. Люся (Minis) читает этот файл
через скилл `development`; opencode / Cursor / Codex подхватывают его сами как `AGENTS.md`.
Имя «4llm» — синоним, содержимое одно.

## Что это
Lucia — Android-приложение (Kotlin, Jetpack Compose) — автономный агент-компаньон.
Тот же код собирается двумя flavor'ами; основной для сборки — `github`, `debug`.

## Раскладка
- `src/android/app/src/main/java/com/openminis/app/` — весь код
  - `ui/` — Compose-экраны (`ui/chat`, `ui/settings`, `ui/navigation`)
  - `agent/` — цикл агента, инструменты (`AgentTools.kt`), Поток (`agent/potok`)
  - `data/` — хранилища (diary, memory, ErrorArchive, backup)
  - `files/` — индексация и поиск
  - `speech/` — голос (система, Piper, ONNX)
- `src/android/app/src/test/java/com/openminis/app/` — JVM-тесты
- `docs/` — проектное планирование (`docs/minis-plus/plan.md`)
  - `docs/potok-cmf.md` — Поток 4.1 (System One на cmf-decision): сборка cortiq, обучение
    навыков, раздача модели по tailnet, проверка — как развернуть с нуля
  - `docs/internal-downloads.md` — единый модуль закачек `FileDownload` (кто им пользуется,
    контракт, грабли 416/sha256, как добавить загрузчик)

## Сборка
Сборка идёт на Mac (Tailscale `<mac-tailnet-ip>`, `<mac-user>`), не на телефоне:

```bash
cd ~/lyusya-workspace/lucia/src/android
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
export PATH=$JAVA_HOME/bin:$PATH
./gradlew :app:assembleDebug --no-daemon
```
APK: `app/build/outputs/apk/github/debug/app-github-debug.apk`.

## Тесты
```bash
./gradlew :app:testDebugUnitTest --no-daemon
```
Baseline (снят 11.12.2026): **76 падений, все предсуществующие** — CtxFixJWireShaTest 33,
CtxScenarioTest 32, ImageRealFactsTest 4, CtxSupplementTest 3, RoboScenarioTest 2,
ImageRealPipelineTest 2, UserAskCoreTest 1 (расхождение с iOS-исходником), NewLimitsTest 1.
Исправлены 13.12 (устаревшие проверки текста исходников после чужих правок):
`ScheduledActiveSessionTest` — искал `rescheduleNext(taskId)`, а в коде появился второй аргумент `slot`;
`FgsStartGuardTest` — между `serviceWanted = true` и `dispatchStart` встал код коалесинга обновлений.
Новое покрытие — 83 теста в 7 классах, зелёные. Регрессом считать только то, чего не было
в этом списке.

## Правила
1. **Документация → код → сверка сходимости** (правило Дениса, 11.12). Сначала фиксируем,
   что меняем, потом пишем, потом сверяем документ с кодом и сборкой.
2. Перед сборкой сверять **md5 всех изменённых файлов** с Mac: однажды целая волна
   оптимизаций не доехала, и сборка «прошла» на старом коде.
3. Не пушить сломанную сборку.
4. Прод-код не менять ради теста: расхождение разбирать — чинить код или тест осознанно.
5. Секреты не логировать; в архиве ошибок маскирование обязательно (PEM — первым правилом).
6. **Необратимое в git — только осознанно.** Шим `/usr/local/bin/git` (`tools/git-guard.py`)
   блокирует `push --force/-f/--force-with-lease/--delete/+refspec`, `reset --hard`,
   `checkout --`/`.`, `restore`, `clean -f*`, `stash drop/clear`, `branch -D`,
   `filter-branch`. Правда нужно (Денис подтвердил) — `GIT_GUARD_ALLOW=1 git …`;
   лог попыток — `/var/minis/shared/lyusya/guard.log`.

## Грабли
- **FGS с типом microphone из фона** (Android 14+, nubia NX721J, падения 12.12 и 13.12,
  `AgentForegroundService.onStartCommand`): `RECORD_AUDIO` выдан, но приложение не в
  «eligible state» → `startForeground` с типом microphone кидает `SecurityException`, и
  процесс умирал. Правило: любой `startForeground` в сервисе идёт через
  `promoteToForeground()` — при отказе повторить базовым типом (specialUse/mediaPlayback),
  microphone/camera — только когда платформа их принимает.
- **Тесты провайдеров**: `provider-customization.properties` на машине сборки нужен (untracked);
  пустой `ANTHROPIC_OAUTH_IDENTIFIER_PROMPT` не должен ломать запросы по API-ключу.
  `takeRequest()` в тестах — только с таймаутом: иначе раннее исключение вешает весь прогон.
- `kt_parse.py` (tree-sitter) даёт ложные срабатывания: `ChatViewModel` (~106, switch-model),
  `CameraOffloadHandler` (~267), `BackupRunController:483`, `PromptBoostScreen:1/101`.
- Имена JVM-методов не могут содержать `.` — backtick-имена тестов с «0..1» не компилируются.
- `androidx.test.core` (ApplicationProvider) в этом проекте недоступен в тестах —
  использовать `org.robolectric.RuntimeEnvironment.getApplication()`.
- Robolectric без `includeAndroidResources` не видит строковые ресурсы flavor'а `github`.
- `PotokPrefs` держит статический кэш конфига — в тестах сбрасывать в `@Before/@After`.
- Tailscale до Mac нестабилен: ssh/scp с `ConnectTimeout=20 -o ServerAliveInterval=15` и
  ретраями в цикле.

## Версия сборки
Единственный источник — `version.properties` в корне репо (`build=N`).
`versionCode = N`, `versionName = "1.15"`, имя файла — `lucia-debug-N.apk`.
Перед сборкой: `tools/bump-version.sh` (увеличит N и напечатает имя APK).
Не править `versionCode` в `build.gradle.kts` руками — иначе установщик и имя файла расходятся.

## nf-check — детектор «сделано, но недостижимо»
`python3 tools/nf-check.py --repo . [--json out.json] [--only Z01,Z03]`
Коды: Z01 тест без проверок, Z02 тест читает исходник, Z03 маршрут-сирота,
Z04 лист настроек на несуществующий маршрут, Z05 ключи строк, Z06 мёртвый класс.
Z02/Z05 — info (долг унаследованного кода), остальные — warn. Правила и чек-лист —
в скилле `integral-tests`.
