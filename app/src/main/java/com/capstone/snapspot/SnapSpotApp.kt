package com.capstone.snapspot

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.EventSink
import com.capstone.snapspot.diagnostics.JsonlEventSink
import com.capstone.snapspot.geofence.RegistrationStore
import com.capstone.snapspot.core.clampDailyCap
import com.capstone.snapspot.core.minGapMs
import com.capstone.snapspot.core.regionLimitMs
import com.capstone.snapspot.data.AlertLogStore
import com.capstone.snapspot.data.FileBranchCache
import com.capstone.snapspot.data.LastFixStore
import com.capstone.snapspot.data.MorningStore
import com.capstone.snapspot.data.PendingStore
import com.capstone.snapspot.data.RefreshHoldStore
import com.capstone.snapspot.data.RegionNames
import com.capstone.snapspot.data.SettingsStore
import com.capstone.snapspot.data.SuggestionCache
import com.capstone.snapspot.data.TasteCategories
import com.capstone.snapspot.data.TasteDislikes
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.geofence.GeofenceSync
import com.capstone.snapspot.image.ShotReader
import com.capstone.snapspot.location.AndroidStepSource
import com.capstone.snapspot.location.LocationTracker
import com.capstone.snapspot.location.StepSource
import com.capstone.snapspot.net.GeminiClient
import com.capstone.snapspot.net.KakaoHttp
import com.capstone.snapspot.net.TmapWalk
import com.capstone.snapspot.notify.AlertService
import com.capstone.snapspot.notify.AndroidNotifier
import com.capstone.snapspot.notify.MORNING_CHANNEL_ID
import com.capstone.snapspot.notify.MorningAlertService
import com.capstone.snapspot.notify.MorningWorker
import com.capstone.snapspot.notify.ensureChannel
import androidx.glance.appwidget.updateAll
import com.capstone.snapspot.ui.widget.NearbyWidget
import com.capstone.snapspot.ui.widget.refreshAroundOn
import com.capstone.snapspot.ui.widget.refreshWidgetsOn
import com.capstone.snapspot.ui.widget.updateSmallWidgets
import com.capstone.snapspot.ui.widget.updateAllWidgets
import com.kakao.vectormap.KakaoMapSdk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** One instance of everything, shared by screens, receivers and workers in this process. */
class AppContainer(ctx: Context) {
    private val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
    private val dir = File(ctx.filesDir, "store")
    val repo = Repository(dir)
    private val bootCount = runCatching { Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT) }.getOrNull()
    val history = EventHistory(
        sink = if (BuildConfig.DEBUG) JsonlEventSink(File(ctx.filesDir, "geofence-debug")) else EventSink {},
        elapsed = SystemClock::elapsedRealtime,
        bootCount = bootCount,
    )
    val registration = RegistrationStore(dir, bootCount)
    val kakao = KakaoHttp(BuildConfig.KAKAO_REST_KEY, http)
    val walk = TmapWalk(BuildConfig.TMAP_APP_KEY, http)
    val gemini = GeminiClient(
        BuildConfig.GEMINI_API_KEY, BuildConfig.GEMINI_MODEL.ifEmpty { "gemini-3.5-flash-lite" }, http,
        base = BuildConfig.GEMINI_BASE, embedUrl = BuildConfig.GEMINI_EMBED_URL,
    )
    /** Reads screenshots on the device first and hides personal information before Gemini sees any of it. */
    val reader = ShotReader(gemini, maskDir = java.io.File(ctx.cacheDir, "masked"))
    val branchCache = FileBranchCache(dir)
    val pending = PendingStore(dir)
    /** Where the last geofence event was, so an event without a speed gets an average speed from the one before. */
    val lastFix = LastFixStore(dir)
    /** A re-plan held while moving fast, and the lock that the leaving event and its check share (geofence/RefreshHoldWorker.kt). */
    val refreshHold = RefreshHoldStore(dir)
    /** Step counter for telling a bus jam from a walk; test doubles replace it. */
    val steps: StepSource = AndroidStepSource(ctx)
    /** One look at the held alerts at a time, whether the recheck worker or the step check service does it. */
    val recheckLock = Mutex()
    /** When and where alerts were posted: the daily cap, minimum gap and region limit read it. */
    val alertLog = AlertLogStore(dir)
    /** What the user chose (the first-run explanation, how long a region stays quiet); read by [AlertService] and the screens. */
    val settings = SettingsStore(dir)
    val regionNames = RegionNames(dir)
    /** Kakao category paths of saved places, for taste suggestions (worked out on the phone, no AI). */
    val tasteCategories = TasteCategories(dir)
    /** "별로예요" taps on taste suggestions, on the phone only. */
    val tasteDislikes = TasteDislikes(dir)
    /** The last taste suggestions, for the 동네 widget. */
    val suggestionCache = SuggestionCache(dir)
    val alerts = AlertService(repo, AndroidNotifier(ctx),
        history = history, branchName = registration::branchName, log = alertLog,
        regionLimitMs = { regionLimitMs(settings.state.value.regionHours) },
        pausedUntil = { settings.state.value.alertsPausedUntil },
        dailyCap = { clampDailyCap(settings.state.value.dailyCap) },
        minGapMs = { minGapMs(settings.state.value.gapHours) },
        mutedPlaceIds = { settings.state.value.mutedPlaceIds },
        mutedBrandKeys = { settings.state.value.mutedBrandKeys },
        mutedBranchIds = { settings.state.value.mutedBranchIds })
    /** The one alert a morning about what ends soon; on its own channel and no limit. */
    val morning = MorningAlertService(repo, AndroidNotifier(ctx, MORNING_CHANNEL_ID), MorningStore(dir), history,
        enabled = { settings.state.value.morningAlert },
        pausedUntil = { settings.state.value.alertsPausedUntil },
        mutedPlaceIds = { settings.state.value.mutedPlaceIds },
        mutedBrandKeys = { settings.state.value.mutedBrandKeys })
    val geofenceSync = GeofenceSync(ctx, repo, kakao, branchCache, registration, history,
        mutedPlaceIds = { settings.state.value.mutedPlaceIds },
        mutedBrandKeys = { settings.state.value.mutedBrandKeys })
    val location = LocationTracker(ctx)
    /** When the running walk tracking ends by itself (ms), or null while it is off (location/WalkTrackingService.kt). */
    val walkTrackingUntil = MutableStateFlow<Long?>(null)
    /**
     * Shared screenshots read in the background that still need the user, by their copy's file URI.
     * Lost with the process; the add screen then reads the copy again.
     */
    val quickDrafts = java.util.concurrent.ConcurrentHashMap<String, com.capstone.snapspot.ui.add.Draft>()
}

class SnapSpotApp : Application() {
    lateinit var container: AppContainer
        private set

    /** False when the map SDK could not start (no native key, or no native library for this CPU). */
    var mapReady = false
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        ensureChannel(this)
        mapReady = BuildConfig.KAKAO_NATIVE_KEY.isNotEmpty() &&
            runCatching { KakaoMapSdk.init(this, BuildConfig.KAKAO_NATIVE_KEY) }.isSuccess
        if (container.settings.state.value.morningAlert) MorningWorker.schedule(this)
        // Every write to gifticons or the alert window passes through these flows, so the widgets follow them.
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
            .refreshWidgetsOn(container.repo.coupons, container.repo.window) { updateAllWidgets(this@SnapSpotApp) }
        // The 알림 and 동네 widgets follow the saved places, the geofence plan and the live fix.
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
            .refreshAroundOn(container.repo.places, container.repo.window, container.location.live.map { it?.at }) {
                updateSmallWidgets(this@SnapSpotApp)
                // The 동네 widget's course, nearest branch and distances follow the same position.
                NearbyWidget().updateAll(this@SnapSpotApp)
            }
    }
}
