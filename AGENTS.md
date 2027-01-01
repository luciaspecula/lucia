# AGENTS.md (он же 4llm.md)

Правила для любого агента, работающего с этим репозиторием. Люся (Minis) читает этот файл
через скилл `development`; opencode / Cursor / Codex подхватывают его сами как `AGENTS.md`.
Имя «4llm» — синоним, содержимое одно.

## Что это
Lucia — Android-приложение (Kotlin, Jetpack Compose) — автономный агент-компаньон.
Тот же код собирается двумя flavor'ами; основной для сборки — `github`, `debug`.

## Раскладка
Код — `src/android/app/src/main/java/com/openminis/app/` (`ui/` — экраны, `agent/` — цикл и
инструменты, `agent/potok` — Поток, `data/` — хранилища, `files/` — поиск, `speech/` — голос);
JVM-тесты — `src/android/app/src/test/java/com/openminis/app/`; проектные доки — `docs/`
(`potok-cmf.md` — Поток 4.1, `internal-downloads.md` — загрузчик `FileDownload`).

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
На Маке: `cd ~/lyusya-workspace/lucia/src/android && export JAVA_HOME=/opt/homebrew/opt/openjdk@17 && export PATH=$JAVA_HOME/bin:$PATH && ./gradlew :app:testGithubDebugUnitTest --no-daemon`
(полный прогон ~3,5–4 мин, 6329 тестов). На 21.12: 0 failed, 26 skipped — baseline пуст.
Перед «готово» — пилот: `python3 /var/minis/skills/pilot-preflight/preflight.py` (kt_parse
изменённых + все тесты на Маке + md5 APK) и `assessor.py`; трейс —
`/var/minis/shared/lyusya/pilot/trace.jsonl`; известные красные (если появятся) —
`/var/minis/skills/pilot-preflight/baseline-failures.txt`.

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
7. **Перед сдачей — свежее ревью** (`REVIEW.md`): `goldfish-review` (10 ролей, свежий
   контекст) или `model-consilium` на мелком. Потолок 5 раундов, «сошлось» = 2 чистых
   раунда; что Blocker/Major, что nit — в `REVIEW.md`; находки разбирать
   PROPOSE FIX / CONTEST / ESCALATE / DECLINE.
8. **После установки APK — живой `verify`** (скилл `verify`): `debug.appInfo` = `build` N,
   нет новых ошибок в `debug.logs.read`, сессия отвечает (`debug.llmRequests`), FGS-уведомление
   на месте. Тесты зелёные ≠ сборка работает.
9. **Вывод команд — через `rtk`** (эксперимент с 02.01.2027, на неделю; Денис: «применять
   по умолчанию, через неделю посмотреть, если что откатим»). `rtk` стоит в песочнице
   (`/usr/local/bin/rtk`) и на Маке (`/opt/homebrew/bin/rtk`). Тяжёлые «посмотреть»-команды
   гоняем в обёртке: `rtk git diff`, `rtk git log -n N`, `rtk git status`, `rtk ls`,
   `rtk rg …`, `rtk test`, `rtk err …` — сжимает вывод обычно на 50–90 %.
   Экономию видно в `rtk gain`. **Не** оборачивать: команды, чей вывод парсится дальше
   (`| jq`, `| awk`, скрипты, `$(…)`) — только ручные вызовы для чтения. Через неделю
   сверить `rtk gain` и решить: оставляем или откатываем.

## Грабли
- **FGS с типом microphone из фона** (`AgentForegroundService.onStartCommand`): `RECORD_AUDIO`
  выдан, но приложение не в «eligible state» → `startForeground` с типом microphone кидает
  `SecurityException`. Правило: любой `startForeground` — через `promoteToForeground()` (при
  отказе — базовый тип specialUse/mediaPlayback; microphone/camera — только когда платформа их
  принимает).
- **Тесты провайдеров**: `provider-customization.properties` на машине сборки нужен (untracked);
  пустой `ANTHROPIC_OAUTH_IDENTIFIER_PROMPT` не должен ломать запросы по API-ключу;
  `takeRequest()` — только с таймаутом, иначе раннее исключение вешает весь прогон.
- `kt_parse.py` (tree-sitter) даёт ложные срабатывания на крупных файлах
  (`ChatViewModel` и др.) — финальный судья компилятор.
- Имена JVM-методов не могут содержать `.` — backtick-имена тестов с «0..1» не компилируются.
- `androidx.test.core` (ApplicationProvider) в тестах недоступен — `RuntimeEnvironment.getApplication()`.
- Robolectric без `includeAndroidResources` не видит строковые ресурсы flavor'а `github`.
- `PotokPrefs` держит статический кэш конфига — в тестах сбрасывать в `@Before/@After`.
- Tailscale до Mac нестабилен: ssh/scp с `ConnectTimeout=20 -o ServerAliveInterval=15` и ретраями.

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
