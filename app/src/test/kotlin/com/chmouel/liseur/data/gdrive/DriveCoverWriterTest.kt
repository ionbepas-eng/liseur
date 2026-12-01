package com.chmouel.liseur.data.gdrive

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveCoverWriterTest {
    private fun epub(opf: String, extra: Map<String, ByteArray> = emptyMap()): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            fun put(n: String, b: ByteArray) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() }
            put("mimetype", "application/epub+zip".toByteArray())
            put("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray())
            put("OEBPS/content.opf", opf.toByteArray())
            extra.forEach { (n, b) -> put(n, b) }
        }
        return out.toByteArray()
    }

    private fun read(bytes: ByteArray): List<Pair<String, ByteArray>> {
        val l = mutableListOf<Pair<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z -> while (true) { val e = z.nextEntry ?: break; l += e.name to z.readBytes() } }
        return l
    }

    @Test
    fun `replaces the cover the metadata names and keeps mimetype first`() {
        val opf = """<package><metadata><meta name="cover" content="c"/></metadata><manifest><item id="c" href="images/cover.png" media-type="image/png"/></manifest></package>"""
        val jpeg = byteArrayOf(1, 2, 3)
        val out = read(DriveCoverWriter.replaceCover(epub(opf, mapOf("OEBPS/images/cover.png" to byteArrayOf(9))), jpeg))
        assertEquals("mimetype", out.first().first)
        assertArrayEquals(jpeg, out.toMap()["OEBPS/images/cover.png"])
        assertTrue(out.toMap()["OEBPS/content.opf"]!!.toString(Charsets.UTF_8).contains("media-type=\"image/jpeg\""))
    }

    @Test
    fun `adds a cover to a book without one`() {
        val opf = """<package><metadata></metadata><manifest></manifest></package>"""
        val out = read(DriveCoverWriter.replaceCover(epub(opf), byteArrayOf(7))).toMap()
        assertArrayEquals(byteArrayOf(7), out["OEBPS/liburu-cover.jpg"])
        val newOpf = out["OEBPS/content.opf"]!!.toString(Charsets.UTF_8)
        assertTrue(newOpf.contains("properties=\"cover-image\""))
        assertTrue(newOpf.contains("<meta name=\"cover\" content=\"liburu-cover\"/>"))
    }

    @Test
    fun `reads the file id from the download link`() {
        assertEquals("abc", DriveCoverWriter.fileIdOf("https://www.googleapis.com/drive/v3/files/abc?alt=media"))
    }
}
