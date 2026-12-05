package com.chmouel.liseur.data.gdrive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Test

class LiburuSharedTest {
    @Test
    fun `the sentence around a word stops at the sentence ends`() {
        assertEquals(
            "Concluido el combate, el árbitro recauda otros diez pfennigs.",
            LiburuShared.sentenceAround("Se retuerce sobre la lona. Concluido el combate, el ", "árbitro", " recauda otros diez pfennigs. Y pregunta"),
        )
    }

    @Test
    fun `a known word comes back later than a new one`() {
        val day = 86_400_000L
        val now = 100 * day
        assertTrue(LiburuShared.isDue(JSONObject(), now))
        assertFalse(LiburuShared.isDue(JSONObject().put("reviews", 3).put("lastReview", now - 2 * day), now))
        assertTrue(LiburuShared.isDue(JSONObject().put("reviews", 3).put("lastReview", now - 7 * day), now))
    }
}
