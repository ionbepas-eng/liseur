package com.chmouel.liseur.ui.share

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Liburuville: how a quote card is set — the web's share.js choices, plus «solo la cita». */
data class QuoteLook(
    val format: String = "story", // story 9:16 · post 4:5 · square
    val style: String = "tarjeta", // foto · tarjeta · papel · noche · libro · portada · subrayado
    val tint: Int = 0xFF72243E.toInt(),
    val layout: String = "cita", // cita · centro · ficha (Sobre foto)
    val whiteInk: Boolean = true,
    val cover: Boolean = true,
    val chapter: Boolean = true,
    val sign: Boolean = true,
    /** Only the words: no book, no chapter, no signature — as Strava's bare numbers over a photo. */
    val onlyQuote: Boolean = false,
) {
    fun json(): String = JSONObject().put("f", format).put("s", style).put("t", tint).put("l", layout).put("w", whiteInk)
        .put("c", cover).put("ch", chapter).put("sg", sign).put("o", onlyQuote).toString()

    companion object {
        fun from(s: String?): QuoteLook = runCatching {
            val j = JSONObject(s!!)
            QuoteLook(j.optString("f", "story"), j.optString("s", "tarjeta"), j.optInt("t", 0xFF72243E.toInt()), j.optString("l", "cita"),
                j.optBoolean("w", true), j.optBoolean("c", true), j.optBoolean("ch", true), j.optBoolean("sg", true), j.optBoolean("o", false))
        }.getOrDefault(QuoteLook())
    }
}

object QuoteCard {
    val formats = listOf("story" to "Historia 9:16", "post" to "Post 4:5", "square" to "Cuadrado")
    val styles = listOf(
        "foto" to "Sobre foto", "tarjeta" to "Tarjeta", "papel" to "Papel", "noche" to "Noche",
        "libro" to "Color del libro", "portada" to "Portada", "subrayado" to "Subrayado",
    )
    val layouts = listOf("cita" to "Cita", "centro" to "Centrada", "ficha" to "Ficha")
    val tints = listOf(0xFF72243E, 0xFF8E3FA8, 0xFFB83260, 0xFFC2410C, 0xFF2F6B4F, 0xFF085041, 0xFF1E4E8C, 0xFF2C2C2A).map { it.toInt() }

    private fun size(format: String) = when (format) { "post" -> 1080 to 1350; "square" -> 1080 to 1080; else -> 1080 to 1920 }

    fun coverBitmap(path: String?): Bitmap? = path?.let { p ->
        runCatching {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(p, o)
            var s = 1
            while (o.outWidth / (s * 2) >= 700) s *= 2
            BitmapFactory.decodeFile(p, BitmapFactory.Options().apply { inSampleSize = s })
        }.getOrNull()
    }

    /** The cover's average colour, darkened enough for white words. */
    private fun bookColour(cover: Bitmap?): Int {
        val c = cover?.let { Bitmap.createScaledBitmap(it, 1, 1, true).getPixel(0, 0) } ?: return 0xFF6B4E3D.toInt()
        val hsv = FloatArray(3); android.graphics.Color.colorToHSV(c, hsv)
        hsv[2] = hsv[2].coerceAtMost(0.45f); hsv[1] = (hsv[1] * 1.1f).coerceAtMost(0.8f)
        return android.graphics.Color.HSVToColor(hsv)
    }

    fun render(context: Context, c: StoryContent, look: QuoteLook, cover: Bitmap?, photo: Bitmap?): Bitmap {
        val (w, h) = size(look.format)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val serif = runCatching { Typeface.createFromAsset(context.assets, "fonts/Fraunces.ttf") }.getOrDefault(Typeface.SERIF)
        val sans = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        val foto = look.style == "foto"
        val shadow = foto && look.whiteInk || look.style == "portada"

        // The ground.
        when (look.style) {
            "foto" -> photo?.let {
                val sc = maxOf(w.toFloat() / it.width, h.toFloat() / it.height)
                val pw = it.width * sc; val ph = it.height * sc
                cv.drawBitmap(it, null, RectF((w - pw) / 2, (h - ph) / 2, (w + pw) / 2, (h + ph) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
                if (look.whiteInk) cv.drawColor(0x33000000)
            }
            "tarjeta" -> cv.drawColor(look.tint)
            "papel" -> cv.drawColor(0xFFF4EFE6.toInt())
            "noche" -> cv.drawColor(0xFF1B1A17.toInt())
            "libro" -> cv.drawColor(bookColour(cover))
            "portada" -> {
                cv.drawColor(bookColour(cover))
                cover?.let {
                    val sc = maxOf(w.toFloat() / it.width, h.toFloat() / it.height)
                    val pw = it.width * sc; val ph = it.height * sc
                    cv.drawBitmap(it, null, RectF((w - pw) / 2, (h - ph) / 2, (w + pw) / 2, (h + ph) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
                }
                cv.drawColor(0x9E000000.toInt())
            }
            "subrayado" -> cv.drawColor(0xFFFBF8F1.toInt())
        }
        val ink = when (look.style) {
            "foto" -> if (look.whiteInk) 0xFFFFFFFF.toInt() else 0xFF1B1A17.toInt()
            "papel", "subrayado" -> 0xFF1B1A17.toInt()
            "noche" -> 0xFFF4EFE6.toInt()
            else -> 0xFFFFFFFF.toInt()
        }
        val muted = (ink and 0x00FFFFFF) or (0xB0 shl 24)

        val margin = if (look.format == "story") 120 else 100
        val width = w - margin * 2
        val centred = foto && look.layout == "centro"
        val q = "«" + (c.quote ?: "").trim().trim('«', '»', '"', '“', '”') + "»"
        // The largest size that leaves room for the rest.
        val room = h * (if (look.onlyQuote) 0.78f else 0.6f)
        var sizeQ = if (look.format == "story") 76f else 66f
        var layout: StaticLayout
        while (true) {
            val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = sizeQ; typeface = Typeface.create(serif, if (look.style == "papel") Typeface.ITALIC else Typeface.NORMAL); color = ink
                if (shadow) setShadowLayer(10f, 0f, 3f, 0x88000000.toInt())
            }
            layout = StaticLayout.Builder.obtain(q, 0, q.length, p, width)
                .setAlignment(if (centred) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.22f).build()
            if (layout.height <= room || sizeQ <= 30f) break
            sizeQ -= 4f
        }
        if (layout.height > room) {
            val p = layout.paint
            val lines = (room / (layout.height / layout.lineCount)).toInt().coerceAtLeast(3)
            layout = StaticLayout.Builder.obtain(q, 0, q.length, p, width)
                .setAlignment(if (centred) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.22f).setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).build()
        }

        val metaH = if (look.onlyQuote) 0f else 170f
        val y0 = ((h - layout.height - metaH) / 2f).coerceAtLeast(margin.toFloat())
        if (look.style == "subrayado") {
            val mark = Paint().apply { color = 0xCCFFD54A.toInt() }
            for (i in 0 until layout.lineCount) {
                val top = y0 + layout.getLineTop(i) + (layout.getLineBottom(i) - layout.getLineTop(i)) * 0.5f
                cv.drawRect(margin + layout.getLineLeft(i) - 6f, top, margin + layout.getLineRight(i) + 6f, y0 + layout.getLineBaseline(i) + 12f, mark)
            }
        }
        cv.save(); cv.translate(margin.toFloat(), y0); layout.draw(cv); cv.restore()
        var y = y0 + layout.height + 60f

        fun line(t: String, size: Float, face: Typeface, color: Int, x: Float, maxW: Int, align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL): Float {
            val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; typeface = face; this.color = color; if (shadow) setShadowLayer(8f, 0f, 2f, 0x88000000.toInt()) }
            val l = StaticLayout.Builder.obtain(t, 0, t.length, p, maxW).setAlignment(align).setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).build()
            cv.save(); cv.translate(x, y); l.draw(cv); cv.restore()
            return l.height.toFloat()
        }

        if (!look.onlyQuote) {
            val title = c.title
            val author = c.sub
            val chapter = c.chapter?.takeIf { look.chapter && it.isNotBlank() }
            if (foto && look.layout == "ficha") {
                val rows = listOfNotNull("Libro" to title, author?.let { "Autor" to it }, chapter?.let { "Capítulo" to it })
                rows.forEach { (k, v) ->
                    line(k.uppercase(), 26f, sans, muted, margin.toFloat(), 260)
                    y += line(v, 36f, sans, ink, margin + 260f, width - 260) + 14f
                }
            } else if (centred) {
                y += line("— $title" + (author?.let { " · $it" } ?: ""), 36f, sans, muted, margin.toFloat(), width, Layout.Alignment.ALIGN_CENTER) + 8f
                chapter?.let { line(it, 30f, Typeface.create(serif, Typeface.ITALIC), muted, margin.toFloat(), width, Layout.Alignment.ALIGN_CENTER) }
            } else {
                var x = margin.toFloat()
                val showCover = look.cover && cover != null && look.style != "portada"
                if (showCover) {
                    val cw = 96f; val ch = 144f
                    val r = RectF(x, y, x + cw, y + ch)
                    cv.drawBitmap(cover!!, null, r, Paint(Paint.FILTER_BITMAP_FLAG))
                    x += cw + 32f
                }
                val textW = (w - margin - x).toInt()
                val yStart = y
                y += line(title, 40f, serif, ink, x, textW) + 4f
                author?.let { y += line(it, 32f, sans, muted, x, textW) + 4f }
                chapter?.let { line(it, 28f, Typeface.create(serif, Typeface.ITALIC), muted, x, textW) }
                y = yStart
            }
            if (look.sign) {
                val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = 32f; typeface = serif; color = muted; textAlign = Paint.Align.RIGHT
                    if (shadow) setShadowLayer(6f, 0f, 2f, 0x88000000.toInt())
                }
                cv.drawText("liburuville", (w - margin).toFloat(), h - margin * 0.7f, p)
            }
        }
        return bmp
    }
}

private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("liburu-quote-share", Context.MODE_PRIVATE)

/** Liburuville: the quote card editor — format, style, layout, what shows, and where it goes. */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun QuoteShareSheet(content: StoryContent, onDone: () -> Unit) {
    val context = LocalContext.current
    var look by remember { mutableStateOf(QuoteLook.from(prefs(context).getString("look", null))) }
    fun set(l: QuoteLook) { look = l; prefs(context).edit().putString("look", l.json()).apply() }
    var photoUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val pickPhoto = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) { photoUri = uri; set(look.copy(style = "foto")) }
    }
    val photo by produceState<Bitmap?>(null, photoUri) {
        value = photoUri?.let { u -> withContext(Dispatchers.IO) { StoryShare.loadPhotoPublic(context, u) } }
    }
    val cover by produceState<Bitmap?>(null, content) {
        value = withContext(Dispatchers.IO) {
            val path = content.coverPaths.firstOrNull() ?: content.bookUrl?.let { url ->
                runCatching { context.applicationContext.let { (it as com.chmouel.liseur.LiseurApplication).container.database.bookDao().getByUrl(url)?.coverPath } }.getOrNull()
            }
            QuoteCard.coverBitmap(path)
        }
    }
    val bmp by produceState<Bitmap?>(null, content, look, cover, photo) {
        value = withContext(Dispatchers.Default) { runCatching { QuoteCard.render(context, content, look, cover, photo) }.getOrNull() }
    }
    val transparent = look.style == "foto" && photo == null
    val ink = MaterialTheme.colorScheme.onSurface

    ModalBottomSheet(
        onDismissRequest = onDone,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 1f),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Compartir cita", style = MaterialTheme.typography.titleLarge)
            Box(Modifier.fillMaxWidth().heightIn(max = 360.dp), contentAlignment = Alignment.Center) {
                bmp?.let {
                    Image(
                        it.asImageBitmap(), null,
                        Modifier.aspectRatio(it.width.toFloat() / it.height).clip(RoundedCornerShape(14.dp))
                            .then(if (transparent) Modifier.background(if (look.whiteInk) Color(0xFF6F7A85) else Color(0xFFE7E1D6)) else Modifier),
                    )
                }
            }
            Label("Formato")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuoteCard.formats.forEach { (k, v) -> FilterChip(look.format == k, { set(look.copy(format = k)) }, { Text(v) }) }
            }
            Label("Estilo")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuoteCard.styles.forEach { (k, v) -> FilterChip(look.style == k, { set(look.copy(style = k)) }, { Text(v) }) }
            }
            if (look.style == "tarjeta") Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuoteCard.tints.forEach { t ->
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(Color(t))
                            .border(if (look.tint == t) 3.dp else 0.dp, ink, CircleShape)
                            .clickable { set(look.copy(tint = t)) },
                    )
                }
            }
            if (look.style == "foto") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuoteCard.layouts.forEach { (k, v) -> FilterChip(look.layout == k, { set(look.copy(layout = k)) }, { Text(v) }) }
                    FilterChip(look.whiteInk, { set(look.copy(whiteInk = true)) }, { Text("Texto blanco") })
                    FilterChip(!look.whiteInk, { set(look.copy(whiteInk = false)) }, { Text("Texto negro") })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = {
                        pickPhoto.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }, modifier = Modifier.weight(1f)) { Text(if (photo == null) "Poner una foto debajo" else "Cambiar foto") }
                    if (photo != null) OutlinedButton(onClick = { photoUri = null }, modifier = Modifier.weight(1f)) { Text("Quitar foto") }
                }
                Text(
                    if (photo == null) "Sin foto sale como pegatina transparente: pégala encima de tu foto en Instagram." else "La cita va encima de tu foto, como en Strava.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Label("Mostrar")
            Check("Solo la cita", look.onlyQuote) { set(look.copy(onlyQuote = it)) }
            if (!look.onlyQuote) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (look.style != "portada") Check("Portada", look.cover) { set(look.copy(cover = it)) }
                if (!content.chapter.isNullOrBlank()) Check("Capítulo", look.chapter) { set(look.copy(chapter = it)) }
                Check("Firma", look.sign) { set(look.copy(sign = it)) }
            }
            Button(onClick = {
                bmp?.let {
                    StoryShare.toInstagram(context, it, content, sticker = transparent, paper = if (look.whiteInk) Color(0xFF6F7A85) else Color(0xFFF3E9D8))
                    onDone()
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("Historia de Instagram") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val ok = bmp?.let { StoryShare.saveToGallery(context, it) } == true
                    android.widget.Toast.makeText(context, if (ok) "Guardado en Imágenes › Liburuville" else "No se ha podido guardar", android.widget.Toast.LENGTH_SHORT).show()
                }, modifier = Modifier.weight(1f)) { Text("Guardar") }
                OutlinedButton(onClick = {
                    bmp?.let {
                        val uri = StoryShare.savePublic(context, it)
                        val clip = context.getSystemService(android.content.ClipboardManager::class.java)
                        clip.setPrimaryClip(android.content.ClipData.newUri(context.contentResolver, "cita", uri))
                        android.widget.Toast.makeText(context, "Imagen copiada", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }, modifier = Modifier.weight(1f)) { Text("Copiar imagen") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { bmp?.let { StoryShare.toOthers(context, it, content); onDone() } }, modifier = Modifier.weight(1f)) { Text("Otras apps") }
                OutlinedButton(onClick = {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, content.text)
                    context.startActivity(android.content.Intent.createChooser(send, "Compartir texto").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    onDone()
                }, modifier = Modifier.weight(1f)) { Text("Solo texto") }
            }
        }
    }
}

@Composable
private fun Label(t: String) = Text(t, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Check(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.clickable { onChange(!on) }.padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on, onChange)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}
