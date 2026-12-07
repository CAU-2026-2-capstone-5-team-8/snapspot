package com.capstone.snapspot.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.capstone.snapspot.core.MIN_ROUTE_PLACES
import com.capstone.snapspot.core.ShareRead
import com.capstone.snapspot.core.readShare
import com.capstone.snapspot.image.CameraPhotos
import com.capstone.snapspot.ui.add.AddScreen
import com.capstone.snapspot.ui.add.AddViewModel
import com.capstone.snapspot.ui.add.MAX_BATCH
import com.capstone.snapspot.ui.add.SearchScreen
import com.capstone.snapspot.ui.add.SearchViewModel
import com.capstone.snapspot.ui.add.importSummary
import com.capstone.snapspot.ui.add.pasteableClip
import com.capstone.snapspot.ui.add.shareErrorMessage
import com.capstone.snapspot.ui.coupon.CouponScreen
import com.capstone.snapspot.ui.home.HomeScreen
import com.capstone.snapspot.ui.home.HomeViewModel
import com.capstone.snapspot.ui.settings.IntroDialog
import com.capstone.snapspot.ui.settings.SettingsScreen
import com.capstone.snapspot.ui.settings.SettingsViewModel
import com.capstone.snapspot.ui.share.SHARE_ROUTE
import com.capstone.snapspot.ui.share.ShareScreen
import com.capstone.snapspot.ui.share.shareRoute
import com.capstone.snapspot.ui.share.sharedStart
import com.capstone.snapspot.ui.status.StatusScreen
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.SnapShapes
import com.capstone.snapspot.ui.theme.SnapType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Screens: home (map + list), add, search (a place by name), share (places as a QR code), status, settings, coupon/{id}. `deepLink` comes from tapped notifications
 * the 빠른 실행 widget (snapspot://add, route, map) and the app icon's shortcuts (add, camera), `shared` from images other apps shared to SnapSpot.
 */
@Composable
fun SnapSpotNav(deepLink: Uri?, onDeepLinkHandled: () -> Unit, shared: List<Uri>?, onSharedHandled: () -> Unit) {
    val nav = rememberNavController()
    val home: HomeViewModel = viewModel()
    val add: AddViewModel = viewModel()
    val search: SearchViewModel = viewModel()
    val settingsVm: SettingsViewModel = viewModel()
    val prefs by settingsVm.settings.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var explainBackground by remember { mutableStateOf(false) }
    var missingKey by remember { mutableStateOf(false) }
    var askedOnce by rememberSaveable { mutableStateOf(false) }
    // The camera can recreate this activity or process while it is in the foreground.
    var cameraUri by rememberSaveable { mutableStateOf<String?>(null) }

    // Re-check permissions and reload data written by background work whenever the app comes back;
    // stop following the position while it is out of sight.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> home.onResume()
                Lifecycle.Event.ON_STOP -> home.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    val background = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { home.refreshPerms() }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        home.refreshPerms()
        if (home.perms.value.fg && !home.perms.value.bg) explainBackground = true
    }
    val foreground = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        home.refreshPerms()
        when {
            !home.perms.value.fg -> Unit
            Build.VERSION.SDK_INT >= 33 && !home.perms.value.notif -> notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            !home.perms.value.bg -> explainBackground = true
        }
    }
    fun askPermissions() {
        val p = home.perms.value
        when {
            !p.fg -> foreground.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            Build.VERSION.SDK_INT >= 33 && !p.notif -> notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            !p.bg -> explainBackground = true
            !p.notif -> ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
            !p.net -> ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        }
    }
    // The first-run explanation of the alert interval comes first; the permission prompts follow it.
    LaunchedEffect(prefs.introSeen) {
        if (prefs.introSeen && !askedOnce && !home.perms.value.fg) {
            askedOnce = true
            askPermissions()
        }
    }
    if (!prefs.introSeen) IntroDialog(onDone = settingsVm::finishIntro)

    // Step counting only sharpens the bus check, so it is asked once, after the location steps are done.
    val perms by home.perms.collectAsState()
    val activityRecognition = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var explainSteps by remember { mutableStateOf(false) }
    LaunchedEffect(perms.fg, perms.bg) {
        val prefs = ctx.getSharedPreferences("snapspot", android.content.Context.MODE_PRIVATE)
        val asked = runCatching { prefs.getBoolean("askedSteps", false) }.getOrDefault(true)
        val missing = Build.VERSION.SDK_INT >= 29 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED
        if (perms.fg && perms.bg && missing && !asked) {
            runCatching { prefs.edit().putBoolean("askedSteps", true).apply() }
            explainSteps = true
        }
    }

    fun addScreenshots(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (!add.hasGeminiKey()) {
            uris.forEach { CameraPhotos.discard(ctx, it) }
            missingKey = true
            return
        }
        val left = add.start(uris)
        if (left > 0) Toast.makeText(ctx, "한 번에 ${MAX_BATCH}장까지 넣을 수 있어서 앞의 ${MAX_BATCH}장만 읽을게요.", Toast.LENGTH_LONG).show()
        nav.navigate("add") { launchSingleTop = true }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_BATCH)) { uris ->
        addScreenshots(uris)
    }
    // 복사한 이미지 넣기: only the clip's type is checked until the tap, so Android's "pasted" notice
    // appears only when the user asked for it. The clipboard is readable only while the window has focus.
    val clipboard = remember { ctx.getSystemService(ClipboardManager::class.java) }
    val focused = LocalWindowInfo.current.isWindowFocused
    var clipStamp by remember { mutableStateOf<Long?>(null) }
    var usedClip by rememberSaveable { mutableStateOf(0L) }
    fun checkClip() {
        val d = runCatching { clipboard?.primaryClipDescription }.getOrNull()
        clipStamp = d?.takeIf { pasteableClip(it.hasMimeType("image/*"), it.timestamp, System.currentTimeMillis()) }?.timestamp
    }
    LaunchedEffect(focused) { if (focused) checkClip() }
    DisposableEffect(clipboard) {
        val listener = ClipboardManager.OnPrimaryClipChangedListener { checkClip() }
        clipboard?.addPrimaryClipChangedListener(listener)
        onDispose { clipboard?.removePrimaryClipChangedListener(listener) }
    }
    fun paste() {
        usedClip = clipStamp ?: 0L
        clipStamp = null
        val clip = runCatching { clipboard?.primaryClip }.getOrNull()
        val uris = clip?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } }.orEmpty()
        if (uris.isEmpty()) Toast.makeText(ctx, "복사한 이미지를 열지 못했어요. 갤러리에서 골라 주세요.", Toast.LENGTH_LONG).show()
        else addScreenshots(uris)
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val uri = cameraUri?.let(Uri::parse)
        cameraUri = null
        if (uri != null) {
            if (saved) addScreenshots(listOf(uri)) else CameraPhotos.discard(ctx, uri)
        }
    }

    fun takePhoto() {
        if (cameraUri != null) return
        try {
            val uri = CameraPhotos.create(ctx)
            cameraUri = uri.toString()
            camera.launch(uri)
        } catch (e: Exception) {
            cameraUri?.let { CameraPhotos.discard(ctx, Uri.parse(it)) }
            cameraUri = null
            val message = if (e is ActivityNotFoundException) "카메라 앱을 찾을 수 없어요. 갤러리에서 사진을 골라 주세요."
                else "카메라를 열지 못했어요. 잠시 뒤 다시 시도해 주세요."
            Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(shared) {
        val uris = shared ?: return@LaunchedEffect
        addScreenshots(uris)
        onSharedHandled()
    }

    LaunchedEffect(deepLink) {
        val uri = deepLink ?: return@LaunchedEffect
        val id = uri.lastPathSegment
        when (uri.host) {
            "coupon" -> if (id != null) nav.navigate("coupon/$id")
            "place" -> {
                nav.popBackStack("home", inclusive = false)
                if (id != null) home.focusOn(id)
            }
            "bundle" -> {
                nav.popBackStack("home", inclusive = false)
                if (id != null) home.openBundleFor(id)
            }
            // From the 빠른 실행 widget: the home screen's 갤러리, 코스 만들기 and the map.
            "add" -> {
                nav.popBackStack("home", inclusive = false)
                if (!add.hasGeminiKey()) missingKey = true
                else picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            "camera" -> {
                nav.popBackStack("home", inclusive = false)
                if (!add.hasGeminiKey()) missingKey = true else takePhoto()
            }
            "route" -> {
                nav.popBackStack("home", inclusive = false)
                // Bundles are worked out in the background; on a cold start they may take a moment. The 동네 widget
                // names the course it shows; without one (빠른 실행) the nearest, so wait a little for a position too.
                val wanted = id
                val ready = if (wanted != null) withTimeoutOrNull(3_000) { home.bundles.first { l -> l.any { it.bundle.id == wanted } } }
                else withTimeoutOrNull(3_000) { home.bundles.first { it.isNotEmpty() && home.here.value != null } }
                // The named course is gone, or no position came: any course, once there is one.
                val list = ready ?: withTimeoutOrNull(1_000) { home.bundles.first { it.isNotEmpty() } }.orEmpty()
                val first = list.firstOrNull { it.bundle.id == wanted } ?: list.firstOrNull()
                if (first != null) home.chooseRoutePlaces(first.bundle.id)
                else Toast.makeText(ctx, "코스로 묶을 저장 장소가 아직 없어요.", Toast.LENGTH_LONG).show()
            }
            "map" -> nav.popBackStack("home", inclusive = false)
            // A shared-places link: shown for confirming, never saved on its own.
            "import" -> {
                nav.popBackStack("home", inclusive = false)
                when (val share = readShare(uri.toString())) {
                    is ShareRead.Places -> { add.startShared(share); nav.navigate("add") { launchSingleTop = true } }
                    else -> Toast.makeText(ctx, shareErrorMessage(share ?: ShareRead.Broken), Toast.LENGTH_LONG).show()
                }
            }
        }
        onDeepLinkHandled()
    }

    NavHost(nav, startDestination = "home") {
        composable("home") {
            HomeScreen(
                vm = home,
                onCamera = {
                    if (!add.hasGeminiKey()) missingKey = true else takePhoto()
                },
                onGallery = {
                    if (!add.hasGeminiKey()) missingKey = true
                    else picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                onSearch = {
                    if (!search.hasKakaoKey()) Toast.makeText(ctx, "local.properties 파일에 KAKAO_REST_KEY를 넣고 다시 빌드해 주세요.", Toast.LENGTH_LONG).show()
                    else {
                        search.reset()
                        nav.navigate("search")
                    }
                },
                onPaste = { paste() }.takeIf { clipStamp != null && clipStamp != usedClip },
                onStatus = { nav.navigate("status") },
                onSettings = { nav.navigate("settings") },
                onCoupon = { nav.navigate("coupon/$it") },
                onEditPlace = { p -> add.startEdit(p); nav.navigate("add") { launchSingleTop = true } },
                onShare = { ids, start -> nav.navigate(shareRoute(ids, start)) },
                onAskPermissions = ::askPermissions,
            )
        }
        composable("add") {
            // Back closes the whole batch, so screenshots still waiting are not read for nothing.
            BackHandler { add.cancel(); nav.popBackStack() }
            AddScreen(
                vm = add,
                onClose = { nav.popBackStack() },
                onSaved = { kind, id ->
                    nav.popBackStack("home", inclusive = false)
                    if (kind == "place") home.focusOn(id) else nav.navigate("coupon/$id")
                },
                onImported = { done ->
                    nav.popBackStack("home", inclusive = false)
                    Toast.makeText(ctx, importSummary(done.added), Toast.LENGTH_LONG).show()
                    scope.launch {
                        val opened = done.course && done.ids.size >= MIN_ROUTE_PLACES && home.openSharedCourse(done.ids)
                        if (!opened) done.ids.firstOrNull()?.let(home::focusOn)
                        if (!opened && done.course) Toast.makeText(ctx, "서로 가까운 곳이 3곳이 안 돼서 코스로는 열지 못했어요. 장소는 저장돼 있어요.", Toast.LENGTH_LONG).show()
                    }
                },
                onFinished = { summary ->
                    nav.popBackStack("home", inclusive = false)
                    Toast.makeText(ctx, summary, Toast.LENGTH_LONG).show()
                },
                onOpenPlace = { id -> nav.popBackStack("home", inclusive = false); home.focusOn(id) },
                onOpenCoupon = { id -> nav.popBackStack("home", inclusive = false); nav.navigate("coupon/$id") },
            )
        }
        composable("search") {
            SearchScreen(
                vm = search,
                // The form opens over the results, so going back from it returns to them.
                onPick = { c -> add.startFrom(c); nav.navigate("add") { launchSingleTop = true } },
                onOpenSaved = { id -> nav.popBackStack("home", inclusive = false); home.focusOn(id) },
                onBack = { nav.popBackStack() },
            )
        }
        composable(
            SHARE_ROUTE,
            arguments = listOf("ids", "at", "walk", "meals").map { navArgument(it) { type = NavType.StringType; defaultValue = "" } },
        ) { entry ->
            val places by home.places.collectAsState()
            ShareScreen(
                places, entry.arguments?.getString("ids").orEmpty().split(",").filter { it.isNotEmpty() },
                start = remember(entry) { sharedStart { entry.arguments?.getString(it).orEmpty() } }, onBack = { nav.popBackStack() },
            )
        }
        composable("status") {
            StatusScreen(
                vm = home,
                onBack = { nav.popBackStack() },
                onAskPermissions = ::askPermissions,
                onLocationSettings = { ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) },
            )
        }
        composable("settings") {
            SettingsScreen(vm = settingsVm, onBack = { nav.popBackStack() })
        }
        composable("coupon/{id}", arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
            CouponScreen(vm = home, id = entry.arguments?.getString("id").orEmpty(), onClose = { nav.popBackStack() })
        }
    }

    if (explainSteps) {
        AlertDialog(
            onDismissRequest = { explainSteps = false },
            title = { Text("걸음 수 확인", style = SnapType.title) },
            text = { Text("버스나 차에 타고 있을 때 잘못 울리는 알림을 줄이려고 걸음 수를 확인해요. 걸음 수는 기기 안에서만 쓰고 어디로도 보내지 않아요. 허용하지 않아도 앱은 그대로 동작해요.", style = SnapType.body) },
            confirmButton = {
                TextButton(onClick = {
                    explainSteps = false
                    if (Build.VERSION.SDK_INT >= 29) activityRecognition.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                }) { Text("허용하기", color = SnapColors.ink, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { explainSteps = false }) { Text("나중에", color = SnapColors.muted) } },
            containerColor = SnapColors.surface,
            shape = SnapShapes.card,
        )
    }

    if (explainBackground) {
        AlertDialog(
            onDismissRequest = { explainBackground = false },
            title = { Text("백그라운드 위치", style = SnapType.title) },
            text = { Text("앱을 닫아도 알림을 받으려면 위치 권한을 \"항상 허용\"으로 바꿔 주세요. 다음 화면에서 \"항상 허용\"을 골라 주세요.", style = SnapType.body) },
            confirmButton = {
                TextButton(onClick = {
                    explainBackground = false
                    if (Build.VERSION.SDK_INT >= 29) background.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                }) { Text("설정하기", color = SnapColors.ink, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { explainBackground = false }) { Text("나중에", color = SnapColors.muted) } },
            containerColor = SnapColors.surface,
            shape = SnapShapes.card,
        )
    }
    if (missingKey) {
        AlertDialog(
            onDismissRequest = { missingKey = false },
            title = { Text("설정이 필요해요", style = SnapType.title) },
            text = { Text("local.properties 파일에 GEMINI_API_KEY를 넣고 다시 빌드해 주세요.", style = SnapType.body) },
            confirmButton = { TextButton(onClick = { missingKey = false }) { Text("확인", color = SnapColors.ink) } },
            containerColor = SnapColors.surface,
            shape = SnapShapes.card,
        )
    }
}
