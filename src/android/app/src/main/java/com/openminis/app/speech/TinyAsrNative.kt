package com.openminis.app.speech

/**
 * [T-android-tinyasr] JNI-мост к Rust-библиотеке TinyASR
 * (github.com/dkaraush/tinyasr, GPL-3.0). Нативная часть — libtinyasr_jni.so
 * в jniLibs/arm64-v8a, собрана NDK 28.2 из статической libtinyasr.a
 * (cargo build --release --target aarch64-linux-android --features c-api).
 *
 * Все строки — JSON из tinyasr; указатели (models/session) — jlong.
 */
internal object TinyAsrNative {
    init {
        System.loadLibrary("tinyasr_jni")
    }

    /** Версия API/моделей tinyasr. */
    @JvmStatic external fun version(): Int

    /** Текст последней ошибки (пустой, если нет). */
    @JvmStatic external fun lastError(): String

    /** Прижать текущий поток к big-ядрам; возвращает их число (0 — не вышло). */
    @JvmStatic external fun pinBigCores(): Int

    /** Загрузить модели из файлов; 0 = ошибка (см. lastError). */
    @JvmStatic external fun load(asrPath: String, vadPath: String, paraPath: String?): Long

    @JvmStatic external fun free(models: Long)

    /** Число потоков инференса (вызывать, когда нет активной сессии). */
    @JvmStatic external fun setThreads(models: Long, threads: Int)

    /** Языки модели, через запятую (например "en,ru,uk"). */
    @JvmStatic external fun langs(models: Long): String

    @JvmStatic external fun sessionNew(models: Long, lang: String, beam: Int): Long

    /** Скормить PCM float mono 16 кГц; вернёт JSON-массив событий. */
    @JvmStatic external fun sessionPush(session: Long, pcm: FloatArray, offset: Int, length: Int): String?

    /** Закончить сессию; вернёт JSON-массив финальных событий. */
    @JvmStatic external fun sessionFinish(session: Long): String?

    @JvmStatic external fun sessionFree(session: Long)
}
