package com.capstone.snapspot.net

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GeminiEmbedParseTest {
    @Test
    fun `openai-style embeddings come back in input order`() {
        val raw = """{"object":"list","data":[{"index":1,"embedding":[0.5,0.25]},{"index":0,"embedding":[1.0,-1.0]}],"model":"gemini-embedding-2"}"""
        val v = parseOpenAiEmbeddings(raw)
        assertEquals(2, v.size)
        assertArrayEquals(floatArrayOf(1f, -1f), v[0])
        assertArrayEquals(floatArrayOf(0.5f, 0.25f), v[1])
    }

    @Test
    fun `no data is no vectors`() {
        assertEquals(0, parseOpenAiEmbeddings("""{"error":"x"}""").size)
    }
}
