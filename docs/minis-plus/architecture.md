# Как устроен offload-инструмент

Шаблон для новых команд. Образец в upstream — `DeviceOffloadHandler.kt` (163 строки).

## Файлы

```
src/android/app/src/main/java/com/openminis/app/sandbox/
    NativeOffload.kt                     ← регистрация обработчиков
    offload/
        OffloadArgs.kt                   ← разбор аргументов и флагов
        OffloadOutput.kt                 ← форматирование вывода
        OffloadPermissionManager.kt      ← выдача разрешений
        <Name>OffloadHandler.kt          ← новый инструмент

src/android/app/src/main/assets/default_mount/usr/local/bin/
    android-<name>                       ← CLI-обёртка в песочнице
```

## Каркас обработчика

```kotlin
class SensorsOffloadHandler(private val context: Context) : NativeOffloadHandler {
    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        return try {
            val out = /* JSONObject с данными */
            NativeOffloadResult(0, OffloadOutput.formatBody(out.toString(2), args) + "\n")
        } catch (e: Throwable) {
            val body = JSONObject().put("error", "internal").put("message", e.message ?: "unknown")
            NativeOffloadResult(1, OffloadOutput.formatBody(body.toString(), args) + "\n")
        }
    }
}
```

## Правила вывода

- Всегда JSON, всегда с полем `error` при неудаче; код возврата 0 / 1 / 2.
- `--help` печатает текст, а не JSON.
- Никаких секретов в выводе: ключи, токены, значения env не печатать никогда.
- Ошибки разрешения — отдельный код `permission_denied` с указанием, что выдать.

## Разрешения

Объявить в манифесте, запросить через `OffloadPermissionManager`. Для сенсоров высокой частоты — `HIGH_SAMPLING_RATE_SENSORS`; для Wi-Fi-скана — `NEARBY_WIFI_DEVICES` + точная геолокация; для Bluetooth — `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT` (Android 12+).

## Фоновая работа

Инструменты, которым нужен доступ при закрытом приложении (камера, микрофон, сенсоры), должны работать через `AgentForegroundService`, а не требовать foreground-активности. Это ключевое отличие форка от upstream.

## Тесты

Каждый обработчик — юнит-тест на разбор аргументов и на форму вывода. Образцы: `*OffloadHandlerTest.kt`, `NativeOffloadBindTest.kt`.
