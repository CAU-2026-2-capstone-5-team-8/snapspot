package com.capstone.snapspot.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import com.capstone.snapspot.MainActivity
import com.capstone.snapspot.R
import com.capstone.snapspot.ui.theme.SnapColors

const val CHANNEL_ID = "nearby-places"

/** The morning alert has its own: it is not urgent enough to pop up, and can be turned off in the phone's settings alone. */
const val MORNING_CHANNEL_ID = "ending-morning"

fun ensureChannel(ctx: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val channel = NotificationChannel(CHANNEL_ID, "근처 저장 장소 알림", NotificationManager.IMPORTANCE_HIGH).apply {
        vibrationPattern = longArrayOf(0, 250, 250, 250)
        enableVibration(true)
    }
    val morning = NotificationChannel(MORNING_CHANNEL_ID, "마감 임박 아침 알림", NotificationManager.IMPORTANCE_DEFAULT)
    ctx.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(channel, morning))
}

fun notificationsAllowed(ctx: Context): Boolean =
    (Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        NotificationManagerCompat.from(ctx).areNotificationsEnabled()

/** The alert channel, or the group it is in, is switched off while the app's notifications stay on. */
fun alertChannelBlocked(ctx: Context, channelId: String = CHANNEL_ID): Boolean {
    val manager = ctx.getSystemService(NotificationManager::class.java)
    val channel = manager.getNotificationChannel(channelId) ?: return false
    if (channel.importance == NotificationManager.IMPORTANCE_NONE) return true
    return Build.VERSION.SDK_INT >= 28 && channel.group?.let { manager.getNotificationChannelGroup(it)?.isBlocked } == true
}

class AndroidNotifier(private val ctx: Context, private val channelId: String = CHANNEL_ID) : Notifier {
    override fun show(id: Int, title: String, body: String, deepLink: String): PostResult = try {
        ensureChannel(ctx)
        if (!notificationsAllowed(ctx)) PostResult.PERMISSION_BLOCKED
        else if (alertChannelBlocked(ctx, channelId)) PostResult.CHANNEL_BLOCKED
        else post(id, title, body, deepLink)
    } catch (_: SecurityException) {
        PostResult.PERMISSION_BLOCKED
    } catch (_: Exception) {
        PostResult.FAILED
    }

    private fun post(id: Int, title: String, body: String, deepLink: String): PostResult {
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink), ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, channelId)
            .setSmallIcon(R.drawable.notification_icon)
            .setColor(SnapColors.ink.toArgb())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        NotificationManagerCompat.from(ctx).notify(id, n)
        return PostResult.REQUEST_ACCEPTED
    }
}
