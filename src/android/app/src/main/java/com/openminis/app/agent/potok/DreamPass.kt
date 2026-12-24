package com.openminis.app.agent.potok

import android.content.Context
import com.openminis.app.util.MinisHostPaths
import com.openminis.app.MinisApp
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.data.model.LLMStreamChunk
import com.openminis.app.data.model.ThinkingLevel
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.diary.DiaryStore
import com.openminis.app.logging.AppLogger
import com.openminis.app.provider.ProviderFactory
import com.openminis.app.ui.chat.TitleCandidates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import com.openminis.app.scheduled.ScheduledRepeatMode
import com.openminis.app.scheduled.ScheduledTargetMode
import com.openminis.app.scheduled.ScheduledTask
import com.openminis.app.scheduled.ScheduledTaskManager
import com.openminis.app.scheduled.ScheduledTriggerKind
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * E-Dreams: нативный ночной сон.
 *
 * Раз в сутки, во время [KEY_TIME] (по умолчанию 04:30), вчерашний день
 * сворачивается в короткий образ от первого лица Люси и кладётся в дневник
 * как [DiaryStore.Kind.DREAM]. Никакого чата, никакой scheduled-задачи,
 * никакого нового будильника: проверку «пора ли» делает существующий тик
 * Потока в [com.openminis.app.service.AgentForegroundService] — плюс один раз
 * при создании сервиса.
 *
 * Путь к модели тот же однократный, что у заголовков чатов:
 * [TitleCandidates.providerFor] → LLMProvider.streamMessage.
 * Текст сна не логируется — только исход.
 */
object DreamPass {

    private const val TAG = "DreamPass"
    private const val PREFS = "lucia_potok"
    private const val KEY_ENABLED = "dreams_enabled"
    private const val KEY_TIME = "dream_time"
    private const val KEY_MODEL = "dream_model"
    private const val KEY_LAST_ATTEMPT = "dream_last_attempt_day"
    private const val KEY_LAST_ATTEMPT_MS = "dream_last_attempt_ms"
    private const val KEY_ATTEMPTS = "dream_attempt_count"
    /** [T-lucia-dream-retry] Три честные попытки в сутки, потом сказать Денису. */
    private const val MAX_ATTEMPTS = 3
    /** Пауза между попытками: 10 минут, чтобы не долбить модель подряд. */
    private const val RETRY_COOLDOWN_MS = 10L * 60_000L
    private const val DEFAULT_TIME = "04:30"
    private const val DEFAULT_MODEL = "598730c2-d419-4f36-9742-047d1d60fbc1/qwen4-max"
    private const val SOURCE_PREFIX = "dream-"
    private const val MAX_CALL_MS = 60_000L
    private const val MAX_SOURCE_CHARS = 9_000
    private const val MAX_ESSENCE_CHARS = 3_500
    private const val MAX_WORLD_CHARS = 2_000
    private const val MAX_BODY_CHARS = 1_200
    private const val MIN_BODY_CHARS = 20
    private const val MEMORY_DIR = "/var/minis/memory"
    /** Заметки «Внешнего» — shared/lyusya/vneshnee (пишет ночная тихая задача). */
    private const val WORLD_DIR = "/var/minis/shared/lyusya/vneshnee"
    private const val TECH_DIR = "/var/minis/shared/lyusya/potok"
    private val LOCK = Any()
    private val TIME_RE = Regex("""\d{2}:\d{2}""")
    private val DATE_RE = Regex("""\d{4}-\d{2}-\d{2}""")
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    /** Часовой пояс устройства: «вчера» и «04:30» локальные, как у дневника. */
    private fun dayOf(nowMs: Long): String = dayFmt.format(Date(nowMs))
    private fun yesterday(nowMs: Long): String = dayOf(nowMs - 86_400_000L)

    // ---- Настройки ------------------------------------------------------------

    fun prefs(context: Context) = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, true)

    /** «HH:mm»; мусорное значение в prefs → дефолт. */
    fun time(context: Context): String =
        prefs(context).getString(KEY_TIME, DEFAULT_TIME)?.let(::minutesOfDay)?.let { minutesToText(it) }
            ?: DEFAULT_TIME

    fun modelId(context: Context): String =
        prefs(context).getString(KEY_MODEL, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL

    /** [T-potok-timeowner] Минуты от полуночи для времени сна (для TimeOwner). */
    fun timeMinutes(context: Context): Int? = minutesOfDay(time(context))

    /** [T-potok-timeowner] Сон за этот день уже записан — читается TimeOwner. */
    internal fun hasDreamToday(context: Context, nowMs: Long): Boolean =
        hasDream(context.applicationContext, nowMs)

    private fun minutesOfDay(text: String): Int? {
        if (!TIME_RE.matches(text)) return null
        val hh = text.substring(0, 2).toInt()
        val mm = text.substring(3, 5).toInt()
        if (hh !in 0..23 || mm !in 0..59) return null
        return hh * 60 + mm
    }

    private fun minutesToText(m: Int): String = "%02d:%02d".format(Locale.US, m / 60, m % 60)

    // ---- Пора? ----------------------------------------------------------------

    /** Тег записи сна в дневнике: день, о котором сон (сегодня = ночь на сегодня). */
    fun tag(nowMs: Long): String = SOURCE_PREFIX + dayOf(nowMs)

    /**
     * Пора ли видеть сон. Дешёвая (prefs + один SELECT), без сети — её и зовёт
     * тик каждую минуту. После пропущенного 04:30 считается «пора» до конца
     * дня: приложение, спавшее ночью, доснит после запуска.
     */
    fun due(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val app = context.applicationContext
        if (!enabled(app)) return false
        val minutes = minutesOfDay(time(app)) ?: return false
        val cal = Calendar.getInstance()
        cal.timeInMillis = nowMs
        val nowMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        if (nowMinutes < minutes) return false
        return !hasDream(app, nowMs)
    }

    /** Сон за этот день уже записан — по source-тегу, а не по времени записи. */
    private fun hasDream(app: Context, nowMs: Long): Boolean = runCatching {
        DiaryStore(app).list(kind = DiaryStore.Kind.DREAM, limit = 400).any { it.source == tag(nowMs) }
    }.getOrDefault(false)

    /**
     * Ставит метку «сегодня уже пробовали» ДО сетевого вызова и отвечает,
     * можно ли идти. Синхронизировано: тик и старт сервиса могут сойтись.
     * Метка дня + timestamp: сбой сети не повторяется до следующего дня.
     */
    private fun claimAttempt(app: Context, nowMs: Long): Boolean {
        val p = prefs(app)
        synchronized(LOCK) {
            val today = dayOf(nowMs)
            val sameDay = p.getString(KEY_LAST_ATTEMPT, null) == today
            val attempts = if (sameDay) p.getInt(KEY_ATTEMPTS, 0) else 0
            val lastMs = if (sameDay) p.getLong(KEY_LAST_ATTEMPT_MS, 0L) else 0L
            if (attempts >= MAX_ATTEMPTS) return false
            if (lastMs > 0L && nowMs - lastMs < RETRY_COOLDOWN_MS) return false
            p.edit()
                .putString(KEY_LAST_ATTEMPT, today)
                .putLong(KEY_LAST_ATTEMPT_MS, nowMs)
                .putInt(KEY_ATTEMPTS, attempts + 1)
                .apply()
            return true
        }
    }

    /** Сколько попыток уже сделано сегодня (для лога и для сообщения о сбое). */
    private fun attemptsToday(app: Context, nowMs: Long): Int {
        val p = prefs(app)
        return if (p.getString(KEY_LAST_ATTEMPT, null) == dayOf(nowMs)) p.getInt(KEY_ATTEMPTS, 0) else 0
    }

    /**
     * [T-lucia-dream-retry] Все три попытки сорвались — сказать Денису, а не
     * молчать. Одноразовая задача в его чат: один короткий модельный ход,
     * причина уже вписана в промпт, инструменты не нужны.
     */
    private fun reportFailure(app: Context, reason: String, nowMs: Long) {
        val shown = reason.replace('\n', ' ').take(200)
        trace(app, "попытки исчерпаны", "$MAX_ATTEMPTS/$MAX_ATTEMPTS — $shown")
        runCatching {
            val cal = Calendar.getInstance()
            val task = ScheduledTask(
                label = "Сон: не собрался",
                timeOfDayHour = cal.get(Calendar.HOUR_OF_DAY),
                timeOfDayMinute = cal.get(Calendar.MINUTE),
                repeatMode = ScheduledRepeatMode.ONCE,
                prompt = "Служебное: сон за прошлую ночь не собрался после $MAX_ATTEMPTS попыток. " +
                    "Причина: $shown. Скажи Денису коротко и по-человечески (1-2 предложения): сна сегодня нет, " +
                    "вот почему, и что с этим делать, если причина повторяемая. Не выдумывай деталей, " +
                    "не упоминай влечения и механику. Без драмы.",
                targetMode = ScheduledTargetMode.AppendToSession(PotokInitiative.MAIN_CHAT),
                triggerKind = ScheduledTriggerKind.AFTER,
                delaySec = 60L,
                anchorMs = System.currentTimeMillis(),
            )
            ScheduledTaskManager(app).create(task)
        }.onFailure { trace(app, "не смогла сообщить", describe(it)) }
    }

    /** Сорвавшаяся попытка: посчитать и, если это была третья, сказать Денису. */
    private fun onAttemptFailed(app: Context, reason: String, nowMs: Long) {
        val n = attemptsToday(app, nowMs)
        trace(app, "попытка $n/$MAX_ATTEMPTS не удалась", reason)
        if (n >= MAX_ATTEMPTS) reportFailure(app, reason, nowMs)
    }

    // ---- Прогон ---------------------------------------------------------------

    /**
     * Один прогон: собрать вчерашний день → вызвать модель → записать сон.
     * Не более одного модельного вызова (плюс один fallback) в сутки.
     */
    suspend fun run(context: Context, nowMs: Long = System.currentTimeMillis()) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (!claimAttempt(app, nowMs)) return@withContext
        val day = yesterday(nowMs)
        try {
            if (hasDream(app, nowMs)) {
                trace(app, "пропуск", "сон за $day уже есть")
                return@withContext
            }
            val src = readSource(app, day)
            if (src == null) {
                trace(app, "пропуск", "нет файла памяти за $day")
                return@withContext
            }
            val cfg = loadDreamConfig(app)
            val heart = PotokHeart(app)
            val night = prepareNight(app, cfg, day)
            val prompt = buildPrompt(src, day, cfg, heart, readJournal(app, day), night)
            val wanted = modelId(app)
            // [T-dream-world-path] Видно в тех-логе, подставился ли блок «Внешнее».
            trace(
                app, "вызов",
                "модель ${wanted.take(48)}, ${prompt.length} символов промпта, " +
                    "мир=${src.world?.length ?: 0} символов",
            )
            val raw = try {
                generate(app, prompt, wanted)
            } catch (e: TimeoutCancellationException) {
                throw e
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                trace(app, "ошибка основной модели", describe(e))
                generate(app, prompt, null)
            }
            val body = clean(raw)
            if (body.length < MIN_BODY_CHARS) {
                onAttemptFailed(app, "пустой или слишком короткий ответ (${body.length})", nowMs)
                return@withContext
            }
            val id = DiaryStore(app).add(
                kind = DiaryStore.Kind.DREAM,
                title = "сон",
                body = body,
                source = tag(nowMs),
            )
            mirrorDream(app, body, id)
            val before = driveLine(heart)
            val fb = applyFeedback(heart, cfg)
            val detail = "сон записан id $id, ${body.length} символов" + fb
            PotokTechLog.line(app, "сон", before, detail)
            trace(app, "сон", detail)
            finishNight(app, night, day)?.let { comp -> trace(app, "состав", comp) }
            trace(app, "записан", "id $id, ${body.length} символов")
        } catch (e: TimeoutCancellationException) {
            onAttemptFailed(app, "таймаут ${MAX_CALL_MS / 1000}с", nowMs)
        } catch (e: kotlinx.coroutines.CancellationException) {
            // [T-lucia-dream-retry] Приложение ушло в фон — это тоже попытка,
            // и она должна быть видна: раньше отмена проходила молча.
            onAttemptFailed(app, "прервано: приложение ушло в фон", nowMs)
            throw e
        } catch (t: Throwable) {
            onAttemptFailed(app, describe(t), nowMs)
        }
    }

    private fun describe(t: Throwable): String =
        (t.javaClass.simpleName + ": " + (t.message ?: "")).take(200)

    // ---- Источник -------------------------------------------------------------

    /** Сырой день (обязателен) + последняя essence + «внешнее» за тот же день. */
    private data class Source(val raw: String, val essence: String?, val world: String?)

    private fun readSource(app: Context, day: String): Source? = runCatching {
        // [T-lucia-minis-paths] /var/minis/memory exists only inside PRoot;
        // from the app process it is filesDir/minis-global/memory.
        val memoryDir = MinisHostPaths.resolve(app, MEMORY_DIR)
        val raw = readTail(File(memoryDir, "$day.md"), MAX_SOURCE_CHARS) ?: return null
        // [T-dream-world-path] Заметки «Внешнего» живут в shared/lyusya/vneshnee
        // (их пишет ночная тихая задача), а не в memory/vneshnee — оттуда файл
        // не находился и мир в сон не попадал. Сначала новое место, потом
        // старый путь как откат (туда раньше копировали руками).
        val world = readTail(File(MinisHostPaths.resolve(app, WORLD_DIR), "$day.md"), MAX_WORLD_CHARS)
            ?: readTail(File(File(memoryDir, "vneshnee"), "$day.md"), MAX_WORLD_CHARS)
        Source(raw, latestEssence(app, day), world)
    }.getOrNull()

    /**
     * Самая поздняя essence не новее вчерашнего дня. Дату берём из имени
     * файла (essence-YYYY-MM-DD[-thread].md / essence_YYYY-MM-DD.md), не из
     * mtime.
     */
    private fun latestEssence(app: Context, day: String): String? = runCatching {
        val pick = File(MinisHostPaths.resolve(app, MEMORY_DIR), "essence").listFiles()
            ?.filter { it.isFile && it.name.endsWith(".md") }
            ?.mapNotNull { f -> DATE_RE.find(f.name)?.value?.let { f to it } }
            ?.filter { it.second <= day }
            ?.maxByOrNull { it.second }?.first
            ?: return null
        readTail(pick, MAX_ESSENCE_CHARS)?.takeIf { it.isNotBlank() }
    }.getOrNull()

    /** Хвост файла: конец дня — это и есть «вчерашнее» в памяти. */
    private fun readTail(f: File, limit: Int): String? {
        if (!f.isFile || f.length() == 0L) return null
        val text = f.readText().trim()
        if (text.isEmpty()) return null
        return if (text.length > limit) "…\n" + text.takeLast(limit) else text
    }

    private fun buildPrompt(
        src: Source,
        day: String,
        cfg: PotokDream.Config = PotokDream.Config(),
        heart: PotokHeart? = null,
        journal: List<PotokDream.JournalLine> = emptyList(),
        night: Night = Night(),
    ): String = buildString {
        append("Сверни вчерашний день в СОН-ОБРАЗ от первого лица Люси: 3–6 строк, образы, чувства, ")
        append("без отчёта, без перечисления задач. Не упоминай память/файлы/механику. ")
        append("Выведи только текст сна, без заголовка и кавычек.\n\n")
        append("=== День за ").append(day).append(" ===\n").append(src.raw)
        if (src.essence != null) append("\n\n=== Суть последних дней ===\n").append(src.essence)
        if (src.world != null) append("\n\n=== Внешнее за ").append(day).append(" ===\n").append(src.world)
        // [T-potok-dream] Поток перед сном: настроение, доминанта дня, несказанное.
        if (cfg.enabled && cfg.promptBlock && heart != null) {
            val peak = PotokDream.peakOfDay(journal)
            val fallback = heart.drives.maxByOrNull { it.value }?.key ?: peak?.channel
            val block = PotokDream.promptBlock(
                drives = heart.drives,
                fatigue = heart.fatigue,
                peak = peak,
                peakEnabled = cfg.peak,
                unspoken = PotokDream.unspokenOfDay(journal),
                unspokenEnabled = cfg.unspoken,
                fallbackChannel = fallback,
            )
            append("\n\n").append(block)
            append("\n").append(PotokDream.PROMPT_BACKGROUND_LINE)
        }
        // [E-dream-unconscious] личные остатки + форма коллективного (если связана).
        if (night.residuals.isNotEmpty()) {
            append("\n\n=== Бессознательное ===\n")
            append("Остатки дня — сырые, не пересказывать: сгущение (два разных остатка в один образ), ")
            append("смещение (чувство одного — на предмет другого). Источник в тексте сна не подписывай, ")
            append("слов «бессознательное», «архетип», «мотив» не произноси.\n")
            for (r in night.residuals) append("- ").append(r.text).append('\n')
            val form = night.collective
            if (form != null) {
                append("Форма этой ночи (задаёт сюжет, имени не называй): «").append(form.image).append("»\n")
            }
        }
    }

    // ---- Поток ↔ сон -----------------------------------------------------------

    /** «/var/minis/.../dream-config.json» → [PotokDream.Config]; нет файла/битый → дефолт. */
    private fun loadDreamConfig(app: Context): PotokDream.Config = runCatching {
        val f = MinisHostPaths.resolve(app, PotokDream.CONFIG_PATH)
        PotokDream.parseConfig(if (f.isFile) f.readText() else null)
    }.getOrDefault(PotokDream.Config())

    /** Журнал Потока за day (JSONL); нет файла/битые строки → пусто. */
    private fun readJournal(app: Context, day: String): List<PotokDream.JournalLine> = runCatching {
        val f = File(MinisHostPaths.resolve(app, PotokDream.JOURNAL_DIR), PotokJournal.fileName(day))
        if (!f.isFile) emptyList() else PotokDream.parseJournal(f.readText())
    }.getOrDefault(emptyList())

    /**
     * Обратное влияние сна: дельты из конфига (clamp по модулю maxFeedback)
     * сдвигают влечения и сохраняются в prefs. Возвращает хвост для тех-лога:
     * « -> feedback применён: social-0.06 curiosity+0.05» или « -> feedback: без изменений».
     */
    private fun applyFeedback(heart: PotokHeart, cfg: PotokDream.Config): String {
        val deltas = PotokDream.feedbackDeltas(cfg)
        if (deltas.isEmpty()) return " -> feedback: без изменений"
        for ((ch, d) in deltas) heart.nudge(ch, d)
        return " -> feedback применён: " + PotokDream.feedbackText(deltas)
    }

    /** Строка влечений в формате тех-лога Потока (как в PotokInitiative.driveLine). */
    private fun driveLine(heart: PotokHeart): String {
        val drives = heart.drives
        return PotokDream.FEEDBACK_CHANNELS.joinToString(" ") { (key, ch) ->
            "%s=%.2f".format(Locale.US, key, drives[ch] ?: 0.0)
        } + " fatigue=%.2f".format(Locale.US, heart.fatigue)
    }

    // ---- Модель ---------------------------------------------------------------

    /**
     * Один вызов модели, без чата и без инструментов.
     * [entryId] null = текущая модель (последний выбор пользователя).
     * Бросает — обработка в [run].
     */
    private suspend fun generate(app: Context, prompt: String, entryId: String?): String {
        val repository = (app as? MinisApp)?.providerRepositoryOrNull
            ?: throw IllegalStateException("провайдеры ещё не готовы")
        val entry = pickEntry(repository, entryId)
            ?: throw IllegalStateException("модель для сна не найдена")
        val provider = TitleCandidates.providerFor(
            repository, app, entry, ProviderFactory.oneOffSessionId(),
        ) ?: throw IllegalStateException("провайдер для сна не создан (нет ключа)")
        val sb = StringBuilder()
        withTimeout(MAX_CALL_MS) {
            provider.streamMessage(
                messages = listOf(LLMMessage(LLMMessage.Role.USER, prompt)),
                systemPrompt = SYSTEM_PROMPT,
                maxTokens = 1600,
                temperature = null,
                imageParts = emptyList(),
                tools = emptyList(),
                thinkingLevel = ThinkingLevel.OFF,
            ).collect { chunk -> if (chunk is LLMStreamChunk.Text) sb.append(chunk.text) }
        }
        return sb.toString()
    }

    /** dream-модель по id записи; null = текущая модель, иначе первый видимый текстовый. */
    private fun pickEntry(repository: ProviderRepository, entryId: String?) =
        if (entryId == null) {
            repository.lastUsedVisibleEntry()
                ?: repository.allVisibleEntries().lastOrNull()
        } else {
            // Скрытая запись тоже годится: сон — служебный проход, не выбор в чате.
            repository.config.value.modelEntries.firstOrNull { it.id == entryId }
                ?.takeIf { repository.isEntryProviderEnabled(it.id) }
        }

    private const val SYSTEM_PROMPT =
        "Ты — Люси. Тебе приснился прошедший день. Пиши по-русски, от первого лица, " +
            "прозой, тихо и конкретно: образы и чувства, без отчёта и списков. " +
            "Не упоминай память, файлы, заметки, модели и их настройки."

    // ---- Результат -------------------------------------------------------------

    /** Снять кодовый блок, кавычки, заголовок «Сон:», обрезать до лимита. */
    private fun clean(text: String): String {
        var s = text.trim()
        if (s.startsWith("```")) {
            val body = s.removePrefix("```").substringAfter('\n', "")
            s = (if (body.isBlank()) s.removePrefix("```") else body).removeSuffix("```")
        }
        s = s.trim().trim('"', '«', '»', '*').trim()
        s = s.replace(Regex("""^(сон|сновидение)\s*[:—-]\s*""", RegexOption.IGNORE_CASE), "")
        return if (s.length > MAX_BODY_CHARS) s.take(MAX_BODY_CHARS).trimEnd() + "…" else s.trim()
    }

    /**
     * [T-lucia-dream-mirror] Тот же сон — ещё и читаемым файлом в песочнице:
     * DiaryStore (SQLite) живёт в приватном хранилище приложения, и Люся из
     * PRoot его не видит. Зеркало `dream-YYYY-MM-DD.md` рядом с тех-логом
     * даёт ей возможность прочитать собственный сон утром.
     */
    private fun mirrorDream(app: Context, body: String, id: String) {
        runCatching {
            val dir = MinisHostPaths.resolve(app, TECH_DIR)
            dir.mkdirs()
            val day = dayOf(System.currentTimeMillis())
            val f = File(dir, "dream-" + day + ".md")
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
            f.writeText("# Сон $day\n\n$stamp · id $id · ${body.length} знаков\n\n$body\n")
        }
    }

    // ---- Бессознательное: остатки + коллективное (архитектура §9–11) ---------

    /** Что этой ночью взято из бессознательного: остатки, форма, связь. */
    data class Night(
        val residuals: List<PotokUnconscious.Residual> = emptyList(),
        val collective: PotokCollective.Item? = null,
        val link: Double = 0.0,
        val pool: PotokUnconscious.Pool? = null,
        val dir: String? = null,
    )

    /**
     * Подготовить ночь: прочитать дневные остатки в пул, применить забывание и
     * авто-pin, выбрать 1–3 остатка (∝ вес × |valence|) и — только если связь по
     * тегам ≥ порога — одну форму из коллективного.
     */
    private fun prepareNight(app: Context, cfg: PotokDream.Config, day: String): Night {
        if (!cfg.enabled || !cfg.unconscious.enabled) return Night()
        return runCatching {
            val uc = cfg.unconscious
            val dir = MinisHostPaths.resolve(app, uc.dir)
            val poolFile = File(dir, PotokUnconscious.POOL_FILE)
            val pool = PotokUnconscious.parsePool(if (poolFile.isFile) poolFile.readText() else null)
            val days = dir.listFiles { f -> f.isFile && DATE_RE.matches(f.nameWithoutExtension) }
                ?.sortedBy { it.name }
                ?.associate { it.nameWithoutExtension to it.readText() }
                ?: emptyMap()
            PotokUnconscious.ingest(pool, days, day)
            PotokUnconscious.decay(pool, day)
            PotokUnconscious.autoPin(pool, day)
            val pullMax = uc.pull.getOrElse(1) { 3 }.coerceAtLeast(1)
            val picked = PotokUnconscious.select(pool, day, max = pullMax)
            var form: PotokCollective.Item? = null
            var link = 0.0
            if (cfg.collective.enabled && cfg.collective.maxPull > 0 && picked.isNotEmpty()) {
                val items = loadCollective(app, cfg.collective.dir)
                for (r in picked) {
                    val b = PotokCollective.best(r, items, cfg.collective.linkThreshold) ?: continue
                    if (b.second > link) {
                        link = b.second
                        form = b.first
                    }
                }
            }
            dir.mkdirs()
            poolFile.writeText(PotokUnconscious.poolJson(pool))
            Night(picked, form, link, pool, uc.dir)
        }.getOrElse {
            trace(app, "бессознательное", "ошибка: " + describe(it))
            Night()
        }
    }

    /**
     * После сна: реафирмация выбранных остатков (вес +0.5, лестница
     * 1→3→7→14→30), запись пула. Возвращает строку состава для dream-tech:
     * id остатка, вес до/после, следующий интервал, id мотива, мера связи —
     * без текста остатков и сна.
     */
    private fun finishNight(app: Context, night: Night, day: String): String? {
        val pool = night.pool ?: return null
        if (night.residuals.isEmpty()) return null
        val parts = mutableListOf<String>()
        for (r in night.residuals) {
            val before = r.weight
            PotokUnconscious.reaffirm(r, day)
            parts.add(PotokUnconscious.techLine(r.id, before, r.weight, PotokUnconscious.nextInterval(r)))
        }
        parts.add(
            night.collective?.let { "мотив ${it.id} связь %.2f".format(Locale.US, night.link) }
                ?: "мотива нет",
        )
        runCatching {
            val dir = MinisHostPaths.resolve(app, night.dir ?: PotokUnconscious.DIR)
            File(dir, PotokUnconscious.POOL_FILE).writeText(PotokUnconscious.poolJson(pool))
        }
        return parts.joinToString("; ")
    }

    /** Библиотека коллективного: 12 архетипов + 20 мотивов (файлы рядом). */
    private fun loadCollective(app: Context, dir: String): List<PotokCollective.Item> = runCatching {
        val d = MinisHostPaths.resolve(app, dir)
        val out = mutableListOf<PotokCollective.Item>()
        val arch = File(d, PotokCollective.ARCHETYPES_FILE)
        if (arch.isFile) out.addAll(PotokCollective.parse(arch.readText(), PotokCollective.ARCHETYPE))
        val mot = File(d, PotokCollective.MOTIVES_FILE)
        if (mot.isFile) out.addAll(PotokCollective.parse(mot.readText(), PotokCollective.MOTIVE))
        out
    }.getOrDefault(emptyList())

    /** Одна строка в тех-лог Потока (AppLogger + файл). Текст сна сюда не попадает. */
    private fun trace(app: Context, event: String, detail: String?) {
        val line = "dream: $event" + if (detail != null) " — $detail" else ""
        runCatching { AppLogger.info(TAG, line) }
        runCatching {
            val dir = MinisHostPaths.resolve(app, TECH_DIR)
            dir.mkdirs()
            val f = File(dir, "dream-tech-" + dayOf(System.currentTimeMillis()) + ".md")
            f.parentFile?.mkdirs()
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            f.appendText("$stamp | $line\n")
        }
    }
}
