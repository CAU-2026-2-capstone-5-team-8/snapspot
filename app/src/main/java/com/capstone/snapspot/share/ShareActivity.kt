package com.capstone.snapspot.share

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.capstone.snapspot.BuildConfig
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.image.Screenshots
import com.capstone.snapspot.notify.notificationsAllowed
import com.capstone.snapspot.ui.add.Draft
import com.capstone.snapspot.ui.add.MAX_BATCH
import com.capstone.snapspot.ui.add.Stage
import com.capstone.snapspot.ui.add.withShare
import kotlinx.coroutines.launch

/**
 * Takes images shared from another app without showing SnapSpot: copies them (the sender's read
 * permission ends when this closes), hands them to [QuickSaveWorker] and goes back to the sender.
 * Without notifications there would be no way to report back, so the add screen opens instead.
 */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return finish()
        val uris = sharedUris(intent)
        if (uris.isEmpty()) return finish()
        val taken = uris.take(MAX_BATCH)
        val quiet = BuildConfig.GEMINI_API_KEY.isNotEmpty() && notificationsAllowed(this)
        if (quiet) {
            val over = if (uris.size > taken.size) " 앞의 ${MAX_BATCH}장만 읽을게요." else ""
            Toast.makeText(applicationContext, "SnapSpot이 읽고 있어요. 다 되면 알려 드릴게요.$over", Toast.LENGTH_SHORT).show()
        }
        lifecycleScope.launch {
            val c = (application as SnapSpotApp).container
            val copies = taken.mapNotNull { uri ->
                val shot = runCatching { Screenshots.prepare(applicationContext, uri) }.getOrNull() ?: return@mapNotNull null
                // Only the copy's address reaches the worker; a code found in the full picture waits here for it.
                shot.share?.let { c.quickDrafts[shot.fileUri] = Draft(Stage.READING, "place", shot.fileUri).withShare(it, c.repo.places.value) }
                shot.fileUri
            }
            when {
                copies.isEmpty() -> Toast.makeText(applicationContext, "사진을 열지 못했어요.", Toast.LENGTH_LONG).show()
                quiet -> QuickSaveWorker.enqueue(applicationContext, copies)
                else -> startActivity(reviewIntent(applicationContext, copies))
            }
            finish()
        }
    }
}

private fun sharedUris(intent: Intent?): List<Uri> = when (intent?.action) {
    Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
    Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
    else -> emptyList()
}
