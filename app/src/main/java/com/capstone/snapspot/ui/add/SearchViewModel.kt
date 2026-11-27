package com.capstone.snapspot.ui.add

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.capstone.snapspot.BuildConfig
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.Candidate
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.findDuplicatePlace
import com.capstone.snapspot.core.model.Place
import com.capstone.snapspot.core.searchByName
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** The name search: nothing asked yet, asking, the answer (maybe empty), or why it failed. */
sealed interface SearchState {
    data object Idle : SearchState
    data object Loading : SearchState
    data class Found(val query: String, val results: List<Candidate>) : SearchState
    data class Failed(val message: String) : SearchState
}

/** Finds a place by its name on Kakao; the picked one goes to the add form to be confirmed. */
class SearchViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as SnapSpotApp).container
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()
    private val _state = MutableStateFlow<SearchState>(SearchState.Idle)
    val state: StateFlow<SearchState> = _state.asStateFlow()
    val here get() = c.location.here
    val places get() = c.repo.places
    private var search: Job? = null

    fun hasKakaoKey() = BuildConfig.KAKAO_REST_KEY.isNotEmpty()

    fun setQuery(q: String) {
        _query.value = q
    }

    /** Back to an empty screen, for the next time it is opened from the home screen. */
    fun reset() {
        search?.cancel()
        _query.value = ""
        _state.value = SearchState.Idle
    }

    /** Asks Kakao for the typed name; a newer search replaces one still running. */
    fun submit() {
        val q = _query.value.trim()
        if (q.isEmpty()) return
        search?.cancel()
        _state.value = SearchState.Loading
        search = viewModelScope.launch {
            _state.value = try {
                SearchState.Found(q, searchByName(q, c.kakao, here.value))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SnapSpot", "name search failed", e)
                SearchState.Failed(searchErrorMessage(e))
            }
        }
    }
}

/** The saved place this result would duplicate, if any (the same check saving makes). */
fun savedAs(c: Candidate, places: List<Place>): Place? = findDuplicatePlace(places, c.name, c.kakaoId, Coords(c.latitude, c.longitude))
