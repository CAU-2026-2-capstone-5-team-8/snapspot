package com.capstone.snapspot.net

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

/**
 * Runs the call on OkHttp's dispatcher; cancelling the coroutine cancels the request.
 *
 * The body is read there too and handed back in memory, so nothing the caller does with the response afterwards
 * (reading it, closing it, dropping it because the coroutine was cancelled meanwhile) touches the socket. Callers
 * resume on the main thread, where Android forbids network I/O: closing a still-open response there, which is what a
 * request cancelled just as its answer arrived used to do, crashed the app with NetworkOnMainThreadException.
 */
internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            val read = try {
                response.use { r -> r.newBuilder().body(r.body?.let { it.bytes().toResponseBody(it.contentType()) }).build() }
            } catch (e: Exception) {
                // The body broke off, or the call was cancelled while it was being read.
                cont.resumeWithException(e)
                return
            }
            cont.resume(read)
        }

        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
    })
}
