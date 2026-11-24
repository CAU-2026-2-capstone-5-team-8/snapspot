package com.capstone.snapspot

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.EventSink
import com.capstone.snapspot.diagnostics.JsonlEventSink
import com.capstone.snapspot.geofence.RegistrationStore
import com.capstone.snapspot.core.SpeedFeed
import com.capstone.snapspot.core.StepProbe
import com.capstone.snapspot.core.fallbackBundleName
import com.capstone.snapspot.core.clampDailyCap
import com.capstone.snapspot.core.minGapMs
import com.capstone.snapspot.core.regionLimitMs
import com.capstone.snapspot.data.ActivityStateStore
import com.capstone.snapspot.data.AlertLogStore
import com.capstone.snapspot.data.FileBranchCache
import com.capstone.snapspot.data.LastFixStore
import com.capstone.snapspot.data.PendingStore
import com.capstone.snapspot.data.RegionNames
import com.capstone.snapspot.data.SettingsStore
import com.capstone.snapspot.data.ShadowHoldStore
import com.capstone.snapspot.data.SuggestionCache
import com.capstone.snapspot.data.TasteCategories
import com.capstone.snapspot.data.TasteDislikes
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.geofence.GeofenceSync
import com.capstone.snapspot.image.ShotReader
import com.capstone.snapspot.location.AndroidStepSource
import com.capstone.snapspot.location.LocationTracker
import com.capstone.snapspot.location.StepSource
import com.capstone.snapspot.location.motion.ActivityMode
import com.capstone.snapspot.location.motion.ActivityRegistrar
import com.capstone.snapspot.location.motion.MotionVariants
import com.capstone.snapspot.net.GeminiClient
import com.capstone.snapspot.net.KakaoHttp
import com.capstone.snapspot.net.TmapWalk
import com.capstone.snapspot.notify.AlertService
import com.capstone.snapspot.notify.AndroidNotifier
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
        // Two files of this size at most. The one-minute activity reports alone are about 0.7 MB a day, so the
        // default of 1 MB would push a field run's geofence events out within a day or two.
        sink = if (BuildConfig.DEBUG) JsonlEventSink(File(ctx.filesDir, "geofence-debug"), maxBytes = 8L * 1_048_576) else EventSink {},
        elapsed = SystemClock::elapsedRealtime,
        bootCount = bootCount,
    )
    val registration = RegistrationStore(dir, bootCount)
    val kakao = KakaoHttp(BuildConfig.KAKAO_REST_KEY, http)
    val walk = TmapWalk(BuildConfig.TMAP_APP_KEY, http)
    val gemini = GeminiClient(BuildConfig.GEMINI_API_KEY, BuildConfig.GEMINI_MODEL.ifEmpty { "gemini-3.5-flash-lite" }, http)
    /** Reads screenshots on the device first and hides personal information before Gemini sees any of it. */
    val reader = ShotReader(gemini)
    val branchCache = FileBranchCache(dir)
    val pending = PendingStore(dir)
    /** Where the last geofence event was, so an event without a speed gets an average speed from the one before. */
    val lastFix = LastFixStore(dir)
    /** Step counter for telling a bus jam from a walk; test doubles replace it. */
    val steps: StepSource = AndroidStepSource(ctx)
    /** When and where alerts were posted: the daily cap, minimum gap and region limit read it. */
    val alertLog = AlertLogStore(dir)
    /** What the user chose (the first-run explanation, how long a region stays quiet); read by [AlertService] and the screens. */
    val settings = SettingsStore(dir)
    /** The last state the OS reported by a transition (walking, vehicle, still); read by `activity` and `hybrid`. */
    val activityState = ActivityStateStore(dir)
    /** The last state the OS reported in its one-minute reports; read by `activity-poll`. A file of its own. */
    val activityPollState = ActivityStateStore(dir, ActivityStateStore.POLL_FILE)
    /** Which way of telling walking from a vehicle runs: the stored choice in a debug build, the default otherwise. */
    val motion = MotionVariants(settings, steps, activityState, activityPollState, debug = BuildConfig.DEBUG)
    val activityRegistrar = ActivityRegistrar(ctx, history)

    /**
     * Whether every variant's decision is recorded at an entry, not only the running one's (core/motion/Shadow.kt):
     * only a debug build that asks for it.
     */
    fun shadowOn(): Boolean = BuildConfig.DEBUG && settings.state.value.shadowVariants

    /**
     * A step counter of its own for the shadow step check a minute after an entry (geofence/SpeedProbeService.kt).
     * Reading [steps] there as well would keep that one switched on for longer, and a later recheck of the running
     * variant would then trust a low step count it does not trust now.
     */
    val shadowSteps: StepSource = AndroidStepSource(ctx)

    /**
     * Asks the OS for the reports the current variant reads (and stops the others), or for both kinds while every
     * variant is recorded. Safe to call any time.
     */
    fun applyMotionMode() = activityRegistrar.apply(if (shadowOn()) ActivityMode.BOTH else motion.current().mode)

    /** Whether a slow arrival is held for its step check even where no alert could go out: only a debug build that asks for it. */
    fun stepCheckEvenIfBlocked(): Boolean = BuildConfig.DEBUG && settings.state.value.stepCheckWhenBlocked

    /** Whether a geofence entry starts the one-minute GPS speed probe: only a debug build that asks for it. */
    fun speedProbeOn(): Boolean = BuildConfig.DEBUG && settings.state.value.speedProbe

    /** The probe's GPS speeds, for the entry decision that waits for one (core/GpsSpeed.kt). In memory only. */
    val speedFeed = SpeedFeed()

    /** Whether an entry's decision waits for the probe's GPS speed: only with the probe on, and the switch for it. */
    fun gpsSpeedInJudgment(): Boolean = speedProbeOn() && settings.state.value.speedInJudgment

    /** One look at the held alerts at a time, whether the recheck worker or the step check service does it. */
    val recheckLock = Mutex()

    /** Every variant's shadow holds (core/motion/ShadowHolds.kt): a debug record, never alerted. Touches no file until used. */
    val shadowHolds = ShadowHoldStore(dir)

    /**
     * One look at the shadow holds at a time, whether their recheck worker, the speed probe service or the debug
     * switch does it. The geofence worker never takes it: adding a hold must not wait for a recheck's position.
     */
    val shadowLock = Mutex()

    /** What the debug screen's one-minute service test found last (null before the first one); lost with the process. */
    val stepServiceProbe = MutableStateFlow<StepProbe?>(null)
    val regionNames = RegionNames(dir)
    /** Kakao category paths of saved places, for taste suggestions (worked out on the phone, no AI). */
    val tasteCategories = TasteCategories(dir)
    /** "별로예요" taps on taste suggestions, on the phone only. */
    val tasteDislikes = TasteDislikes(dir)
    /** The last taste suggestions, for the 동네 widget. */
    val suggestionCache = SuggestionCache(dir)
    /** Set by the home screen's lifecycle; read by [AlertService]. */
    @Volatile var onScreen = false
    val alerts = AlertService(repo, AndroidNotifier(ctx), onScreen = { onScreen }, bundleName = { b -> regionNames.cached(b.center) ?: fallbackBundleName(b) },
        history = history, branchName = registration::branchName, log = alertLog,
        regionLimitMs = { regionLimitMs(settings.state.value.regionHours) },
        pausedUntil = { settings.state.value.alertsPausedUntil },
        dailyCap = { clampDailyCap(settings.state.value.dailyCap) },
        minGapMs = { minGapMs(settings.state.value.gapHours) },
        mutedPlaceIds = { settings.state.value.mutedPlaceIds },
        mutedBrandKeys = { settings.state.value.mutedBrandKeys },
        mutedBranchIds = { settings.state.value.mutedBranchIds })
    val geofenceSync = GeofenceSync(ctx, repo, kakao, branchCache, registration, history)
    val location = LocationTracker(ctx)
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
        container.applyMotionMode()
        mapReady = BuildConfig.KAKAO_NATIVE_KEY.isNotEmpty() &&
            runCatching { KakaoMapSdk.init(this, BuildConfig.KAKAO_NATIVE_KEY) }.isSuccess
        // Every write to gifticons or the alert window passes through these flows, so the widgets follow them.
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
            .refreshWidgetsOn(container.repo.coupons, container.repo.window) { updateAllWidgets(this@SnapSpotApp) }
        // The 알림 and 동네 widgets follow the saved places, the geofence plan and the live fix.
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
            .refreshAroundOn(container.repo.places, container.repo.window, container.location.here) {
                updateSmallWidgets(this@SnapSpotApp)
                // The 동네 widget's course, nearest branch and distances follow the same position.
                NearbyWidget().updateAll(this@SnapSpotApp)
            }
    }
}
