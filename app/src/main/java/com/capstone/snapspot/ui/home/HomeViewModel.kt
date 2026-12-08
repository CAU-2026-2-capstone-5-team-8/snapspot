package com.capstone.snapspot.ui.home

import androidx.glance.appwidget.updateAll
import com.capstone.snapspot.ui.widget.NearbyWidget
import android.app.Application
import android.content.Context
import android.location.LocationManager
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.Bundle
import com.capstone.snapspot.core.placeRegionKey
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.CouponFetch
import com.capstone.snapspot.core.CouponStop
import com.capstone.snapspot.core.MIN_ROUTE_PLACES
import com.capstone.snapspot.core.REFRESH_ID
import com.capstone.snapspot.core.RouteMemo
import com.capstone.snapspot.core.RouteResult
import com.capstone.snapspot.core.MealFit
import com.capstone.snapspot.core.RouteSelection
import com.capstone.snapspot.core.Stop
import com.capstone.snapspot.core.Suggestion
import com.capstone.snapspot.core.MIN_TASTE_SAVES
import com.capstone.snapspot.core.placeFromSuggestion
import com.capstone.snapspot.core.kakaoPathOf
import com.capstone.snapspot.core.KakaoDoc
import com.capstone.snapspot.core.TasteSave
import com.capstone.snapspot.core.activeDislikes
import com.capstone.snapspot.core.pickSuggestions
import com.capstone.snapspot.core.tasteCandidates
import com.capstone.snapspot.core.tasteSaves
import com.capstone.snapspot.BuildConfig
import com.capstone.snapspot.core.WalkPath
import com.capstone.snapspot.core.branchSpotId
import com.capstone.snapspot.core.BrandChoice
import com.capstone.snapspot.core.BrandGroup
import com.capstone.snapspot.core.brandGroups
import com.capstone.snapspot.core.routeBrandChoices
import com.capstone.snapspot.core.routeBrands
import com.capstone.snapspot.core.toggleCourseBrand
import com.capstone.snapspot.core.brandKey
import com.capstone.snapspot.core.bundles
import com.capstone.snapspot.core.cellOf
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.fallbackBundleName
import com.capstone.snapspot.core.followBundles
import com.capstone.snapspot.core.isActive
import com.capstone.snapspot.core.isUrgent
import com.capstone.snapspot.core.model.Branch
import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Place
import com.capstone.snapspot.core.nearbyBranches
import com.capstone.snapspot.core.nearbyCouponStops
import com.capstone.snapspot.core.needsMapSearch
import com.capstone.snapspot.core.receivedNeighborhood
import com.capstone.snapspot.core.routeCouponStops
import com.capstone.snapspot.core.selectedRoutePlaces
import com.capstone.snapspot.core.stopsOf
import com.capstone.snapspot.core.walkKey
import com.capstone.snapspot.core.walkMinutes
import com.capstone.snapspot.core.walkingRouteStart
import com.capstone.snapspot.core.walkPath
import com.capstone.snapspot.geofence.RegistrationPhase
import com.capstone.snapspot.geofence.RecheckWorker
import com.capstone.snapspot.geofence.SyncResult
import com.capstone.snapspot.geofence.hasBackgroundLocation
import com.capstone.snapspot.geofence.hasFineLocation
import com.capstone.snapspot.notify.notificationsAllowed
import com.capstone.snapspot.ui.map.ME_GLIDE_MS
import com.capstone.snapspot.ui.map.MapFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** net: Android "Google Location Accuracy". When it is off, the OS drops every geofence. */
data class Perms(val notif: Boolean = false, val fg: Boolean = false, val bg: Boolean = false, val net: Boolean = true) {
    val alertsOn get() = notif && fg && bg && net
}

data class CouponItem(val coupon: Coupon, val active: Boolean, val urgent: Boolean, val nearest: Pair<String, Double>?)

/**
 * Route stops: the bundle's places in order, then one stop per coupon brand (any one of its branches).
 * [line]: where the route goes in walking order (the start, if any, then the picked option of each stop).
 */
data class BundleItem(
    val bundle: Bundle, val name: String, val coupons: List<CouponStop>, val route: RouteResult,
    val start: Coords?, val minutes: Int, val couponsFailed: Boolean,
    val routePlaces: List<Place> = bundle.places,
    val edited: Boolean = false,
    val selectionUnavailable: Boolean = false,
    val couponsLoading: Boolean = false,
    val selection: RouteSelection? = null,
    val routeReady: Boolean = false,
    val orderedPlaceIds: List<String> = emptyList(),
    /** The coupon brands the course can take stops from, for the chips under the switch. */
    val brandChoices: List<BrandChoice> = emptyList(),
) {
    val line: List<Coords> get() = listOfNotNull(start) + route.order.indices.map { i -> stopAt(route.order[i], route.picks[i]) }
    val walkKey: String get() = walkKey(start, route.order.indices.map { i -> stopAt(route.order[i], route.picks[i]) })

    private fun stopAt(stop: Int, pick: Int): Coords =
        if (stop < routePlaces.size) routePlaces[stop].let { Coords(it.latitude, it.longitude) }
        else coupons[stop - routePlaces.size].branches[pick].let { Coords(it.latitude, it.longitude) }
}

data class RoutePlaceRequest(
    val bundleId: String, val initialIds: Set<String>, val initialOrderedPlaceIds: List<String> = emptyList(),
    /** The open course's reasons for its order, kept unless the picker's order is edited. */
    val initialMealFits: List<MealFit> = emptyList(),
    val token: Long = System.nanoTime(),
)

private data class RouteOptions(
    val withCoupons: Set<String>, val selection: RouteSelection?, val groups: List<BrandGroup>, val openBundleId: String?,
    /** Per course: the brands the user left out of its coupon stops. */
    val left: Map<String, Set<String>> = emptyMap(),
) {
    fun brandsFor(bundleId: String): List<String> = routeBrands(groups, left[bundleId].orEmpty())
}
private data class CourseCouponKey(val bundleId: String, val stops: List<Coords>, val brands: List<String>, val edited: Boolean)
private data class CourseCouponRequest(val key: CourseCouponKey, val places: List<Place>)

/** Taste suggestions: tries per position before waiting for the next move, and the pause between them. */
private const val SUGGEST_TRIES = 5
private const val SUGGEST_RETRY_MS = 30_000L

/** The last Kakao answer for taste suggestions, so "별로예요" can pick again without a new request. */
private data class TastePool(val at: Coords, val saves: List<TasteSave>, val candidates: List<KakaoDoc>)

/** App-wide state behind the home screen (map + list), the status screen and the coupon screen. */
class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as SnapSpotApp).container
    val here: StateFlow<Coords?> = c.location.here
    /** The map's dot: every GPS fix while the app is open, so it glides along on a bus. */
    val dot: StateFlow<Coords?> = c.location.dot
    val window = c.repo.window
    val registration = c.registration.state
    /** Places the user turned alerts off for. */
    val mutedPlaceIds: StateFlow<Set<String>> = c.settings.state.map { it.mutedPlaceIds }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, c.settings.state.value.mutedPlaceIds)
    val mutedBrandKeys: StateFlow<Set<String>> = c.settings.state.map { it.mutedBrandKeys }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, c.settings.state.value.mutedBrandKeys)
    val mutedBranchIds: StateFlow<Set<String>> = c.settings.state.map { it.mutedBranchIds }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, c.settings.state.value.mutedBranchIds)

    /** Alerts are resting until then (core/AlertPause.kt); null = on. */
    /** Whether the map draws alert radius circles (설정 > 지도). */
    val showAlertRadius: StateFlow<Boolean> = c.settings.state.map { it.showAlertRadius }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, c.settings.state.value.showAlertRadius)

    val alertsPausedUntil: StateFlow<Long?> = c.settings.state.map { it.alertsPausedUntil }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, c.settings.state.value.alertsPausedUntil)

    private val _perms = MutableStateFlow(Perms())
    val perms: StateFlow<Perms> = _perms.asStateFlow()
    private val _sync = MutableStateFlow<SyncResult?>(null)
    val sync: StateFlow<SyncResult?> = _sync.asStateFlow()
    private val _focus = MutableStateFlow<MapFocus?>(null)
    val focus: StateFlow<MapFocus?> = _focus.asStateFlow()
    private val _selected = MutableStateFlow<String?>(null)
    val selected: StateFlow<String?> = _selected.asStateFlow()

    /** The map follows the user until a hand moves it, a pin or row is focused, or a route opens. */
    private val _following = MutableStateFlow(true)
    val following: StateFlow<Boolean> = _following.asStateFlow()
    /** Where the map's camera last came to rest, and its zoom. */
    private val _camera = MutableStateFlow<Pair<Coords, Int>?>(null)
    val camera: StateFlow<Pair<Coords, Int>?> = _camera.asStateFlow()

    /**
     * Gifticon branches the map looked up around [mapSearchAt] (by id `b|brand|kakaoId`), apart from the alert plan,
     * which only covers the user's surroundings. Uses the same 6-hour branch cache.
     */
    private val _mapBranches = MutableStateFlow<Map<String, Branch>>(emptyMap())
    val mapBranches: StateFlow<Map<String, Branch>> = _mapBranches.asStateFlow()
    private val _mapSearchAt = MutableStateFlow<Coords?>(null)
    val mapSearchAt: StateFlow<Coords?> = _mapSearchAt.asStateFlow()
    private var mapSearch: Job? = null

    /** Nearest first; ended places last, as used or expired gifticons are. */
    val places: StateFlow<List<Place>> = combine(c.repo.places, here) { list, at ->
        homePlaceOrder(list, at, System.currentTimeMillis())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Urgent first, then by expiry; used or expired coupons last. */
    val coupons: StateFlow<List<CouponItem>> = combine(c.repo.coupons, window, here) { list, win, at ->
        val now = System.currentTimeMillis()
        list.map { cp ->
            val key = brandKey(cp.brand)
            val nearest = if (win == null || at == null) null else win.branches.values.filter { it.brandKey == key }
                .map { it.name to distanceMeters(at, Coords(it.latitude, it.longitude)) }.minByOrNull { it.second }
            CouponItem(cp, isActive(cp, now), isUrgent(cp, now), nearest)
        }.sortedWith(compareBy<CouponItem>({ !it.active }, { !it.urgent }, { it.coupon.expiresAt ?: "9999" }))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _openBundle = MutableStateFlow<String?>(null)
    val openBundle: StateFlow<String?> = _openBundle.asStateFlow()
    private val _routePicker = MutableStateFlow<RoutePlaceRequest?>(null)
    val routePicker: StateFlow<RoutePlaceRequest?> = _routePicker.asStateFlow()
    private var firstLocationRequest: Job? = null

    /** Routes solved recently: position updates away from a bundle do not solve it again. */
    private val routeMemo = RouteMemo(32)

    /** Members of each bundle at the last update, to carry UI state over when a bundle's id changes. */
    private var lastMembers: Map<String, Set<String>> = emptyMap()

    /** Bundles whose "쿠폰 쓸 곳 포함" switch is on, and the branches found for them (null = the fetch failed). */
    private val _withCoupons = MutableStateFlow<Set<String>>(emptySet())
    val withCoupons: StateFlow<Set<String>> = _withCoupons.asStateFlow()
    private val _routeSelection = MutableStateFlow<RouteSelection?>(null)
    private val _brandsLeft = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    private val routeOptions = combine(_withCoupons, _routeSelection, c.repo.coupons, here, _openBundle, _brandsLeft) { values ->
        @Suppress("UNCHECKED_CAST") val on = values[0] as Set<String>
        val selection = values[1] as RouteSelection?
        @Suppress("UNCHECKED_CAST") val coupons = values[2] as List<Coupon>
        val open = values[4] as String?
        @Suppress("UNCHECKED_CAST") val left = values[5] as Map<String, Set<String>>
        RouteOptions(on, selection, brandGroups(coupons, System.currentTimeMillis()), open, left)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, RouteOptions(emptySet(), null, emptyList(), null, emptyMap()))
    private val couponStops = MutableStateFlow<Map<CourseCouponKey, CouponFetch>>(emptyMap())

    /** Start from the user only when they are in the neighborhood (within 1km of a member). */
    val bundles: StateFlow<List<BundleItem>> = combine(c.repo.places, here, c.regionNames.names, routeOptions, couponStops) { list, at, _, options, found ->
        val now = System.currentTimeMillis()
        bundles(list, now, at).map { b ->
            val selection = options.selection?.takeIf { it.bundleId == b.id }
            val requested = selection?.let { selectedRoutePlaces(list, it.placeIds, now) }
            val unavailable = requested != null && requested.size < MIN_ROUTE_PLACES
            val places = requested ?: b.places
            val availableIds = places.map { it.id }.toSet()
            val orderedIds = selection?.orderedPlaceIds.orEmpty().filter { it in availableIds }.distinct()
            val orderedStops = orderedIds.map { id -> places.indexOfFirst { it.id == id } }
            val edited = places.map { it.id }.toSet() != b.places.map { it.id }.toSet()
            val start = walkingRouteStart(places, at)
            val brands = options.brandsFor(b.id)
            val withCoupons = b.id in options.withCoupons && brands.isNotEmpty()
            val key = CourseCouponKey(b.id, places.map { Coords(it.latitude, it.longitude) }, brands, edited)
            val fetched = if (withCoupons) found[key] else null
            val coupons = fetched?.stops.orEmpty()
            val stops: List<Stop> = stopsOf(places.map { Coords(it.latitude, it.longitude) }) +
                coupons.map { cs -> cs.branches.map { Coords(it.latitude, it.longitude) } }
            // Home cards are candidates. Solve only after the user confirms their places.
            val ready = options.openBundleId == b.id && selection != null && !unavailable
            val route = if (ready) routeMemo.routeOrdered(stops, start, orderedStops) else RouteResult(emptyList(), emptyList(), 0.0)
            BundleItem(
                b, c.regionNames.cached(b.center) ?: fallbackBundleName(b), coupons, route, start, walkMinutes(route.meters),
                couponsFailed = (fetched?.failed ?: 0) > 0, routePlaces = places, edited = edited,
                selectionUnavailable = unavailable, couponsLoading = withCoupons && fetched == null,
                selection = selection, routeReady = ready, orderedPlaceIds = orderedIds,
                brandChoices = routeBrandChoices(options.groups, options.left[b.id].orEmpty()),
            )
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Ignore an older calculation while a newly confirmed selection is being solved.
    private val currentCourse = combine(_openBundle, _routeSelection, bundles) { id, selection, items ->
        items.firstOrNull { it.bundle.id == id && it.selection == selection && selection != null }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val openCourse: StateFlow<BundleItem?> = currentCourse.map { it?.takeIf { course -> course.routeReady } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Street paths of opened bundles by [BundleItem.walkKey]; a bundle without one is drawn straight. */
    private val _walks = MutableStateFlow<Map<String, WalkPath>>(emptyMap())
    val walks: StateFlow<Map<String, WalkPath>> = _walks.asStateFlow()
    /** Being asked right now. A failed walk is forgotten: asked again when the bundle is reopened or its route changes. */
    private val walksAsking = HashSet<String>()

    /** Cells already looked up this session, so a failing lookup is not retried on every position update. */
    private val namesTried = HashSet<String>()

    /** Neighborhood name of where the user is, once looked up (cached per ~1km cell, region-names.json). */
    val hereName: StateFlow<String?> = combine(here, c.regionNames.names) { at, _ -> at?.let { c.regionNames.cached(it) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Latest confirmed registration request count, refresh excluded; never a claim of OS liveness. */
    val watching: StateFlow<Int> = combine(registration, perms) { r, p ->
        if (!p.net || !p.fg || !p.bg || r.latest?.confirmed != true) 0 else r.latest.window.byGroup.values.sum()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Nearby places like the saved ones, for the places tab (empty until there are enough saves). */
    private val _suggestions = MutableStateFlow<List<Suggestion>>(emptyList())
    val suggestions: StateFlow<List<Suggestion>> = _suggestions.asStateFlow()
    @Volatile private var tastePool: TastePool? = null

    init {
        refreshPerms()
        // While following, the map keeps the user in view and searches again after moving 1.5km.
        viewModelScope.launch {
            // The camera follows the dot, gliding over the time to the next fix instead of jumping every 25m.
            combine(dot, _following) { at, on -> at.takeIf { on } }.filterNotNull().collect { at ->
                _focus.value = MapFocus(at, System.nanoTime(), zoom = null, keepZoom = holdZoom, animMs = ME_GLIDE_MS)
                if (needsMapSearch(_mapSearchAt.value, at)) searchMap(at)
            }
        }
        // A gifticon added, used or deleted changes which brands the map shows: search the same spot again.
        viewModelScope.launch {
            c.repo.coupons.map { list -> list.filter { isActive(it, System.currentTimeMillis()) }.map { brandKey(it.brand) }.toSet() }
                .distinctUntilChanged().collect { _mapSearchAt.value?.let(::searchMap) }
        }
        // Saved data or the first position changes what the window registers.
        viewModelScope.launch {
            combine(c.repo.places, c.repo.coupons, here.map { it != null }, perms.map { Triple(it.fg, it.bg, it.net) },
                c.settings.state.map { it.mutedPlaceIds to it.mutedBrandKeys }) { pl, cp, known, access, muted ->
                listOf(pl.map(::placeRegionKey), cp.filter { it.usedAt == null }.map { it.id }, known, access, muted)
            }.distinctUntilChanged().collect { if (_perms.value.fg) resync() }
        }
        // Suggestions: asked again when the user enters another ~1km cell or the saved names change.
        viewModelScope.launch { watchSuggestions() }
        viewModelScope.launch { c.tasteDislikes.state.drop(1).collectLatest { repickSuggestions() } }
        // A bundle's id changes when places come and go: keep its card open and its coupon switch on.
        viewModelScope.launch {
            bundles.collect { items -> follow(items.map { it.bundle }) }
        }
        // If saved places disappear during a course, ask again instead of adding unchosen places.
        viewModelScope.launch {
            currentCourse.collect { item ->
                if (item?.selectionUnavailable == true) {
                    chooseRoutePlaces(item.bundle.id)
                    _openBundle.value = null
                    _routeSelection.value = null
                }
            }
        }
        // Only the open course needs branches. Selection changes cancel obsolete requests; a cached
        // answer is tied to its places and usable brands, so it cannot leak into another course.
        viewModelScope.launch(Dispatchers.IO) {
            combine(openCourse, routeOptions) { item, options ->
                if (item == null || item.selection != options.selection || item.bundle.id !in options.withCoupons || options.brandsFor(item.bundle.id).isEmpty()) null
                else CourseCouponRequest(
                    CourseCouponKey(item.bundle.id, item.routePlaces.map { Coords(it.latitude, it.longitude) }, options.brandsFor(item.bundle.id), item.edited),
                    item.routePlaces,
                )
            }.distinctUntilChangedBy { it?.key }.collectLatest { request ->
                if (request == null) return@collectLatest
                val now = System.currentTimeMillis()
                val found = if (request.key.edited) {
                    routeCouponStops(request.places, request.key.brands) { brand, at ->
                        nearbyBranches(brand, at, c.kakao, c.branchCache, now).branches
                    }
                } else {
                    val center = Bundle(request.key.bundleId, request.places).center
                    nearbyCouponStops(request.places, center, request.key.brands) { brand ->
                        nearbyBranches(brand, center, c.kakao, c.branchCache, now).branches
                    }
                }
                couponStops.value = (couponStops.value + (request.key to found)).entries.toList().takeLast(32)
                    .associate { it.key to it.value }
            }
        }
        // The open bundle's walk along the streets: asked once per stop order and start (snapped to ~100m).
        viewModelScope.launch {
            openCourse
                .distinctUntilChanged { a, b -> a?.walkKey == b?.walkKey }
                .collect { item ->
                    if (item == null) return@collect
                    val key = item.walkKey
                    val line = item.line
                    if (line.size < 2 || key in _walks.value || !walksAsking.add(key)) return@collect
                    launch {
                        runCatching { walkPath(c.walk, line) }
                            .onSuccess { w -> _walks.value = _walks.value + (key to w) }
                            .onFailure { Log.w("SnapSpot", "walking route failed", it) }
                        walksAsking.remove(key)
                    }
                }
        }
        // Name bundles the first time they show up (the alert path only reads this cache).
        viewModelScope.launch {
            bundles.collect { items ->
                for (i in items) {
                    if (c.regionNames.cached(i.bundle.center) != null || !namesTried.add(cellOf(i.bundle.center).key)) continue
                    c.regionNames.resolve(i.bundle.center) { c.kakao.regionName(it) }
                }
            }
        }
        // Name the cell the user is in, once per cell per session (the home headline says "지금 성수동이에요").
        viewModelScope.launch {
            here.filterNotNull().distinctUntilChangedBy { cellOf(it).key }.collect { at ->
                if (c.regionNames.cached(at) == null && namesTried.add(cellOf(at).key)) c.regionNames.resolve(at) { c.kakao.regionName(it) }
            }
        }
    }

    @OptIn(FlowPreview::class)
    private suspend fun watchSuggestions() {
        if (BuildConfig.KAKAO_REST_KEY.isEmpty()) return
        combine(here.filterNotNull(), c.repo.places) { at, list -> at to list }
            .distinctUntilChanged { a, b -> cellOf(a.first).key == cellOf(b.first).key && a.second.map { it.id to it.category } == b.second.map { it.id to it.category } }
            .debounce(1_000)
            .collectLatest { (at, list) ->
                if (list.size < MIN_TASTE_SAVES) {
                    // Also forgets the last answer, or taking a dislike back would bring its places back.
                    tastePool = null
                    _suggestions.value = emptyList()
                    return@collectLatest
                }
                // Offline or a failed call: try again a few times, until the user moves or the saves change.
                repeat(SUGGEST_TRIES) { attempt ->
                    try {
                        val t0 = System.currentTimeMillis()
                        val saves = tasteSaves(c.tasteCategories.saves(list) { kakaoPathOf(it, c.kakao) })
                        if (saves.size < MIN_TASTE_SAVES) {
                            // Franchise saves are not taste (core/TasteGroups.kt).
                            tastePool = null
                            _suggestions.value = emptyList()
                            return@collectLatest
                        }
                        val pool = TastePool(at, saves, tasteCandidates(at, saves, c.kakao))
                        tastePool = pool
                        _suggestions.value = pickFrom(pool)
                        cacheSuggestions(_suggestions.value, at)
                        Log.i("SnapSpot", "taste: ${_suggestions.value.size} suggestions for cell ${cellOf(at).key}, ${list.size} saves, ${System.currentTimeMillis() - t0}ms")
                        return@collectLatest
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("SnapSpot", "taste suggestions failed (try ${attempt + 1})", e)
                        // The old list was for where the user was before; distances would be wrong.
                        tastePool = null
                        _suggestions.value = emptyList()
                    }
                    delay(SUGGEST_RETRY_MS)
                }
            }
    }

    /** For the 동네 widget, which shows the last suggestions without asking Kakao itself. Written on the IO dispatcher. */
    private fun cacheSuggestions(list: List<Suggestion>, at: Coords) {
        if (list.isNotEmpty()) viewModelScope.launch {
            c.suggestionCache.save(list, at)
            // Redraw the 동네 widget's 근처에 이런 곳 with the new list.
            runCatching { NearbyWidget().updateAll(getApplication<Application>()) }
        }
    }

    private suspend fun pickFrom(pool: TastePool): List<Suggestion> =
        pickSuggestions(pool.at, pool.saves, pool.candidates, dislikes = activeDislikes(c.tasteDislikes.all(), pool.saves, System.currentTimeMillis()))

    /**
     * "별로예요": remembered on the phone, and the list picked again from the same Kakao answer, so the
     * next place of that taste takes its slot at once. The place and its kind are pushed down, not banned.
     */
    fun dislikeSuggestion(s: Suggestion) = viewModelScope.launch {
        if (tastePool == null) _suggestions.value = _suggestions.value.filter { it.kakaoId != s.kakaoId }
        c.tasteDislikes.add(s, System.currentTimeMillis())
    }

    /** A dislike was added, or taken back in the settings: pick again from the last Kakao answer. */
    private suspend fun repickSuggestions() {
        val pool = tastePool ?: return
        _suggestions.value = pickFrom(pool)
        cacheSuggestions(_suggestions.value, pool.at)
        Log.i("SnapSpot", "taste: picked again after a dislike change, now ${_suggestions.value.map { it.category }}")
    }

    /** Saves a suggestion as a place; it leaves the suggestions until they are asked again. */
    fun saveSuggestion(s: Suggestion) = viewModelScope.launch {
        val now = System.currentTimeMillis()
        _suggestions.value = _suggestions.value.filter { it.kakaoId != s.kakaoId }
        val place = placeFromSuggestion(s, "p_${now.toString(36)}", now)
        c.tasteCategories.put(place.id, s.path)
        c.repo.upsertPlace(place)
    }

    fun closeRoute() {
        _openBundle.value = null
        _routeSelection.value = null
        _routePicker.value = null
    }

    fun chooseRoutePlaces(bundleId: String) {
        val source = bundles.value.firstOrNull { it.bundle.id == bundleId }?.bundle ?: return
        val selection = _routeSelection.value?.takeIf { it.bundleId == bundleId }
        val initial = selection?.placeIds ?: source.places.map { it.id }.toSet()
        _routePicker.value = RoutePlaceRequest(bundleId, initial, selection?.orderedPlaceIds.orEmpty(), selection?.mealFits.orEmpty())
        // A fresh install or GPS-only device may not have a cached/balanced position yet.
        if (here.value == null && _perms.value.fg && firstLocationRequest?.isActive != true) {
            firstLocationRequest = viewModelScope.launch { c.location.current() }
        }
    }

    fun dismissRoutePlacePicker() {
        _routePicker.value = null
    }

    /** Editing affects this course only; the source bundle still drives neighborhood alerts. */
    fun applyRoutePlaces(ids: List<String>, mealFits: List<MealFit> = emptyList(), giftsOff: Set<String>? = null): Boolean {
        val request = _routePicker.value ?: return false
        val source = bundles.value.firstOrNull { it.bundle.id == request.bundleId }?.bundle ?: return false
        val places = selectedRoutePlaces(c.repo.places.value, ids.toSet(), System.currentTimeMillis())
        if (places.size < MIN_ROUTE_PLACES) return false
        val selected = places.map { it.id }.toSet()
        val order = ids.distinct().filter { it in selected }
        _routeSelection.value = RouteSelection(source.id, selected, order, mealFits.filter { it.placeId in selected })
        // The gifticon brands the picker left out of this course, like the chips under its switch.
        giftsOff?.let { _brandsLeft.value = _brandsLeft.value + (source.id to it) }
        _following.value = false
        _selected.value = null
        _openBundle.value = source.id
        _routePicker.value = null
        return true
    }

    /** From a bundle notification: open the bundle the place is in, or just the place if the bundle is gone. */
    fun openBundleFor(placeId: String) {
        val item = bundles.value.firstOrNull { b -> b.bundle.places.any { it.id == placeId } }
        if (item == null) focusOn(placeId) else if (_openBundle.value != item.bundle.id) chooseRoutePlaces(item.bundle.id)
    }

    /**
     * Opens a received course for confirming, its places in the sender's order. The places were just saved, so the
     * neighborhood they belong to may take a moment; false when they are too few or too far apart to make one.
     */
    suspend fun openSharedCourse(ids: List<String>): Boolean {
        val group = receivedNeighborhood(c.repo.places.value, ids, System.currentTimeMillis()) ?: return false
        val item = withTimeoutOrNull(3_000) {
            bundles.mapNotNull { list -> list.firstOrNull { b -> b.bundle.places.map { it.id }.containsAll(group) } }.first()
        } ?: return false
        closeRoute()
        _routePicker.value = RoutePlaceRequest(item.bundle.id, ids.toSet(), ids)
        return true
    }

    private fun follow(now: List<Bundle>) {
        val members = now.associate { b -> b.id to b.places.map { it.id }.toSet() }
        val moved = followBundles(lastMembers, now)
        fun next(id: String) = if (members[id] != null && members[id] == lastMembers[id]) id else moved[id]
        _openBundle.value?.let { id ->
            if (members[id] != lastMembers[id]) {
                val next = next(id)
                _openBundle.value = next
                _routeSelection.value = _routeSelection.value?.let { selection -> next?.let { selection.copy(bundleId = it) } }
            }
        }
        _routePicker.value?.let { request ->
            if (members[request.bundleId] != lastMembers[request.bundleId]) {
                _routePicker.value = next(request.bundleId)?.let { request.copy(bundleId = it) }
            }
        }
        val on = _withCoupons.value
        val keep = on.mapNotNull { next(it) }.toSet()
        if (keep != on) _withCoupons.value = keep
        val left = _brandsLeft.value
        val keptLeft = left.mapNotNull { (id, keys) -> next(id)?.let { it to keys } }.toMap()
        if (keptLeft != left) _brandsLeft.value = keptLeft
        lastMembers = members
    }

    /** Shows the alert of this bundle's first stop, as if entering it (does not use up the real alert). */
    fun previewBundle(id: String) = viewModelScope.launch {
        val b = bundles.value.firstOrNull { it.bundle.id == id } ?: return@launch
        // The course's first place in walking order, as the course shows it; the course card's first one before that.
        val first = (b.route.order.firstOrNull { it < b.routePlaces.size }?.let { b.routePlaces[it] } ?: b.routePlaces.firstOrNull())?.id ?: return@launch
        c.alerts.onPlaceEnter(first, force = true)
    }

    /** The open course's branch request follows this switch and its selected places. */
    fun toggleCoupons(bundleId: String) {
        val on = bundleId !in _withCoupons.value
        _withCoupons.value = if (on) _withCoupons.value + bundleId else _withCoupons.value - bundleId
    }

    /** Leaves a brand out of this course's coupon stops, or puts it back; the course re-plans on its own. */
    fun toggleCourseBrand(bundleId: String, brandKey: String) {
        val all = _brandsLeft.value
        _brandsLeft.value = all + (bundleId to toggleCourseBrand(all[bundleId].orEmpty(), brandKey))
    }

    fun refreshPerms() {
        val ctx: Context = getApplication()
        val lm = ctx.getSystemService(LocationManager::class.java)
        val net = runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(true)
        _perms.value = Perms(notificationsAllowed(ctx), hasFineLocation(ctx), hasBackgroundLocation(ctx), net)
        if (_perms.value.fg) c.location.start()
    }

    fun onResume() {
        refreshPerms()
        viewModelScope.launch {
            c.repo.reload()
            // A background failure can occur without a permission change while the app is away.
            if (_perms.value.fg && c.registration.state.value.latest?.phase in setOf(
                    RegistrationPhase.FAILED, RegistrationPhase.CANCELLED, RegistrationPhase.INVALIDATED)) resync()
            // Held alerts whose recheck chain broke (failure, process death) get picked up again.
            if (c.pending.all().isNotEmpty()) RecheckWorker.schedule(getApplication(), ExistingWorkPolicy.KEEP)
        }
    }

    /** Out of sight, geofences take over; continuous updates would only drain the battery. */
    fun onStop() {
        c.location.stop()
    }

    fun resync() {
        viewModelScope.launch { _sync.value = c.geofenceSync.sync(here.value) }
    }

    fun focusOn(id: String) {
        _selected.value = id
        _following.value = false
        val p = c.repo.places.value.firstOrNull { it.id == id }
        val b = window.value?.branches?.get(id)?.let { Coords(it.latitude, it.longitude) }
            ?: _mapBranches.value[id]?.let { Coords(it.latitude, it.longitude) }
        val at = p?.let { Coords(it.latitude, it.longitude) } ?: b ?: return
        _focus.value = MapFocus(at, System.nanoTime())
    }

    /** True the first time a brand's branches are spread out on the map, to explain the second tap once. */
    fun takeSpreadHint(): Boolean {
        if (c.settings.state.value.spreadHintSeen) return false
        viewModelScope.launch { c.settings.update { it.copy(spreadHintSeen = true) } }
        return true
    }

    /** A brand's branches are spread out: following moves the map without zooming back in. */
    @Volatile private var holdZoom = false

    fun holdZoom(on: Boolean) {
        holdZoom = on
    }

    /** The map applied this focus; dropping it keeps a map made again later (back from a gifticon) where it was. */
    fun focusDone(seq: Long) {
        _focus.update { if (it?.seq == seq) null else it }
    }

    fun focusHere() {
        holdZoom = false
        _selected.value = null
        _following.value = true
        here.value?.let { _focus.value = MapFocus(it, System.nanoTime(), 15) }
    }

    fun onCameraRest(at: Coords, zoom: Int, byHand: Boolean) {
        _camera.value = at to zoom
        if (byHand) _following.value = false
    }

    /** Looks up the branches of every brand with a usable gifticon around `at`, for the map. */
    fun searchMap(at: Coords) {
        _mapSearchAt.value = at
        mapSearch?.cancel()
        mapSearch = viewModelScope.launch {
            val now = System.currentTimeMillis()
            val found = HashMap<String, Branch>()
            for (cp in c.repo.coupons.value.filter { isActive(it, now) }.distinctBy { brandKey(it.brand) }) {
                val branches = try {
                    nearbyBranches(cp.brand, at, c.kakao, c.branchCache, now).branches
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
                branches.forEach { found[branchSpotId(brandKey(cp.brand), it.kakaoId)] = it }
            }
            _mapBranches.value = found
        }
    }

    fun deletePlace(p: Place) = viewModelScope.launch {
        c.repo.removePlace(p.id)
        // Drop the id so a deleted place does not linger in the muted set.
        if (p.id in c.settings.state.value.mutedPlaceIds) c.settings.setPlaceMuted(p.id, false)
    }
    fun setPlaceMuted(p: Place, muted: Boolean) = viewModelScope.launch { c.settings.setPlaceMuted(p.id, muted) }
    fun deleteCoupon(cp: Coupon) = viewModelScope.launch {
        c.repo.removeCoupon(cp.id)
        // Last gifticon of the brand gone: drop its mute entries so they do not linger.
        val key = brandKey(cp.brand)
        if (c.repo.coupons.value.none { brandKey(it.brand) == key }) {
            val s = c.settings.state.value
            if (key in s.mutedBrandKeys) c.settings.setBrandMuted(key, false)
            s.mutedBranchIds.filter { it.startsWith("b|$key|") }.forEach { c.settings.setBranchMuted(it, false) }
        }
    }
    fun setBrandMuted(brandKey: String, muted: Boolean) = viewModelScope.launch { c.settings.setBrandMuted(brandKey, muted) }
    fun setBranchMuted(regionId: String, muted: Boolean) = viewModelScope.launch {
        c.settings.setBranchMuted(regionId, muted, window.value?.branches?.get(regionId)?.name)
    }
    fun markUsed(cp: Coupon) = viewModelScope.launch { c.repo.updateCoupons(listOf(cp.id)) { it.copy(usedAt = System.currentTimeMillis()) } }
    fun testPlace(p: Place) = viewModelScope.launch { c.alerts.onPlaceEnter(p.id, force = true) }

    /** Shows the alert a branch would send, using the nearest registered branch of this brand. */
    fun testCoupon(cp: Coupon) = viewModelScope.launch {
        val key = brandKey(cp.brand)
        // The nearest registered branch, like the alert the user would get walking by.
        val at = here.value
        val id = window.value?.branches?.filter { it.key.startsWith("b|$key|") }
            ?.minByOrNull { (_, b) -> at?.let { distanceMeters(it, Coords(b.latitude, b.longitude)) } ?: 0.0 }?.key
            ?: "b|$key|test"
        c.alerts.onBranchEnter(id, force = true)
    }

    fun isRefresh(id: String) = id == REFRESH_ID
}
