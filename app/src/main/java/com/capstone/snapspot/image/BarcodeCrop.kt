package com.capstone.snapspot.image

import android.content.Context
import android.graphics.Bitmap
import com.capstone.snapspot.core.model.Coupon

/**
 * The barcode of a saved gifticon screenshot, cropped for the home-screen widget, or null when none was found
 * (the widget then shows a button that opens the gifticon instead). At most [maxWidthPx] wide so it fits in a
 * widget update. Cached on the phone per gifticon, so the screenshot is scanned once.
 *
 * Stub: the real crop is filled in separately; the signature is what the widget code depends on.
 */
suspend fun widgetBarcode(ctx: Context, coupon: Coupon, maxWidthPx: Int = 720): Bitmap? = null
