package com.capstone.snapspot.image

import android.content.Context
import android.graphics.Bitmap
import com.capstone.snapspot.core.MapSpec

/**
 * The 동네 widget's map as a bitmap of [widthPx] × [heightPx]: a background (a fresh capture of the app's Kakao map
 * when one covers the area, otherwise a soft self-drawn base) with our pins, the user's dot and the curved dotted
 * route on top. Never requests a location or calls a paid API. CONTRACT STUB: filled in separately.
 */
suspend fun neighborhoodMap(ctx: Context, spec: MapSpec, widthPx: Int, heightPx: Int): Bitmap? = null
