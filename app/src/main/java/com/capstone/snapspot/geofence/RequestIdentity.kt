package com.capstone.snapspot.geofence

/** OS request IDs identify a generation; app/domain IDs stay unchanged in planRegions and all callers. */
fun osRequestId(attemptId: String, regionId: String) = "ss1/$attemptId/$regionId"
data class ReceivedRegion(val regionId: String, val attemptId: String?)
fun receivedRegion(requestId: String): ReceivedRegion {
    if (!requestId.startsWith("ss1/")) return ReceivedRegion(requestId, null)
    val end = requestId.indexOf('/', startIndex = 4)
    if (end <= 4 || end == requestId.lastIndex) return ReceivedRegion(requestId, null)
    return ReceivedRegion(requestId.substring(end + 1), requestId.substring(4, end))
}
