# Lucia

Открытый форк [OpenMinis](https://github.com/OpenMinis/OpenMinis) (GPL-3.0).
**Спасибо команде OpenMinis за отличную базу** — всё, что ниже, стоит на их работе.
Lucia — от *lux*, свет. Проект о том, чтобы свет обрёл тело: глаза, кожу и руки.

Цель: дать агенту **тело** — прямой доступ к железу телефона и фоновую жизнь, не зависящую от того, открыто ли приложение.

## Что добавляем к upstream

В upstream 21 offload-обработчик. Не хватает десяти инструментов:

| Инструмент | Что даёт | Android API |
|---|---|---|
| `android-sensors` | акселерометр, гироскоп, свет, близость, шаги | SensorManager |
| `android-camera` | фото без UI | CameraX / Camera2 |
| `android-mic` | уровень шума, запись | AudioRecord |
| `android-wifi` | текущая сеть, скан | WifiManager |
| `android-cell` | SIM, сигнал, соты | TelephonyManager |
| `android-bluetooth` | адаптер, скан, **GATT read/write/subscribe** | BluetoothAdapter, BluetoothGatt |
| `android-nfc` | чтение меток | NfcAdapter |
| `android-storage` | общий накопитель | MediaStore, MANAGE_EXTERNAL_STORAGE |
| `android-sh` | шелл в uid приложения | Runtime.exec |
| `android-permissions` | статус и выдача разрешений | обёртка над OffloadPermissionManager |

Плюс два изменения в ядре:

- **Фоновая жизнь.** Камера, микрофон и сенсоры работают, когда приложение не на экране (foreground service), а не только в foreground.
- **Поток внутри сервиса.** Влечения, фазы сна, консолидация памяти и инициатива — часть ядра, с настройками в интерфейсе, а не внешний скрипт.
- **Шторка вместо оверлея.** Индикатор фоновых задач — в уведомлении: состояние, задача, кнопка остановки. Первая ячейка — смайлик состояния агента.

## Структура

- `docs/plan.md` — план работ, оценки, порядок волн.
- `docs/architecture.md` — как устроен offload-инструмент (шаблон для новых).
- `patches/` — готовые файлы обработчиков, которые можно вставить в сборку.

## Сборка

См. `BUILDING.md` upstream: клонировать с субмодулями (`deps/proot`), нативные зависимости и Alpine rootfs собираются из исходников; первая сборка 30–60 минут.

## Лицензия

GPL-3.0, как upstream.
