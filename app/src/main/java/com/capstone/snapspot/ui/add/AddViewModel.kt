package com.capstone.snapspot.ui.add

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.capstone.snapspot.BuildConfig
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.Candidate
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.ShareRead
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.findDuplicateCoupon
import com.capstone.snapspot.core.findDuplicatePlace
import com.capstone.snapspot.core.model.Branch
import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Place
import com.capstone.snapspot.core.nearbyBranches
import com.capstone.snapspot.image.PreparedShot
import com.capstone.snapspot.image.Screenshots
import com.capstone.snapspot.location.geocodePlace
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

sealed interface SaveResult {
    data class Saved(val kind: String, val id: String) : SaveResult
    data class DuplicatePlace(val existing: Place) : SaveResult
    data class DuplicateCoupon(val existing: Coupon) : SaveResult
    data object NotReady : SaveResult
}

/** Received places were confirmed: how many were new, and all of them in the received order. */
data class ImportDone(val added: Int, val ids: List<String>, val course: Boolean)

/** Gemini + Kakao reads running at once; the rest wait their turn. */
private const val PARALLEL_READS = 2

/** Screenshots on their way to becoming saved places or coupons, confirmed one at a time. */
class AddViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as SnapSpotApp).container
    private val _batch = MutableStateFlow<Batch?>(null)
    val batch: StateFlow<Batch?> = _batch.asStateFlow()
    /** The screenshot on screen. */
    val draft: StateFlow<Draft?> = _batch.map { it?.current }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _importing = MutableStateFlow(false)
    /** Received places are being saved: the form waits. */
    val importing: StateFlow<Boolean> = _importing.asStateFlow()
    private val _saving = MutableStateFlow(false)
    /** The screenshot on screen is being saved: a second tap on the save button does nothing. */
    val saving: StateFlow<Boolean> = _saving.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    /** Shown once as a dialog, then cleared. */
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Reads for the current batch; cancelled when it is replaced or closed. */
    private var reads: Job? = null

    val here get() = c.location.here
    val places get() = c.repo.places

    private val kakaoOrNull get() = c.kakao.takeIf { BuildConfig.KAKAO_REST_KEY.isNotEmpty() }

    fun hasGeminiKey() = BuildConfig.GEMINI_API_KEY.isNotEmpty()

    fun clearError() {
        _error.value = null
    }

    /** Edits the screenshot on screen. */
    fun update(f: (Draft) -> Draft) = _batch.update { b -> b?.updateAt(b.index, f) }

    fun cancel() {
        reads?.cancel()
        reads = null
        prepared = emptyList()
        readJobs = emptyList()
        _batch.value = null
    }

    private suspend fun doLocate(name: String, address: String, category: String) =
        locate(name, address, category, kakaoOrNull) { n, a -> geocodePlace(getApplication(), n, a) }

    /** Branches of `brand` around the user, nearest first; null when the position is unknown. */
    private suspend fun previewBranches(brand: String): List<Branch>? {
        val at = c.location.current() ?: return null
        val api = kakaoOrNull ?: return emptyList()
        if (brand.isBlank()) return null
        return try {
            nearbyBranches(brand, at, api, c.branchCache, System.currentTimeMillis()).branches
                .sortedBy { distanceMeters(at, Coords(it.latitude, it.longitude)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Starts a new batch (replacing any open one) and reads every screenshot in the background,
     * a few at a time and in order, so the next one is usually ready when its turn comes.
     * Returns how many were left out over [MAX_BATCH].
     */
    fun start(uris: List<Uri>): Int {
        cancel()
        val taken = uris.take(MAX_BATCH)
        if (taken.isEmpty()) return 0
        // Shared screenshots read in the background already: their drafts come ready, with no second read.
        val ready = taken.map { c.quickDrafts.remove(it.toString()) }
        val batch = Batch(
            taken.mapIndexed { i, uri -> ready[i] ?: Draft(stage = Stage.READING, kind = "place", imageUri = uri.toString()) },
            id = System.nanoTime(),
        )
        _batch.value = batch
        val permits = Semaphore(PARALLEL_READS)
        reads = viewModelScope.launch {
            // Copy every image first: a shared image's read permission ends when the sender lets go.
            val shots = taken.map { uri -> async { runCatching { Screenshots.prepare(getApplication(), uri) } } }
            prepared = shots
            readJobs = shots.mapIndexed { i, shot ->
                launch { if (ready[i] == null) permits.withPermit { read(batch, i, shot.await()) } }
            }
        }
        return uris.size - taken.size
    }

    /** Opens the form for a place picked from the name search; there is no photo to read. */
    fun startFrom(c: Candidate) {
        cancel()
        _batch.value = Batch(listOf(draftOf(c)), id = System.nanoTime())
    }

    /** Opens the form on a saved place, to change it. */
    fun startEdit(p: Place) {
        cancel()
        _batch.value = Batch(listOf(draftForEdit(p)), id = System.nanoTime())
    }

    /** Opens the places of a tapped link for confirming. */
    fun startShared(share: ShareRead) {
        cancel()
        val draft = Draft(stage = Stage.READY, kind = "place", imageUri = "").withShare(share, c.repo.places.value)
        _batch.value = Batch(listOf(draft), id = System.nanoTime())
    }

    fun toggleShared(i: Int) {
        if (!_importing.value) update { d -> d.copy(shared = d.shared?.toggle(i)) }
    }

    /**
     * Saves the picked received places and moves on. The photo of the code is not kept. Null when an import is
     * already running: a second tap must not plan against the same saved places. Runs in the view model's scope, so
     * closing the screen half way does not save half of them.
     */
    suspend fun saveShared(): ImportDone? {
        val b = _batch.value ?: return null
        val d = b.current ?: return null
        val import = d.shared ?: return null
        if (!_importing.compareAndSet(expect = false, update = true)) return null
        return viewModelScope.async {
            try {
                val plan = planImport(import, c.repo.places.value, System.currentTimeMillis())
                plan.add.forEach { c.repo.upsertPlace(it) }
                _batch.update { it?.afterImport(b.id, b.index, plan.add.size) }
                if (d.hasPhoto) withContext(Dispatchers.IO) { Screenshots.discard(getApplication(), d.imageUri) }
                ImportDone(plan.add.size, plan.ids, import.course)
            } finally {
                _importing.value = false
            }
        }.await()
    }

    /** Copies of the current batch's screenshots, and the read of each, by position. */
    private var prepared: List<Deferred<Result<PreparedShot>>> = emptyList()
    private var readJobs: List<Job> = emptyList()

    /**
     * Stops reading the screenshot on screen and opens its form as it is, to be typed in.
     * Offered when a read takes long; the copied screenshot is still kept with it.
     */
    fun typeInstead() {
        val b = _batch.value ?: return
        val i = b.index
        readJobs.getOrNull(i)?.cancel()
        updateAt(b, i) { if (it.stage == Stage.READY) it else it.copy(stage = Stage.READY) }
        val shot = prepared.getOrNull(i) ?: return
        viewModelScope.launch {
            shot.await().getOrNull()?.let { s -> updateAt(b, i) { it.copy(imageUri = s.fileUri) } }
        }
    }

    /** Updates screenshot `i`, but only while `batch` is still the open one. */
    private fun updateAt(batch: Batch, i: Int, f: (Draft) -> Draft) =
        _batch.update { b -> if (b?.id == batch.id) b.updateAt(i, f) else b }

    private suspend fun read(batch: Batch, i: Int, prepared: Result<PreparedShot>) {
        try {
            val shot = prepared.getOrThrow()
            // Keep the durable copy even if reading fails: the camera original is already gone.
            updateAt(batch, i) { it.copy(imageUri = shot.fileUri) }
            val outcome = c.reader.read(shot)
            Log.i("SnapSpot", "screenshot read: route=${outcome.route} masked=${outcome.masked}")
            outcome.share?.let { share ->
                updateAt(batch, i) { it.withShare(share, c.repo.places.value) }
                return
            }
            val ex = outcome.extracted
            updateAt(batch, i) { it.filledFrom(ex, outcome.barcode).copy(stage = Stage.LOCATING, imageUri = shot.fileUri, maskedUri = outcome.maskedUri, route = outcome.route) }
            if (ex.kind == "coupon") {
                val branches = previewBranches(ex.brand)
                updateAt(batch, i) { it.copy(branches = branches, stage = Stage.READY) }
                return
            }
            val located = if (ex.isPlace) doLocate(ex.name, ex.address, ex.category) else Located(null, null, emptyList())
            updateAt(batch, i) {
                it.copy(coords = located.coords, matched = located.matched, candidates = located.candidates, stage = Stage.READY)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive() // stopped on purpose: no error to show
            Log.w("SnapSpot", "screenshot read failed", e)
            updateAt(batch, i) { it.copy(stage = Stage.READY, readError = "사진을 읽지 못했어요\n${readErrorMessage(e)}") }
        }
    }

    fun clearReadError() = update { it.copy(readError = null) }

    /** Switching a draft between place and coupon (Gemini can guess wrong). */
    fun setKind(kind: String) {
        val d = draft.value ?: return
        if (d.kind == kind) return
        viewModelScope.launch {
            if (kind == "coupon") {
                val brand = d.brand.ifBlank { d.name }
                update { it.copy(kind = kind, brand = brand, branches = null) }
                val branches = previewBranches(brand)
                update { it.copy(branches = branches) }
            } else {
                update { it.copy(kind = kind) }
                if (d.coords == null) {
                    val l = doLocate(d.name, d.address, d.category)
                    update { it.copy(coords = l.coords, matched = l.matched, candidates = l.candidates) }
                }
            }
        }
    }

    fun regeocode() {
        val d = draft.value ?: return
        viewModelScope.launch {
            _busy.value = true
            val l = doLocate(d.name, d.address, d.category)
            update { it.copy(coords = l.coords, matched = l.matched, candidates = l.candidates) }
            _busy.value = false
            if (l.coords == null) _error.value = "위치를 못 찾았어요\n주소를 더 구체적으로 고치거나 \"지금 위치로\"를 눌러 주세요."
        }
    }

    fun refreshBranchPreview() {
        val d = draft.value ?: return
        viewModelScope.launch {
            _busy.value = true
            val branches = previewBranches(d.brand)
            update { it.copy(branches = branches) }
            _busy.value = false
        }
    }

    fun pickCandidate(cand: Candidate) = update {
        it.copy(
            name = if (cand.source == "keyword") cand.name else it.name,
            address = cand.address,
            coords = Coords(cand.latitude, cand.longitude),
            matched = cand,
        )
    }

    fun pinToHere() {
        viewModelScope.launch {
            val at = c.location.current() ?: return@launch
            update { it.copy(coords = at, matched = null) }
        }
    }

    /** Moves past the screenshot on screen without saving it. */
    fun skip() {
        if (!_importing.value) _batch.update { it?.next(null) }
    }

    /**
     * Saves the screenshot on screen and moves to the next one. A duplicate is returned instead of
     * saved unless `allowDuplicate` (coupons only). Geofences follow the saved data on their own.
     */
    suspend fun save(allowDuplicate: Boolean = false): SaveResult {
        if (!_saving.compareAndSet(expect = false, update = true)) return SaveResult.NotReady
        try {
            return saveNow(allowDuplicate)
        } finally {
            _saving.value = false
        }
    }

    private suspend fun saveNow(allowDuplicate: Boolean): SaveResult {
        val d = draft.value ?: return SaveResult.NotReady
        val now = System.currentTimeMillis()
        val result = if (d.kind == "coupon") {
            val coupon = buildCoupon(d, "c_${now.toString(36)}", now) ?: return SaveResult.NotReady
            if (!allowDuplicate) {
                findDuplicateCoupon(c.repo.coupons.value, coupon.brand, coupon.benefit, coupon.expiresAt, coupon.barcode)
                    ?.let { return SaveResult.DuplicateCoupon(it) }
            }
            c.repo.upsertCoupon(coupon)
            SaveResult.Saved("coupon", coupon.id)
        } else if (d.editing != null) {
            // Changing a saved place: it is not a duplicate of itself, and it keeps its id.
            val place = editedPlace(d, d.editing) ?: return SaveResult.NotReady
            editDuplicate(c.repo.places.value, place)?.let { return SaveResult.DuplicatePlace(it) }
            c.repo.replacePlace(place)
            SaveResult.Saved("place", place.id)
        } else {
            val place = buildPlace(d, "p_${now.toString(36)}", now) ?: return SaveResult.NotReady
            findDuplicatePlace(c.repo.places.value, place.name, place.kakaoId, Coords(place.latitude, place.longitude))
                ?.let { return SaveResult.DuplicatePlace(it) }
            c.repo.upsertPlace(place)
            SaveResult.Saved("place", place.id)
        }
        _batch.update { it?.next(result.kind) }
        return result
    }
}
