/**
 * The SnapSpot link found in a photo, kept as a small file next to the photo's copy. The copy is scaled down and the
 * code in it may no longer be readable, so after a restart this file is what says the photo must not be read as an
 * ordinary one (and sent). Plain files, no Android.
 */
package com.capstone.snapspot.image

import com.capstone.snapspot.core.ShareRead
import com.capstone.snapspot.core.readShare
import java.io.File

private fun noteOf(copy: File) = File(copy.parentFile, "${copy.nameWithoutExtension}.share")

/** Written before the copy itself, so there is never a copy without its note. */
internal fun writeShareNote(copy: File, link: String) = noteOf(copy).writeText(link)

/** Null when the copy's photo held no code. A note that cannot be read still counts as one: the photo is not sent. */
internal fun readShareNote(copy: File): ShareRead? {
    val note = noteOf(copy)
    if (!note.isFile) return null
    return runCatching { readShare(note.readText()) }.getOrNull() ?: ShareRead.Broken
}

internal fun deleteShareNote(copy: File) {
    noteOf(copy).delete()
}
