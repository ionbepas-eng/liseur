package com.chmouel.liseur.ui.library

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/**
 * Liburuville: what the wikis say around a book — its author's quotes (Wikiquote) and the works
 * related to it (Wikidata: adaptations, the author's other books). Kept a week per book.
 * Blocking: call off the main thread.
 */
object LiburuWiki {
    private const val UA = "Liburuville/1.0 (https://github.com/ionbepas-eng/liseur)"
    private const val WEEK = 7L * 24 * 3600 * 1000

    data class Related(val kind: String, val label: String, val type: String?, val year: Int?, val url: String?)
    data class Found(val quotes: List<String>, val quotesUrl: String?, val related: List<Related>)

    private fun get(url: String, accept: String = "application/json"): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", UA); c.setRequestProperty("Api-User-Agent", UA); c.setRequestProperty("Accept", accept)
        c.connectTimeout = 12_000; c.readTimeout = 30_000
        if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
        return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun of(context: Context, key: String, title: String, author: String?, language: String?): Found {
        val prefs = context.applicationContext.getSharedPreferences("liburu-wiki", Context.MODE_PRIVATE)
        prefs.getString(key, null)?.let { s ->
            runCatching {
                val j = JSONObject(s)
                if (System.currentTimeMillis() - j.optLong("t") < WEEK) return decode(j)
            }
        }
        val lang = language?.take(2)?.lowercase()?.takeIf { it.length == 2 } ?: "es"
        val quotes = author?.let { a -> runCatching { quotes(a, lang) }.getOrNull() }
        val related = runCatching { related(title, author, lang) }.getOrDefault(emptyList())
        val found = Found(quotes?.first ?: emptyList(), quotes?.second, related)
        prefs.edit().putString(key, encode(found).put("t", System.currentTimeMillis()).toString()).apply()
        return found
    }

    /** The author's quotes on Wikiquote, in the book's language first, then Spanish and English. */
    private fun quotes(author: String, lang: String): Pair<List<String>, String>? {
        val name = author.split(",").let { if (it.size == 2) "${it[1].trim()} ${it[0].trim()}" else author }.trim()
        for (l in listOf(lang, "es", "en").distinct()) {
            val text = runCatching {
                JSONObject(get("https://$l.wikiquote.org/w/api.php?action=parse&format=json&formatversion=2&redirects=1&prop=wikitext&page=" + enc(name)))
                    .optJSONObject("parse")?.optString("wikitext")
            }.getOrNull() ?: continue
            val list = parseQuotes(text)
            if (list.isNotEmpty()) return list to "https://$l.wikiquote.org/wiki/" + enc(name.replace(' ', '_'))
        }
        return null
    }

    /** First-level quote lines of a Wikiquote page, cleaned of markup and sources. Pure. */
    fun parseQuotes(wikitext: String): List<String> {
        // Stop where the page turns to others' words about the author.
        val body = wikitext.split(Regex("(?m)^==\\s*(Citas sobre|Quotes about|Sobre |About |Véase|See also|Enlaces|External)")).first()
        return body.lines()
            .filter { it.startsWith("* ") || it.startsWith("*«") }
            .map { clean(it.removePrefix("*")) }
            .map { it.substringBefore(" [").substringBefore(" (o «").trim().trimEnd('.').let { q -> if (q.endsWith("»")) q else "$q»" } }
            .filter { it.length in 30..320 }
            .distinct()
            .take(8)
    }

    private fun clean(s: String): String {
        var t = s
        t = t.replace(Regex("<ref[^>]*/>"), "").replace(Regex("(?s)<ref[^>]*>.*?</ref>"), "")
        t = t.replace(Regex("<br\\s*/?>"), " ").replace(Regex("<[^>]+>"), "")
        repeat(3) { t = t.replace(Regex("\\{\\{[^{}]*\\}\\}"), "") }
        t = t.replace(Regex("\\[\\[(?:[^|\\]]*\\|)?([^\\]]+)\\]\\]"), "$1")
        t = t.replace(Regex("\\[https?://\\S+\\s([^\\]]+)\\]"), "$1").replace(Regex("\\[https?://\\S+\\]"), "")
        t = t.replace("'''", "").replace("''", "")
        return t.replace(Regex("\\s+"), " ").trim().trim('«', '»', '"', '“', '”', ' ', '.').let { "«$it»" }.let { if (it == "«»") "" else it }
    }

    /** Adaptations of the book and the author's other works, most known first. */
    private fun related(title: String, author: String?, lang: String): List<Related> {
        val surname = author?.split(Regex("[\\s,]+"))?.filter { it.length > 2 }?.let { if (author.contains(',')) it.firstOrNull() else it.lastOrNull() }?.lowercase() ?: return emptyList()
        val hits = JSONObject(get("https://www.wikidata.org/w/api.php?action=wbsearchentities&format=json&type=item&limit=7&language=$lang&uselang=$lang&search=" + enc(title.split(Regex("[:(\\[]"))[0].trim())))
            .optJSONArray("search") ?: return emptyList()
        val id = (0 until hits.length()).map { hits.getJSONObject(it) }
            .firstOrNull { it.optString("description").lowercase().contains(surname) }?.optString("id") ?: return emptyList()
        val q = """
            SELECT ?kind ?item ?itemLabel ?typeLabel ?year ?es ?en (COUNT(DISTINCT ?sl) AS ?n) WHERE {
              { BIND("adapt" AS ?kind) ?item wdt:P144 wd:$id . OPTIONAL { ?item wdt:P31 ?type } }
              UNION { BIND("autor" AS ?kind) wd:$id wdt:P50 ?a . ?item wdt:P50 ?a . FILTER(?item != wd:$id)
                      VALUES ?t { wd:Q7725634 wd:Q47461344 wd:Q571 wd:Q8261 } ?item wdt:P31 ?t . }
              OPTIONAL { ?item wdt:P577 ?d . BIND(YEAR(?d) AS ?year) }
              OPTIONAL { ?sl schema:about ?item }
              OPTIONAL { ?es schema:about ?item ; schema:isPartOf <https://$lang.wikipedia.org/> }
              OPTIONAL { ?en schema:about ?item ; schema:isPartOf <https://en.wikipedia.org/> }
              SERVICE wikibase:label { bd:serviceParam wikibase:language "$lang,es,en". }
            } GROUP BY ?kind ?item ?itemLabel ?typeLabel ?year ?es ?en ORDER BY DESC(?n) LIMIT 40
        """.trimIndent()
        val rows = JSONObject(get("https://query.wikidata.org/sparql?format=json&query=" + enc(q), "application/sparql-results+json"))
            .getJSONObject("results").getJSONArray("bindings")
        val out = LinkedHashMap<String, Related>()
        for (i in 0 until rows.length()) {
            val b = rows.getJSONObject(i)
            fun v(k: String) = b.optJSONObject(k)?.optString("value")?.takeIf { it.isNotBlank() }
            val label = v("itemLabel") ?: continue
            if (Regex("^Q\\d+$").matches(label)) continue
            val item = v("item") ?: continue
            if (out.containsKey(item)) continue
            out[item] = Related(v("kind") ?: "autor", label, v("typeLabel"), v("year")?.toIntOrNull(), v("es") ?: v("en"))
        }
        return out.values.take(14)
    }

    private fun encode(f: Found): JSONObject = JSONObject()
        .put("q", JSONArray(f.quotes)).put("qu", f.quotesUrl ?: JSONObject.NULL)
        .put("r", JSONArray().apply {
            f.related.forEach { put(JSONObject().put("k", it.kind).put("l", it.label).put("ty", it.type ?: JSONObject.NULL).put("y", it.year ?: JSONObject.NULL).put("u", it.url ?: JSONObject.NULL)) }
        })

    private fun decode(j: JSONObject): Found {
        val q = j.optJSONArray("q") ?: JSONArray()
        val r = j.optJSONArray("r") ?: JSONArray()
        return Found(
            (0 until q.length()).map { q.getString(it) },
            j.optString("qu").takeIf { it.isNotBlank() && it != "null" },
            (0 until r.length()).map { r.getJSONObject(it) }.map {
                Related(it.optString("k"), it.optString("l"), it.optString("ty").takeIf { s -> s.isNotBlank() && s != "null" },
                    it.optInt("y").takeIf { y -> y > 0 }, it.optString("u").takeIf { s -> s.isNotBlank() && s != "null" })
            },
        )
    }
}
