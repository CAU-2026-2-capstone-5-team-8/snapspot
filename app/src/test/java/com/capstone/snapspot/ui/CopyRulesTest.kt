package com.capstone.snapspot.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The words users never see: "감시"/"지켜" (the app does not watch anyone) and "쿠폰" (it is always
 * 기프티콘). Checks every Korean string literal in the app's code, comments left out.
 */
class CopyRulesTest {
    private val banned = listOf("감시", "지켜", "쿠폰")

    /** Strings that are not shown: the Gemini prompt and the words a screenshot is read for. */
    private val notShown = setOf("GeminiClient.kt", "LocalRead.kt")

    private val literal = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"")

    @Test
    fun `no banned word in any user-facing string`() {
        val root = File("src/main/java").takeIf { it.isDirectory } ?: File("app/src/main/java")
        val hits = root.walkTopDown().filter { it.extension == "kt" && it.name !in notShown }.flatMap { f ->
            f.readLines().withIndex().flatMap { (i, line) ->
                val code = line.substringBefore("//").trimStart()
                if (code.startsWith("*") || code.startsWith("/*")) emptyList()
                else literal.findAll(code).map { it.groupValues[1] }.filter { s -> banned.any { it in s } }
                    .map { "${f.name}:${i + 1} $it" }.toList()
            }
        }.toList()
        assertEquals(emptyList<String>(), hits)
    }
}
