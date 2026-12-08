package com.capstone.snapspot.share

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.capstone.snapspot.BuildConfig
import com.capstone.snapspot.MainActivity
import com.capstone.snapspot.R
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.image.PreparedShot
import com.capstone.snapspot.image.Screenshots
import com.capstone.snapspot.location.geocodePlace
import com.capstone.snapspot.notify.notificationsAllowed
import com.capstone.snapspot.ui.add.Draft
import com.capstone.snapspot.ui.add.Located
import com.capstone.snapspot.ui.add.Quick
import com.capstone.snapspot.ui.add.Stage
import com.capstone.snapspot.ui.add.filledFrom
import com.capstone.snapspot.ui.add.locate
import com.capstone.snapspot.ui.add.quickDecision
import com.capstone.snapspot.ui.add.quickNotice
import com.capstone.snapspot.ui.add.readErrorMessage
import com.capstone.snapspot.ui.add.reviewNotice
import com.capstone.snapspot.ui.add.withShare
import com.capstone.snapspot.ui.theme.SnapColors
import kotlin.coroutines.cancellation.CancellationException

private const val KEY_SHOTS = "shots"
private const val RESULT_CHANNEL = "save-results"
private const val ID_PROGRESS = 7301

/** Opens the add screen with these copies (file URIs), for the ones a background read could not finish. */
const val ACTION_REVIEW = "com.capstone.snapspot.REVIEW"
const val EXTRA_SHOTS = "shots"

/**
 * Reads screenshots shared from another app while the user stays in that app, saves what needs no
 * choice ([quickDecision]) and says so in one notification; the rest wait behind a second one.
 */
class QuickSaveWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    private val c = (ctx.applicationContext as SnapSpotApp).container

    override suspend fun doWork(): Result {
        val shots = inputData.getStringArray(KEY_SHOTS)?.toList().orEmpty()
        val results = mutableListOf<Quick>()
        val review = mutableListOf<String>()
        shots.forEachIndexed { i, fileUri ->
            val draft = readDraft(fileUri)
            val now = System.currentTimeMillis()
            val id = (now + i).toString(36)
            val q = quickDecision(draft, if (draft.kind == "coupon") "c_$id" else "p_$id", now, c.repo.places.value, c.repo.coupons.value)
            when (q) {
                is Quick.SaveCoupon -> c.repo.upsertCoupon(q.coupon)
                is Quick.SavePlace -> c.repo.upsertPlace(q.place)
                is Quick.Duplicate -> runCatching { Uri.parse(fileUri).path?.let { java.io.File(it).delete() } }
                Quick.Review -> {
                    c.quickDrafts[fileUri] = draft.copy(stage = Stage.READY)
                    review += fileUri
                }
            }
            results += q
        }
        // Saved without the app open: register the new place or brand now, not when the app opens next.
        if (results.any { it is Quick.SavePlace || it is Quick.SaveCoupon }) runCatching { c.geofenceSync.sync(null) }
        notifyResults(applicationContext, results, review, received = review.isNotEmpty() && review.all { c.quickDrafts[it]?.shared != null })
        return Result.success()
    }

    private suspend fun readDraft(fileUri: String): Draft {
        val base = Draft(stage = Stage.READING, kind = "place", imageUri = fileUri)
        return try {
            // With the code found in the full picture, if any, though this may be another process by now.
            val shot = Screenshots.ownCopy(applicationContext, Uri.parse(fileUri)) ?: PreparedShot(fileUri)
            val outcome = c.reader.read(shot)
            outcome.share?.let { return base.withShare(it, c.repo.places.value) }
            val d = base.filledFrom(outcome.extracted, outcome.barcode)
            if (d.kind == "coupon" || !d.isPlace) return d
            val kakao = c.kakao.takeIf { BuildConfig.KAKAO_REST_KEY.isNotEmpty() }
            val l: Located = locate(d.name, d.address, d.category, kakao) { n, a -> geocodePlace(applicationContext, n, a) }
            d.copy(coords = l.coords, matched = l.matched, candidates = l.candidates)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("SnapSpot", "shared screenshot read failed", e)
            base.copy(readError = "사진을 읽지 못했어요\n${readErrorMessage(e)}")
        }
    }

    // Before Android 12 an expedited job runs as a foreground service and needs a notification of its own.
    override suspend fun getForegroundInfo(): ForegroundInfo {
        ensureResultChannel(applicationContext)
        val n = NotificationCompat.Builder(applicationContext, RESULT_CHANNEL)
            .setSmallIcon(R.drawable.notification_icon)
            .setColor(SnapColors.ink.toArgb())
            .setContentTitle("공유한 사진을 읽고 있어요")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
        return ForegroundInfo(ID_PROGRESS, n)
    }

    companion object {
        fun enqueue(ctx: Context, fileUris: List<String>) {
            val work = OneTimeWorkRequestBuilder<QuickSaveWorker>()
                .setInputData(workDataOf(KEY_SHOTS to fileUris.toTypedArray()))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(ctx).enqueue(work)
        }
    }
}

fun ensureResultChannel(ctx: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val channel = NotificationChannel(RESULT_CHANNEL, "공유한 사진 저장 결과", NotificationManager.IMPORTANCE_DEFAULT)
    ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
}

/** The add screen for these copies, ready to confirm. */
fun reviewIntent(ctx: Context, fileUris: List<String>): Intent =
    Intent(ACTION_REVIEW, null, ctx, MainActivity::class.java)
        .putStringArrayListExtra(EXTRA_SHOTS, ArrayList(fileUris))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

/**
 * Each share gets notification ids of its own, so a later share never replaces an earlier one that
 * still holds screenshots waiting to be confirmed.
 */
private fun notifyResults(ctx: Context, results: List<Quick>, review: List<String>, received: Boolean) {
    val base = 7400 + ((System.currentTimeMillis() / 1000) % 100_000).toInt() * 2
    if (!notificationsAllowed(ctx)) return
    ensureResultChannel(ctx)
    val manager = NotificationManagerCompat.from(ctx)
    fun post(id: Int, title: String, body: String, open: Intent) {
        val pending = PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, RESULT_CHANNEL)
            .setSmallIcon(R.drawable.notification_icon)
            .setColor(SnapColors.ink.toArgb())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        try {
            manager.notify(id, n)
        } catch (_: SecurityException) {
        }
    }
    quickNotice(results)?.let { n ->
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(n.link), ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        post(base, n.title, n.body, open)
    }
    if (review.isNotEmpty()) {
        val (title, body) = reviewNotice(review.size, received)
        post(base + 1, title, body, reviewIntent(ctx, review))
    }
}
