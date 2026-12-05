package com.chmouel.liseur.ui.library

import org.junit.Assert.assertEquals
import org.junit.Test

class LiburuWikiTest {
    @Test
    fun `keeps the author's own quotes, without sources or markup`() {
        val text = """
            == Citas ==
            * «Para mí, como escritor, la homosexualidad nunca fue una cuestión. Mi principal preocupación es mirar el mundo».<ref name=x/>

            * «Soy una [[cámara]] con su obturador abierto, totalmente pasivo, grabando, no pensando» (o «Soy una cámara que no piensa»).<br>[''I am a camera''].<ref>En ''Goodbye to Berlin''</ref>
            ** Fuente: algo
            == Citas sobre Isherwood ==
            * «Una cita de otra persona sobre el autor que no debe salir aquí».
        """.trimIndent()
        assertEquals(
            listOf(
                "«Para mí, como escritor, la homosexualidad nunca fue una cuestión. Mi principal preocupación es mirar el mundo»",
                "«Soy una cámara con su obturador abierto, totalmente pasivo, grabando, no pensando»",
            ),
            LiburuWiki.parseQuotes(text),
        )
    }
}
