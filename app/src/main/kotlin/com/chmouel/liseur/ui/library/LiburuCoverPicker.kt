package com.chmouel.liseur.ui.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.chmouel.liseur.container
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.domain.displayTitle
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Liburuville: a cover chosen by the reader. The picture is kept in the app's files and the
 * book's row points at it; the choice is remembered so a later re-reading of the file, which
 * writes the file's own cover back, can be undone at the next start.
 */
internal object LiburuCoverChoice {
    private const val PREFS = "liburu-cover-override"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun of(context: Context, url: String): String? =
        prefs(context).getString(url, null)?.takeIf { File(it).exists() }

    /** Whether the book is an EPUB in Google Drive, whose own file can take the cover too. */
    fun inDrive(book: Book): Boolean =
        book.url.startsWith("gdrive:") && !com.chmouel.liseur.audio.LiburuAudiobooks.isAudio(book.url) &&
            com.chmouel.liseur.data.gdrive.DriveCoverWriter.fileIdOf(book.downloadHref) != null &&
            !com.chmouel.liseur.ui.library.LiburuComics.isComic(book.url)

    suspend fun set(context: Context, book: Book, bitmap: Bitmap, toDrive: Boolean = false): String? = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "liburu-covers").apply { mkdirs() }
        val scaled = if (bitmap.width > 900) Bitmap.createScaledBitmap(bitmap, 900, (bitmap.height * 900f / bitmap.width).toInt(), true) else bitmap
        val file = File(dir, "${book.url.hashCode().toUInt()}-${System.currentTimeMillis()}.jpg")
        file.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        val p = prefs(context)
        p.getString(book.url, null)?.let { File(it).delete() }
        val edit = p.edit().putString(book.url, file.absolutePath)
        if (!p.contains("orig:" + book.url)) edit.putString("orig:" + book.url, book.coverPath ?: "")
        edit.apply()
        context.container.database.bookDao().setCoverPath(book.url, file.absolutePath)
        if (!toDrive || !inDrive(book)) return@withContext null
        val id = com.chmouel.liseur.data.gdrive.DriveCoverWriter.fileIdOf(book.downloadHref)!!
        when (val r = com.chmouel.liseur.data.gdrive.DriveCoverWriter.write(id, file.readBytes())) {
            com.chmouel.liseur.data.gdrive.DriveCoverWriter.Result.Done -> "Portada guardada también en el archivo de Drive"
            com.chmouel.liseur.data.gdrive.DriveCoverWriter.Result.NeedsWriteAccess ->
                "Portada cambiada en la app. Para guardarla en Drive, vuelve a conectar Google Drive en Ajustes y acepta el permiso para editar archivos."
            is com.chmouel.liseur.data.gdrive.DriveCoverWriter.Result.Failed -> "Portada cambiada en la app, pero no en Drive (${r.why})"
        }
    }

    suspend fun reset(context: Context, book: Book) = withContext(Dispatchers.IO) {
        val p = prefs(context)
        val orig = p.getString("orig:" + book.url, null)
        p.getString(book.url, null)?.let { File(it).delete() }
        p.edit().remove(book.url).remove("orig:" + book.url).apply()
        if (!orig.isNullOrEmpty()) context.container.database.bookDao().setCoverPath(book.url, orig)
    }

    /** Puts chosen covers back where a re-read of the file replaced them. */
    suspend fun reapply(context: Context) = withContext(Dispatchers.IO) {
        val p = prefs(context)
        val dao = context.container.database.bookDao()
        val books = runCatching { dao.allOnce() }.getOrNull() ?: return@withContext
        val byUrl = books.associateBy { it.url }
        p.all.forEach { (url, path) ->
            if (url.startsWith("orig:") || path !is String || !File(path).exists()) return@forEach
            val b = byUrl[url] ?: return@forEach
            if (b.coverPath != path) dao.setCoverPath(url, path)
        }
    }

    /** Covers the web knows where to find: Google Books, Open Library and Apple Books. */
    suspend fun candidates(book: Book): List<String> = withContext(Dispatchers.IO) {
        val title = book.displayTitle
        val author = book.author.orEmpty()
        val audio = com.chmouel.liseur.audio.LiburuAudiobooks.isAudio(book.url)
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        coroutineScope {
            val google = async {
                runCatching {
                    val q = "intitle:" + title + if (author.isNotBlank()) " inauthor:$author" else ""
                    val j = JSONObject(get("https://www.googleapis.com/books/v1/volumes?maxResults=12&q=" + enc(q)))
                    val items = j.optJSONArray("items") ?: return@runCatching emptyList()
                    (0 until items.length()).mapNotNull {
                        items.getJSONObject(it).optJSONObject("volumeInfo")?.optJSONObject("imageLinks")?.optString("thumbnail")
                            ?.takeIf { s -> s.isNotBlank() }
                            ?.replace("http://", "https://")?.replace("&edge=curl", "")?.replace("zoom=1", "zoom=0")
                    }
                }.getOrDefault(emptyList())
            }
            val openLibrary = async {
                runCatching {
                    val j = JSONObject(get("https://openlibrary.org/search.json?limit=12&fields=cover_i&title=" + enc(title) + if (author.isNotBlank()) "&author=" + enc(author) else ""))
                    val docs = j.optJSONArray("docs") ?: return@runCatching emptyList()
                    (0 until docs.length()).mapNotNull { i ->
                        docs.getJSONObject(i).optLong("cover_i", 0).takeIf { it > 0 }?.let { "https://covers.openlibrary.org/b/id/$it-L.jpg" }
                    }
                }.getOrDefault(emptyList())
            }
            val apple = async {
                runCatching {
                    val j = JSONObject(get("https://itunes.apple.com/search?limit=10&media=" + (if (audio) "audiobook" else "ebook") + "&term=" + enc("$title $author".trim())))
                    val r = j.optJSONArray("results") ?: return@runCatching emptyList()
                    (0 until r.length()).mapNotNull { i ->
                        r.getJSONObject(i).optString("artworkUrl100").takeIf { it.isNotBlank() }?.replace("100x100bb", "600x600bb")
                    }
                }.getOrDefault(emptyList())
            }
            listOf(apple, google, openLibrary).awaitAll().let { (a, g, o) -> (a + g + o).distinct().take(24) }
        }
    }

    suspend fun download(url: String): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.setRequestProperty("User-Agent", "Liburuville/1.0 (Android)")
            c.connectTimeout = 15_000; c.readTimeout = 20_000
            c.inputStream.use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", "Liburuville/1.0 (Android)")
        c.connectTimeout = 12_000; c.readTimeout = 15_000
        return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }
}

@Composable
internal fun CoverPickerDialog(book: Book, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val custom = remember { LiburuCoverChoice.of(context, book.url) != null }
    val driveOk = remember { LiburuCoverChoice.inDrive(book) }
    var toDrive by remember { mutableStateOf(driveOk) }
    fun done(msg: String?) {
        msg?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() }
        onDismiss()
    }
    val found by produceState<List<String>?>(null, book.url) { value = LiburuCoverChoice.candidates(book) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                        ?.let { com.chmouel.liseur.ui.theme.LiburuPhotos.upright(context, uri, it) }
                }.getOrNull()
            }
            if (bmp != null) done(LiburuCoverChoice.set(context, book, bmp, toDrive)) else { failed = true; busy = false }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cambiar portada") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Toca una portada o elige una imagen tuya.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (driveOk) androidx.compose.foundation.layout.Row(
                    Modifier.fillMaxWidth().clickable { toDrive = !toDrive },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Checkbox(toDrive, { toDrive = it })
                    Column {
                        Text("Guardar también en el archivo de Drive", style = MaterialTheme.typography.bodyMedium)
                        Text("Así la ve la web. Antes se guarda una copia del libro original.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (busy && toDrive) Text("Guardando en Drive…", style = MaterialTheme.typography.bodySmall)
                if (failed) Text("No se pudo usar esa imagen. Prueba con otra.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Box(Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 460.dp), contentAlignment = Alignment.Center) {
                    val list = found
                    if (busy) CircularProgressIndicator()
                    else LazyVerticalGrid(GridCells.Adaptive(92.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item(key = "gallery") {
                            Box(
                                Modifier.aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp))
                                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                                    .clickable { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Outlined.AddPhotoAlternate, null, Modifier.size(26.dp))
                                    Text("Tu imagen", style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
                                }
                            }
                        }
                        if (list == null) item(key = "loading") {
                            Box(Modifier.aspectRatio(2f / 3f), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) }
                        } else items(list, key = { it }) { url ->
                            AsyncImage(
                                model = url,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable {
                                        busy = true
                                        scope.launch {
                                            val bmp = LiburuCoverChoice.download(url)
                                            if (bmp != null) done(LiburuCoverChoice.set(context, book, bmp, toDrive)) else { failed = true; busy = false }
                                        }
                                    },
                            )
                        }
                    }
                }
                if (found?.isEmpty() == true) Text("No he encontrado portadas en internet para este libro.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } },
        dismissButton = if (custom) {
            { TextButton(onClick = { scope.launch { LiburuCoverChoice.reset(context, book); onDismiss() } }) { Text("Volver a la original") } }
        } else null,
    )
}
