package com.openminis.app.agent.potok

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * [T-lucia-potok-idle] The initiative must not wait for Denis to open a chat.
 *
 * The in-service ticker only ticks while a session is ACTIVE
 * (AgentForegroundService.startSessionPowerObserver): with the phone idle the
 * process sleeps and no check ever runs, so "написать первой" could only
 * happen while he was already in the app — which is not first at all.
 *
 * This worker is the wake-up that does not need a session: every
 * [INTERVAL_MIN] minutes WorkManager runs one Potok tick, settles elapsed time
 * and calls [PotokInitiative.check], which is itself gated by due(), the
 * ritual switch and arbitrate(). The check writes one trace line to
 * [PotokTechLog] and — only if a channel fires — queues ONE one-shot warm
 * message to Denis's main chat. No chat is opened for the check itself.
 *
 * Cost: one short wake every half hour; no wake lock, no network.
 */
class PotokWakeWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext
        runCatching {
            val heart = PotokHeart.get(app)
            heart.tick()
            if (PotokInitiative.due(app)) PotokInitiative.check(app, heart)
        }.onFailure {
            PotokTechLog.line(
                app, "пробуждение: ошибка", "",
                it.javaClass.simpleName + ": " + (it.message ?: ""),
            )
        }
        // Always success: a failed run would be retried with backoff and would
        // only burn battery on a diagnostic path.
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "potok-wake"
        /** WorkManager's floor is 15 minutes; half an hour is plenty for hour-scale drives. */
        const val INTERVAL_MIN = 30L

        fun schedule(ctx: Context) {
            runCatching {
                val req = PeriodicWorkRequestBuilder<PotokWakeWorker>(INTERVAL_MIN, TimeUnit.MINUTES)
                    .build()
                WorkManager.getInstance(ctx.applicationContext)
                    .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
            }
        }
    }
}
