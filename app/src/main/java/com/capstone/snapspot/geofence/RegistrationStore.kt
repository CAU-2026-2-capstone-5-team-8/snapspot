package com.capstone.snapspot.geofence

import com.capstone.snapspot.data.WindowState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

enum class RegistrationPhase { PLANNED, REMOVING, REMOVED, ADDING, REGISTERED, FAILED, CANCELLED, INVALIDATED }
enum class RequestOutcome { NOT_REQUESTED, REQUESTED, SUCCEEDED, FAILED }

@Serializable
data class RegistrationAttempt(
    val id: String,
    val reason: String,
    val retry: Int,
    val plannedAt: Long,
    val regionIds: List<String>,
    val window: WindowState,
    val phase: RegistrationPhase = RegistrationPhase.PLANNED,
    val removal: RequestOutcome = RequestOutcome.NOT_REQUESTED,
    val addition: RequestOutcome = RequestOutcome.NOT_REQUESTED,
    val addCompletedAt: Long? = null,
    val finishedAt: Long? = null,
    val error: String? = null,
    val retryable: Boolean = false,
) {
    val confirmed: Boolean get() = phase == RegistrationPhase.REGISTERED
}

@Serializable
data class RegistrationState(val latest: RegistrationAttempt? = null, val previous: RegistrationAttempt? = null, val bootCount: Int? = null)

/** Separate operational state: does not change the team's Repository/Models data contract. */
class RegistrationStore(dir: File, private val bootCount: Int? = null) {
    private val directory = dir
    private val file = File(dir, "registration.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutable = MutableStateFlow(read())
    val state = mutable.asStateFlow()
    private fun read(): RegistrationState = try {
        val saved = if (file.exists()) json.decodeFromString<RegistrationState>(file.readText()) else RegistrationState()
        if (bootCount != null && saved.bootCount != bootCount) saved.copy(latest = saved.latest?.copy(
            phase = RegistrationPhase.INVALIDATED, error = "boot")) else saved
    } catch (_: Exception) { RegistrationState() }

    /** Publish before a destructive/requesting operation. A process death leaves an explicit unknown stage. */
    @Synchronized
    fun save(value: RegistrationState, guardAttemptId: String? = null) {
        val current = state.value.latest
        if (guardAttemptId != null && current?.id == guardAttemptId && current.phase == RegistrationPhase.INVALIDATED &&
            value.latest?.phase !in setOf(RegistrationPhase.FAILED, RegistrationPhase.CANCELLED)) {
            // An OS error received during add must not be overwritten by its delayed success callback.
            throw RegistrationFailure(current.error ?: "geofence_error", true)
        }
        check(directory.isDirectory || directory.mkdirs())
        val tmp = File(directory, "registration.json.tmp")
        val stamped = value.copy(bootCount = bootCount)
        tmp.writeText(json.encodeToString(stamped))
        // Replaces the old file in one step on Android and on the desktop JVM alike (File.renameTo will not
        // overwrite on Windows), so a crash leaves either the old state or the new one, never neither.
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        mutable.value = stamped
    }

    @Synchronized
    fun invalidate(reason: String) {
        val s = state.value
        val latest = s.latest ?: return
        // Mark in memory even if the state file cannot be written.
        val invalid = s.copy(latest = latest.copy(phase = RegistrationPhase.INVALIDATED, error = reason))
        mutable.value = invalid
        try { save(invalid) } catch (_: Exception) { }
    }

    /** Fallback ONLY for events from the old, unversioned request IDs (before this app update). */
    fun resolve(regionId: String): RegistrationAttempt? {
        val s = state.value
        val latest = s.latest
        // Before add starts, an ENTER can only belong to the old registration.
        if (latest != null && latest.addition != RequestOutcome.NOT_REQUESTED && regionId in latest.regionIds) return latest
        return s.previous?.takeIf { regionId in it.regionIds }
    }
    fun branchName(regionId: String, attemptId: String?): String? =
        listOfNotNull(state.value.latest, state.value.previous)
            .firstOrNull { (attemptId == null || it.id == attemptId) && regionId in it.regionIds }?.window?.branches?.get(regionId)?.name
}
