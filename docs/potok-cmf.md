# Поток 4.1: System One на локальной модели (cmf-decision)

> Код приложения: `agent/potok/SystemOne.kt` (`probeV1`, `probeModel`),
> `agent/potok/CmfDecision.kt`, `agent/potok/CmfModelDownloader.kt`,
> `download/FileDownload.kt`, `ui/settings/PotokSettingsScreen.kt` (секция «System One (CMF)»).
> Инструменты: `tools/potok-say/`.
> Тесты: `SystemOneTest`, `FileDownloadTest`.

Что это: System One Потока отвечает на два вопроса — «есть ли о чём сказать»
(`potok-say`: say/wait/silent) и «какой жанр» (`potok-genre`: wake/calm/intrigue/soothe).
Отвечает локальная модель `cortiq-decision` (Cortiq, Apache-2.0) через бинарник `cortiq`
(лежит в APK) и файл модели (скачивается с Mac по tailnet). Где модель недоступна или
её гейт не уверен (`action != local`) — откат на правила v0 (`SystemOne.probe`).

## Что где лежит

| Что | Где |
|---|---|
| бинарник `cortiq` (Android arm64) | `src/android/app/src/main/jniLibs/arm64-v8a/libcortiq.so` (в APK, `git add -f`) |
| базовая модель `cortiq-decision.cmf` (304.5 МБ) | HF: `infosave/cmf-decision` (на телефон не кладётся) |
| наша модель `cortiq-potok-g.cmf` (327.5 МБ) | собирается `add-skill`, раздаётся с Mac (`tools/potok-say/serve_model.py`) |
| URL модели в приложении | `CmfDecision.MODEL_URL` |
| размер и sha256 | `CmfModelDownloader.MODEL_BYTES`, `MODEL_SHA256` |
| датасеты и вопросы навыков | `tools/potok-say/{gen_train_words,gen_genre_words}.py`, `question*.json` |

## Сборка бинарника `cortiq` под Android (один раз)

Нужны Rust с `rustup`, NDK 27 и линкер из NDK. На Mac:

```bash
rustup target add aarch64-linux-android
export NDK=/opt/homebrew/share/android-commandlinetools/ndk/27.0.12077973
export CC_aarch64_linux_android=$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android24-clang
export AR_aarch64_linux_android=$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/llvm-ar
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=$CC_aarch64_linux_android
cargo install cortiq-cli --version 0.9.50 --locked --target aarch64-linux-android --root ~/cortiq-android
llvm-strip ~/cortiq-android/bin/cortiq
cp ~/cortiq-android/bin/cortiq src/android/app/src/main/jniLibs/arm64-v8a/libcortiq.so
```

Важно: имя в APK — `libcortiq.so` (Android не исполняет файлы без префикса `lib` и
суффикса `.so`). В PRoot бинарник не запускается (нужен `/system/bin/linker64`) — это
нормально, он для Android.

## Обучение навыков

`cortiq-cli` ставится нативно на Mac (тот же крейт, другой target):

```bash
cargo install cortiq-cli --version 0.9.50 --locked        # ~1–2 мин
curl -L -o ~/cortiq-decision.cmf \
  https://huggingface.co/infosave/cmf-decision/resolve/main/cortiq-decision.cmf   # 304 520 292 Б
cd tools/potok-say
python3 gen_train_words.py  --out train_words.jsonl  --n 3000
python3 gen_genre_words.py  --out train_genre_words.jsonl --n 3000
```

**Почему словами, а не числами.** Первый датасет был с числами
(`value 0.78, trip 0.55`) — энкодер текстовый (bge-small-en-v1.5, 4480-мерный вектор) и
сравнивать десятичные дроби не умеет: потолок 76.5% даже на 9000 строках. Переписали
ситуацию словами (`Канал «социальное». Сила влечения: очень сильный. Сейчас утро.
Усталость: небольшая.`) — 88.6% (99.7% на принятых гейтом). Тот же формат строит
`SystemOne.situationText` — **если меняете шаблон датасета, меняйте и её**.

Сборка модели (все старые навыки — banking77, clinc150, massive — копируются байт в
байт; id навыка должен быть новым):

```bash
cortiq decision add-skill ~/cortiq-decision.cmf --skill potok-say \
  --train train_words.jsonl --question question.json -o ~/cortiq-decision-potok.cmf
cortiq decision add-skill ~/cortiq-decision-potok.cmf --skill potok-genre \
  --train train_genre_words.jsonl --question question_genre.json -o ~/cortiq-potok-g.cmf
```

Проверка:

```bash
cortiq decision info ~/cortiq-potok-g.cmf         # skills: … potok-say, potok-genre
cortiq decide ~/cortiq-potok-g.cmf --skill potok-say \
  --input train_words.jsonl --bench --out /tmp/rows.jsonl
# ожидаемо: potok-say 88.6% (принятых 99.7%), potok-genre 100%; gate certified true
cortiq decide ~/cortiq-potok-g.cmf --skill potok-say -p '…' --json
# -> answers.task.choice / probabilities / confidence; cmf.questions.task.action = local|abstain
```

Тексты вопросов: `question.json` (критерии say/wait/silent), `question_genre.json`
(критерии wake/calm/intrigue/soothe). «wait» — пограничный случай: `simple=false`,
уходит в эскалацию к System Two.

## Раздача модели телефону (tailnet)

Телефон ходит до Mac mini по tailnet (`<mac-tailnet-ip>`). На Mac mini `tailscaled` запущен
в userspace-режиме (`--tun=userspace-networking`) — системного интерфейса 100.x нет,
поэтому `bind` на `<mac-tailnet-ip>` падает с `EADDRNOTAVAIL`, а `tailscale serve --http`
мэтчит по `Host` (запрос по IP получает 404). Поэтому — HTTP-сервер на loopback +
`tailscale serve --tcp`:

```bash
cd ~/potok-model   # там лежит cortiq-potok-g.cmf и serve_model.py
python3 serve_model.py --file cortiq-potok-g.cmf --bind 127.0.0.1 --port 8765 &
tailscale --socket=/tmp/tailscaled.sock serve --bg --tcp=8765 tcp://127.0.0.1:8765
# проверить с телефона:
curl -r 0-99 -o /dev/null -w '%{http_code} %{size_download}\n' http://<mac-tailnet-ip>:8765/cortiq-potok-g.cmf
# -> 206 100
```

`serve_model.py` отдаёт файл с поддержкой `Range` (докачка). Если на Mac обычный
Tailscale с системным интерфейсом — можно просто привязать сервер к адресу tailnet без
`serve --tcp`.

После обновления модели обновите в приложении:
- `CmfDecision.MODEL_URL` — адрес файла;
- `CmfModelDownloader.MODEL_BYTES` — точный размер (`stat -f%z` / `stat -c%s`);
- `CmfModelDownloader.MODEL_SHA256` — `shasum -a 256 cortiq-potok-g.cmf`.

Дальше по протоколу: собрать APK (см. `AGENTS.md` / `BUILDING.md`), установить.
На телефоне: Настройки → Поток → **System One (CMF)** → «Скачать модель». Если модель
уже лежит, но её размер не совпадает с `MODEL_BYTES`, экран покажет «модель устарела —
нужна новая» и кнопку скачивания; старая удаляется. Закачка идёт через
`FileDownload` (`docs/internal-downloads.md`): Range-докачка, sha256-проверка.

## Проверка, что v1 работает

- На экране System One (CMF) — кнопка «Проверить: пример banking77» → `card_arrival · … · local`.
- В тех-логе Потока строка `system one` содержит `src=cmf` (модель ответила) или
  `src=rules` (откат: нет модели, гейт `abstain`, ошибка бинарника).
- Журнал `/var/minis/shared/lyusya/potok/journal-YYYY-MM-DD.jsonl` пишет `p` и `out`.
- `debug.rawLs {"path":"potok"}` (debug-сервер, `127.0.0.1:5321`) — файлы модели на телефоне.

## Схема решения в коде

`SystemOne.probeV1(context, channel, value, trip, hourOfDay, fatigue)`:
1. Если `CmfDecision.isAvailable(context)` — строим `situationText` и спрашиваем
   `potok-say` и `potok-genre` (`cortiq decide <model> --skill <id> -p <text> --json`).
2. Ответ принимается, только если `action == "local"`. Для `potok-say`: `pSay =
   probabilities["say"]` (и `simple = label != "wait"`); для `potok-genre`: метка →
   `Genre`. Иначе (или при `null`) — откат на правила v0 по каждой половине отдельно.
3. `Probe.source` = `"cmf"` | `"rules"` — попадает в тех-лог.

Один вызов `cortiq decide` = отдельный процесс (~7 мс на энкод по bench; на холодном
старте больше — модель грузится с диска). `CmfDecision.decide` никогда не бросает:
любая проблема → `null` → правила.

## Известные грабли

- `go` на Mac по умолчанию 1.27 не подходит `deps/rclone-mobile` (нужен 1.25.x) — это
  про сборку `rclone.aar`, не про `cortiq`.
- gomobile для `rclone.aar` требует `ANDROID_HOME` и `JAVA_HOME` (openjdk@17), иначе
  «Unable to locate a Java Runtime».
- `cortiq` в APK не запустить из PRoot — только на Android (`nativeLibraryDir`).
- Модели качаются через `FileDownload`; не заменяйте его на `HttpURLConnection` —
  потеряется маршрут через `NetworkHttp` и докачка.
