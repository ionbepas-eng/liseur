package com.chmouel.liseur.data.gdrive

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Liburuville: writes a new cover into an EPUB kept in Google Drive.
 *
 * The book is downloaded, a copy of it is put in the app's private Drive folder first, the cover
 * image inside the EPUB is replaced (or added, when the book has none), and the file is uploaded
 * back under the same id, so the web and any other reader see it too.
 */
object DriveCoverWriter {
    sealed interface Result {
        data object Done : Result
        /** The Google sign-in only allows reading: connect again to allow writing. */
        data object NeedsWriteAccess : Result
        data class Failed(val why: String) : Result
    }

    private val http: OkHttpClient by lazy { DriveAuth.client() }
    private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"

    fun fileIdOf(downloadHref: String?): String? =
        downloadHref?.substringAfter("/files/", "")?.substringBefore('?')?.takeIf { it.isNotBlank() }

    /** Blocking: call off the main thread. */
    fun write(fileId: String, jpeg: ByteArray): Result {
        val original = try {
            http.newCall(Request.Builder().url("${DriveAuth.BASE_URL}/files/$fileId?alt=media").build()).execute().use {
                if (!it.isSuccessful) return Result.Failed("descarga ${it.code}")
                it.body.bytes()
            }
        } catch (e: IOException) {
            return Result.Failed(e.message ?: "sin conexión")
        }
        val changed = try {
            replaceCover(original, jpeg)
        } catch (e: Exception) {
            return Result.Failed("no se pudo abrir el EPUB")
        }
        // The untouched book, kept where only this app sees it.
        try {
            val meta = JSONObject().put("name", "cover-backup-$fileId.epub").put("parents", JSONArray().put("appDataFolder"))
            val req = Request.Builder().url("$UPLOAD/files?uploadType=multipart").post(
                MultipartBody.Builder().setType("multipart/related".toMediaType())
                    .addPart(meta.toString().toRequestBody("application/json".toMediaType()))
                    .addPart(original.toRequestBody("application/epub+zip".toMediaType()))
                    .build(),
            ).build()
            http.newCall(req).execute().use { if (!it.isSuccessful) return Result.Failed("copia de seguridad ${it.code}") }
        } catch (e: IOException) {
            return Result.Failed(e.message ?: "sin conexión")
        }
        return try {
            val req = Request.Builder().url("$UPLOAD/files/$fileId?uploadType=media")
                .patch(changed.toRequestBody("application/epub+zip".toMediaType())).build()
            http.newCall(req).execute().use { r ->
                when {
                    r.isSuccessful -> Result.Done
                    r.code == 403 || r.code == 401 -> {
                        val text = r.body.string()
                        if ("insufficient" in text.lowercase() || "scope" in text.lowercase() || r.code == 401) Result.NeedsWriteAccess
                        else Result.Failed("Drive ${r.code}")
                    }
                    else -> Result.Failed("Drive ${r.code}")
                }
            }
        } catch (e: IOException) {
            Result.Failed(e.message ?: "sin conexión")
        }
    }

    /** The EPUB with [jpeg] as its cover. Pure, so it can be tested on the JVM. */
    fun replaceCover(epub: ByteArray, jpeg: ByteArray): ByteArray {
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(epub)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (!e.isDirectory) entries[e.name] = zip.readBytes()
            }
        }
        val container = entries["META-INF/container.xml"]?.toString(Charsets.UTF_8) ?: throw IOException("no container")
        val opfPath = Regex("full-path=\"([^\"]+)\"").find(container)?.groupValues?.get(1) ?: throw IOException("no opf")
        var opf = entries[opfPath]?.toString(Charsets.UTF_8) ?: throw IOException("no opf file")
        val base = opfPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }

        val items = Regex("<item\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(opf).map { it.value }.toList()
        fun attr(tag: String, name: String) = Regex("\\b$name\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1)
        val byProperty = items.firstOrNull { attr(it, "properties")?.split(' ')?.contains("cover-image") == true }
        val metaId = Regex("<meta\\b[^>]*name\\s*=\\s*[\"']cover[\"'][^>]*>", RegexOption.IGNORE_CASE).find(opf)?.value?.let { attr(it, "content") }
        val byMeta = metaId?.let { id -> items.firstOrNull { attr(it, "id") == id } }
        val byName = items.firstOrNull { (attr(it, "media-type") ?: "").startsWith("image/") && (attr(it, "href") ?: "").lowercase().contains("cover") }
        val item = byProperty ?: byMeta ?: byName

        if (item != null) {
            val href = java.net.URLDecoder.decode(attr(item, "href")!!, "UTF-8")
            val path = normalise(base + href)
            entries[path] = jpeg
            val mt = attr(item, "media-type")
            if (mt != null && mt != "image/jpeg") opf = opf.replace(item, item.replace(Regex("media-type\\s*=\\s*[\"'][^\"']*[\"']"), "media-type=\"image/jpeg\""))
        } else {
            val path = base + "liburu-cover.jpg"
            entries[path] = jpeg
            opf = opf.replaceFirst(
                Regex("</manifest>", RegexOption.IGNORE_CASE),
                "<item id=\"liburu-cover\" href=\"liburu-cover.jpg\" media-type=\"image/jpeg\" properties=\"cover-image\"/></manifest>",
            )
            if (metaId == null) opf = opf.replaceFirst(Regex("</metadata>", RegexOption.IGNORE_CASE), "<meta name=\"cover\" content=\"liburu-cover\"/></metadata>")
        }
        entries[opfPath] = opf.toByteArray(Charsets.UTF_8)

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            // The EPUB rule: «mimetype» first and stored, not compressed.
            entries["mimetype"]?.let { bytes ->
                val e = ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED; size = bytes.size.toLong(); compressedSize = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(e); zip.write(bytes); zip.closeEntry()
            }
            entries.forEach { (name, bytes) ->
                if (name == "mimetype") return@forEach
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun normalise(path: String): String {
        val parts = ArrayDeque<String>()
        path.split('/').forEach { p ->
            when (p) {
                "", "." -> Unit
                ".." -> parts.removeLastOrNull()
                else -> parts.addLast(p)
            }
        }
        return parts.joinToString("/")
    }
}
