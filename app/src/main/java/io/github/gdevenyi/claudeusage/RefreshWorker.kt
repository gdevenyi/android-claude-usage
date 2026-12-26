package io.github.gdevenyi.claudeusage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.glance.appwidget.updateAll
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Fetches usage and service status, then pushes the result to all surfaces. */
class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val repaintOnly = inputData.getBoolean(KEY_REPAINT_ONLY, false)
        val force = inputData.getBoolean(KEY_FORCE, false)
        val store = Store(applicationContext)

        if (!repaintOnly) {
            val now = System.currentTimeMillis()
            if (store.loggedIn && !store.authBroken) {
                val blockedByBackoff = !force && store.rateLimitUntil > now
                if (!blockedByBackoff) {
                    if (force) {
                        store.rateLimitRetries = 0
                        store.rateLimitUntil = 0L
                    }
                    try {
                        Usage.fetchAndCache(applicationContext)
                        store.lastError = ""
                        store.rateLimitRetries = 0
                        store.rateLimitUntil = 0L
                        Usage.cached(applicationContext)?.let { History.append(applicationContext, it) }
                    } catch (e: Usage.RateLimited) {
                        val retries = store.rateLimitRetries + 1
                        store.rateLimitRetries = retries
                        store.rateLimitUntil = System.currentTimeMillis() +
                            Usage.rateLimitBackoffMs(retries, e.retryAfterSec)
                        store.lastError = "rate_limited"
                        Log.w("ClaudeUsage", "usage rate limited (retry #$retries)", e)
                    } catch (e: Auth.AuthFailed) {
                        if (store.authBroken) store.lastError = "" else store.lastError = "network"
                        Log.w("ClaudeUsage", "auth failed during refresh", e)
                    } catch (e: Exception) {
                        store.lastError = "network"
                        Log.w("ClaudeUsage", "refresh failed", e)
                    }
                }
            }
            if (store.statusCheckEnabled) {
                runCatching { ServiceStatus.fetchAndCache(applicationContext) }
                    .onFailure { Log.w("ClaudeUsage", "service status check failed", it) }
            }
        }

        UsageWidget().updateAll(applicationContext)
        Notif.update(applicationContext)
        if (!repaintOnly) {
            Notif.runOutAlerts(applicationContext)
            Notif.thresholdAlerts(applicationContext)
        }
        Notif.armReset(applicationContext, Usage.cached(applicationContext)?.session?.resetsAt)
        return Result.success()
    }

    companion object {
        private const val KEY_FORCE = "force"
        private const val KEY_REPAINT_ONLY = "repaint_only"

        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<RefreshWorker>(
                Store(ctx).intervalMin.toLong(), TimeUnit.MINUTES
            )
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .build()
            WorkManager.getInstance(ctx)
                .enqueueUniquePeriodicWork("refresh", ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        fun refreshNow(ctx: Context, force: Boolean = false) {
            val data = Data.Builder().putBoolean(KEY_FORCE, force).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                "refresh-now",
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<RefreshWorker>().setInputData(data).build(),
            )
        }

        /** Repaints widget and notification immediately without network I/O. */
        fun repaint(ctx: Context) {
            val data = Data.Builder().putBoolean(KEY_REPAINT_ONLY, true).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                "repaint-now",
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<RefreshWorker>().setInputData(data).build(),
            )
        }
    }
}

/** Notification refresh button target: forces an immediate fetch. */
class RefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        RefreshWorker.refreshNow(context, force = true)
    }
}
