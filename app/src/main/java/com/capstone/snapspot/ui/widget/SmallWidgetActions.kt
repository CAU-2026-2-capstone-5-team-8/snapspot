package com.capstone.snapspot.ui.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.ALERTS_OFF
import com.capstone.snapspot.core.alertsPaused
import com.capstone.snapspot.core.pauseForHour
import com.capstone.snapspot.core.pauseUntilEndOfToday
import java.util.concurrent.TimeUnit

/** The pause as stored right now (null = alerts on). */
internal fun pausedUntil(ctx: Context): Long? =
    (ctx.applicationContext as SnapSpotApp).container.settings.state.value.alertsPausedUntil

/** Stores the pause, redraws both small widgets, and redraws them again when a timed pause runs out. */
internal suspend fun setAlertPause(ctx: Context, until: Long?) {
    (ctx.applicationContext as SnapSpotApp).container.settings.setAlertsPausedUntil(until)
    val work = WorkManager.getInstance(ctx)
    val now = System.currentTimeMillis()
    if (until == null || until == ALERTS_OFF || until <= now) work.cancelUniqueWork(PAUSE_END_WORK)
    else work.enqueueUniqueWork(
        PAUSE_END_WORK,
        ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<AlertPauseEndWorker>().setInitialDelay(until - now + 1_000, TimeUnit.MILLISECONDS).build(),
    )
    updateSmallWidgets(ctx)
}

suspend fun updateSmallWidgets(ctx: Context) {
    QuickWidget().updateAll(ctx)
    AlertWidget().updateAll(ctx)
}

private const val PAUSE_END_WORK = "alert_pause_end"

/** Redraws the small widgets when a pause ends, so they stop saying "쉬어요". The pause itself needs no clearing. */
class AlertPauseEndWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        updateSmallWidgets(applicationContext)
        return Result.success()
    }
}

/** 빠른 실행 "알림 쉬기": rests alerts for an hour; tapped while resting (or off), turns them back on. */
class QuickPauseAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val now = System.currentTimeMillis()
        setAlertPause(context, if (alertsPaused(pausedUntil(context), now)) null else pauseForHour(now))
    }
}

/** 알림 widget switch: on → off until turned on again; off or resting → on. */
class AlertSwitchAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val now = System.currentTimeMillis()
        setAlertPause(context, if (alertsPaused(pausedUntil(context), now)) null else ALERTS_OFF)
    }
}

/** "1시간 쉬기". */
class PauseHourAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        setAlertPause(context, pauseForHour(System.currentTimeMillis()))
    }
}

/** "오늘은 쉬기": until the next local midnight. */
class PauseTodayAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        setAlertPause(context, pauseUntilEndOfToday(System.currentTimeMillis()))
    }
}

/** "다시 켜기". */
class ResumeAlertsAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        setAlertPause(context, null)
    }
}
