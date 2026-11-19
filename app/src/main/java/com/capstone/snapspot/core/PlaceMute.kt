package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place

/** Per-place alert switch: a muted place never starts or joins an alert (the muted ids live in Settings). */
fun isMuted(placeId: String, muted: Set<String>): Boolean = placeId in muted

/** [places] without the muted ones; the same list instance when nothing is muted. */
fun withoutMuted(places: List<Place>, muted: Set<String>): List<Place> =
    if (muted.isEmpty()) places else places.filterNot { it.id in muted }
