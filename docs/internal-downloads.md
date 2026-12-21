# Внутренние закачки: модуль `FileDownload`

> Код: `src/android/app/src/main/java/com/openminis/app/download/FileDownload.kt`
> Тесты: `src/android/app/src/test/java/com/openminis/app/download/FileDownloadTest.kt`

Все модели, которые приложение качает во время работы, идут через один модуль —
`FileDownload`. До него у каждого загрузчика был свой велосипед, и у всех не
хватало одного и того же: маршрута через `NetworkHttp` (tailnet / прокси),
проверки целостности и единого поведения при обрыве.

## Кто им пользуется

| Загрузчик | Что качает | Где лежит |
|---|---|---|
| `agent/potok/CmfModelDownloader.kt` | `cortiq-potok-g.cmf` (327.5 МБ) — модель System One Потока | `filesDir/potok/cortiq-decision.cmf` |
| `embed/EmbeddingModelDownloader.kt` | `rubert-tiny2` ONNX + `tokenizer.json` (эмбеддинги памяти) | `filesDir/embeddings/` |
| `speech/PiperModelManager.kt` | архив голоса Piper `vits-piper-*.tar.bz2` | `cacheDir` → распаковка в `filesDir/piper-voices/<voiceId>/` |

Остальные `HttpURLConnection`/`OkHttpClient` в коде — это API-запросы (провайдеры,
MCP, обновления), а не закачки файлов моделей.

## Контракт

```kotlin
val err: String? = FileDownload.fetch(
    FileDownload.Spec(
        url = "https://…/model.bin",
        dest = File(dir, "model.bin"),
        expectedBytes = 327_508_612L,     // null — доверяем Content-Length
        expectedSha256 = "318d2983…",      // null — не проверять
        resume = true,                     // докачка через Range
        maxAttempts = 4,
        tag = null,                        // тег маршрута NetworkHttp
    ),
    onProgress = { done, total -> … },
)
// err == null — файл на месте и проверен; err != null — человекочитаемая ошибка
```

`fetch` блокирующая — зовите с `Dispatchers.IO`. Временный файл — `<dest>.part`
(`FileDownload.partOf(dest)`), рядом с целевым.

### Что происходит по шагам

1. **Уже скачано.** Если `dest` есть и его размер равен `expectedBytes` — сразу успех,
   без запроса.
2. **`.part`.** Если `resume=false` — удаляется перед попыткой. Если `expectedBytes`
   известен и `.part` его превышает — удаляется (это заведомо испорченный файл).
3. **Запрос.** `have = размер .part`; при `have > 0` — заголовок `Range: bytes=have-`.
   - `206` — дописываем к `.part` с `have`-го байта (`appendBytes`);
   - `200` — сервер отдаёт всё: пишем `.part` с нуля;
   - `416` — `.part` сбрасывается, попытка повторяется с нуля;
   - иной код — ошибка `HTTP <code>`.
4. **Проверки после записи.** Размер (по `expectedBytes`, иначе по `Content-Length`),
   затем sha256 (если задан). Не сошлось — `.part` удаляется, ошибка, повтор с нуля.
5. **Переименование.** `part.renameTo(dest)` — только после всех проверок.
6. **Повторы.** До `maxAttempts` раз с паузой 1.5 с; сетевая ошибка оставляет `.part`
   на месте (следующая попытка докачает с него), несовпадение размера/sha — удаляет.

### Клиент и маршрут

`OkHttpClient` собирается внутри: `connectTimeout` 30 с, `readTimeout` 90 с,
`writeTimeout` 30 с и **`retryOnConnectionFailure(false)`**. Затем клиент
оборачивается `NetworkHttp.client(tag, base)` — так запрос идёт через локальный
entry-прокси, если включён tailnet / прокси / маршрут по тегу. `tag = null` —
тег `default` (увидит tailnet-адреса и все настроенные маршруты).

Для тестов есть `Spec.clientFactory: (() -> OkHttpClient)?` — тогда `NetworkHttp`
не трогается (в JVM-тестах его сеть/Android-старт не нужны).

## Почему именно так

- `retryOnConnectionFailure(false)` — не самое очевидное место. 18.12.2026 с CMF-моделью
  случилось так: при обрыве OkHttp молча повторил запрос с тем же `Range`, тело пришло
  второй раз и дописалось в тот же `.part` → 397 078 312 Б вместо 327 508 612. Дальше
  загрузчик просил докрутку с байта за пределами файла и получал `416` по кругу. Теперь
  обрыв = исключение, а не склейка дублей; `416` и перебор размера ведут к сбросу `.part`;
  sha256 не даёт принять склеенный файл за готовый.
- `NetworkHttp` — иначе `HttpURLConnection`/`OkHttpClient` ходит мимо локального entry, и
  tailnet-адреса (Mac mini `<mac-tailnet-ip>:8765`) недоступны.
- Временный файл всегда `<dest>.part` — по одному имени на цель, никаких «tmpModel» и
  «tmpArchive» рядом с моделью; имена `.part` у трёх загрузчиков совпадают с прежними
  (`rubert-tiny2.onnx.part`, `piper-<voiceId>.tar.bz2.part`, `cortiq-decision.cmf.part`).

## Как добавить ещё один загрузчик

1. Не пишите новый `HttpURLConnection`/`OkHttpClient` — сделайте `FileDownload.fetch(Spec(...))`.
2. Укажите `expectedBytes` (и `expectedSha256`, если можете его получить) — тогда
   «уже скачано» и проверка целостности бесплатны.
3. Если файл — архив, распаковывайте его после успешного `fetch` (как `PiperModelManager`),
   а «санити-проверку» содержимого (открыть, прочитать) оставляйте свою.
4. Прогресс — колбэком `onProgress(done, total)`; `total` может быть 0, если сервер не
   прислал `Content-Length`.
5. Если модель большая и старую версию надо заменить — удалите старый файл до закачки
   (по несовпадению `expectedBytes`, как в `CmfModelDownloader.download`).

## Тесты

`FileDownloadTest` (MockWebServer; `com.sun.net.httpserver` в Android-юнит-тестах
недоступен):

```bash
cd src/android
./gradlew :app:testDebugUnitTest --tests com.openminis.app.download.FileDownloadTest --no-daemon
```

5 проверок: полная загрузка + sha; `resume` (`.part` с 50 000 байт → `Range: bytes=50000-`);
раздутый `.part` → 416 → перезапуск с нуля; несовпадение sha → ошибка и удаление
`.part`; уже готовый файл повторно не качается.
