package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place

/**
 * What of a saved place its geofence depends on. When any of it changes (a place added, deleted, moved, its radius or end
 * date edited) the alert regions are registered again; a new name, category or memo does not need it.
 */
fun placeRegionKey(p: Place): List<Any?> = listOf(p.id, p.radius, p.latitude, p.longitude, p.endDate)
