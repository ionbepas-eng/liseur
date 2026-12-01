package com.chmouel.liseur.ui.library

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/**
 * Liburuville: the reading communities reached through their own public interfaces —
 * BookWyrm (search), Literal (GraphQL: search, sign-in and quotes) — and Wikipedia for the
 * context of a name met in a book. Blocking: call off the main thread.
 */
object LiburuSocial {
    private const val UA = "Liburuville/1.0 (Android; +https://liburuville.netlify.app)"
    private const val LITERAL = "https://literal.club/graphql/"

    private fun get(url: String, accept: String = "application/json"): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept", accept)
        c.connectTimeout = 12_000; c.readTimeout = 15_000
        if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
        return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun graphql(query: String, variables: JSONObject = JSONObject(), token: String? = null): JSONObject {
        val c = URL(LITERAL).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Content-Type", "application/json")
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        c.connectTimeout = 12_000; c.readTimeout = 20_000
        c.outputStream.use { it.write(JSONObject().put("query", query).put("variables", variables).toString().toByteArray()) }
        val text = (if (c.responseCode in 200..299) c.inputStream else c.errorStream).use { it.readBytes().toString(Charsets.UTF_8) }
        val json = JSONObject(text)
        json.optJSONArray("errors")?.optJSONObject(0)?.optString("message")?.let { throw java.io.IOException(it) }
        return json.optJSONObject("data") ?: JSONObject()
    }

    // —— BookWyrm ——

    /** The book's page on bookwyrm.social, or null when its search does not know it. */
    fun bookWyrmBook(query: String): String? = runCatching {
        val arr = JSONArray(get("https://bookwyrm.social/search.json?q=" + URLEncoder.encode(query, "UTF-8")))
        arr.optJSONObject(0)?.optString("key")?.takeIf { it.startsWith("https://") }
    }.getOrNull()

    // —— Literal ——

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("liburu-literal", Context.MODE_PRIVATE)

    fun literalHandle(context: Context): String? = prefs(context).getString("handle", null)

    /** Literal's id for the book: by ISBN when there is one, else its search's first title match. */
    fun literalBookId(query: String, isbn: String?): Pair<String, String>? = runCatching {
        if (isbn != null) {
            graphql("query(\$i:String!){ bookByIsbn(isbn:\$i){ id slug } }", JSONObject().put("i", isbn))
                .optJSONObject("bookByIsbn")?.let { return@runCatching it.getString("id") to it.getString("slug") }
        }
        val arr = graphql("query(\$q:String!){ searchBook(query:\$q){ id slug title } }", JSONObject().put("q", query))
            .optJSONArray("searchBook") ?: return@runCatching null
        val title = query.lowercase()
        val list = (0 until arr.length()).map { arr.getJSONObject(it) }
        (list.firstOrNull { title.startsWith(it.optString("title").lowercase()) } ?: list.firstOrNull())
            ?.let { it.getString("id") to it.getString("slug") }
    }.getOrNull()

    fun literalBook(query: String, isbn: String?): String? =
        literalBookId(query, isbn)?.let { "https://literal.club/book/${it.second}" }

    /** Signs in to Literal. Only the token is kept, never the password. */
    fun literalSignIn(context: Context, email: String, password: String): Result<String> = runCatching {
        val d = graphql(
            "mutation(\$e:String!,\$p:String!){ login(email:\$e,password:\$p){ token profile { handle } } }",
            JSONObject().put("e", email).put("p", password),
        ).getJSONObject("login")
        val handle = d.optJSONObject("profile")?.optString("handle").orEmpty()
        prefs(context).edit().putString("token", d.getString("token")).putString("handle", handle).apply()
        handle
    }

    fun literalSignOut(context: Context) = prefs(context).edit().clear().apply()

    /** Publishes a quote as a Literal «moment» of the book. */
    fun literalPublish(context: Context, title: String, author: String?, isbn: String?, quote: String, note: String?): Result<String> = runCatching {
        val token = prefs(context).getString("token", null) ?: throw IllegalStateException("Conecta tu cuenta de Literal en Ajustes")
        val (id, slug) = literalBookId("$title ${author.orEmpty()}".trim(), isbn) ?: throw IllegalStateException("Literal no conoce este libro")
        graphql(
            "mutation(\$b:String!,\$q:String!,\$n:String){ createMoment(bookId:\$b, quote:\$q, note:\$n){ id } }",
            JSONObject().put("b", id).put("q", quote.take(2000)).put("n", note?.takeIf { it.isNotBlank() } ?: JSONObject.NULL),
            token,
        )
        "https://literal.club/book/$slug"
    }

    // —— Wikipedia ——

    data class Summary(
        val title: String,
        val description: String?,
        val extract: String,
        val thumbnail: String?,
        val lat: Double?,
        val lon: Double?,
        val url: String,
    )

    /** Wikipedia's summary of [term] in [lang], or null when it has no article (or only a disambiguation). */
    fun wikipedia(term: String, lang: String): Summary? {
        val first = lang.substringBefore('-').lowercase().ifBlank { "es" }
        val variants = listOf(term, term.replace("strasse", "straße").replace("Strasse", "Straße")).distinct()
        // The book's language first, then English, which knows the most places and people.
        for (l in listOf(first, "en").distinct()) for (v in variants) summary(v, l)?.let { return it }
        return null
    }

    private fun summary(term: String, l: String): Summary? = runCatching {
        val j = JSONObject(get("https://$l.wikipedia.org/api/rest_v1/page/summary/" + URLEncoder.encode(term.replace(' ', '_'), "UTF-8").replace("+", "%20") + "?redirect=true"))
        if (j.optString("type") != "standard") return@runCatching null
        val c = j.optJSONObject("coordinates")
        Summary(
            title = j.optString("title"),
            description = j.optString("description").takeIf { it.isNotBlank() },
            extract = j.optString("extract"),
            thumbnail = j.optJSONObject("thumbnail")?.optString("source"),
            lat = c?.optDouble("lat"), lon = c?.optDouble("lon"),
            url = j.optJSONObject("content_urls")?.optJSONObject("mobile")?.optString("page") ?: "https://$l.wikipedia.org/wiki/${term.replace(' ', '_')}",
        )
    }.getOrNull()

    // —— The book's map ——

    data class Place(val name: String, val lat: Double, val lon: Double)

    private fun places(context: Context) = context.applicationContext.getSharedPreferences("liburu-places", Context.MODE_PRIVATE)

    fun placesOf(context: Context, book: String): List<Place> =
        runCatching {
            val a = JSONArray(places(context).getString(book, "[]"))
            (0 until a.length()).map { a.getJSONObject(it).let { o -> Place(o.getString("n"), o.getDouble("la"), o.getDouble("lo")) } }
        }.getOrDefault(emptyList())

    fun addPlace(context: Context, book: String, place: Place) {
        val list = placesOf(context, book).filter { it.name != place.name } + place
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("n", it.name).put("la", it.lat).put("lo", it.lon)) }
        places(context).edit().putString(book, a.toString()).apply()
        placesVersion.value++
    }

    fun removePlace(context: Context, book: String, name: String) {
        val a = JSONArray()
        placesOf(context, book).filter { it.name != name }.forEach { a.put(JSONObject().put("n", it.name).put("la", it.lat).put("lo", it.lon)) }
        places(context).edit().putString(book, a.toString()).apply()
        placesVersion.value++
    }

    val placesVersion = kotlinx.coroutines.flow.MutableStateFlow(0)

    /** The OpenStreetMap tile holding a point, and where in it the point falls (0–1). */
    fun tileOf(lat: Double, lon: Double, zoom: Int): Triple<String, Float, Float> {
        val n = 1 shl zoom
        val x = (lon + 180.0) / 360.0 * n
        val latR = Math.toRadians(lat)
        val y = (1.0 - Math.log(Math.tan(latR) + 1.0 / Math.cos(latR)) / Math.PI) / 2.0 * n
        val tx = x.toInt(); val ty = y.toInt()
        return Triple("https://tile.openstreetmap.org/$zoom/$tx/$ty.png", (x - tx).toFloat(), (y - ty).toFloat())
    }
}
