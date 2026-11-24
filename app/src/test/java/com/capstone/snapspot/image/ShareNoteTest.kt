package com.capstone.snapspot.image

import com.capstone.snapspot.core.ShareRead
import com.capstone.snapspot.core.place
import com.capstone.snapspot.core.shareLink
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ShareNoteTest {
    @TempDir
    lateinit var dir: File
    private val copy get() = File(dir, "a1b2.jpg")

    @Test
    fun `a code found in the full photo is still known when only the copy is left`() {
        writeShareNote(copy, shareLink(listOf(place(id = "a", kakaoId = "7")), course = true))
        val read = readShareNote(File(dir, "a1b2.jpg")) as ShareRead.Places
        assertEquals("7", read.places.single().kakaoId)
        assertEquals(true, read.course)
    }

    @Test
    fun `an ordinary photo has no note`() {
        writeShareNote(File(dir, "other.jpg"), shareLink(listOf(place()), course = false))
        assertNull(readShareNote(copy))
    }

    @Test
    fun `a note that cannot be read still keeps the photo from being read as an ordinary one`() {
        writeShareNote(copy, "")
        assertEquals(ShareRead.Broken, readShareNote(copy))
    }

    @Test
    fun `the note goes with the copy`() {
        writeShareNote(copy, shareLink(listOf(place()), course = false))
        deleteShareNote(copy)
        assertNull(readShareNote(copy))
        assertEquals(0, dir.listFiles()!!.size)
    }
}
