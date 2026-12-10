package com.tonpseudo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder

/**
 * Provider Internet Archive (archive.org), à partir de son API publique :
 *  - recherche / catalogue : https://archive.org/advancedsearch.php
 *  - fiche + fichiers      : https://archive.org/metadata/{identifiant}
 *  - vidéo                 : https://archive.org/download/{identifiant}/{fichier}
 *  - affiche               : https://archive.org/services/img/{identifiant}
 *
 * Une fiche avec une seule vidéo devient un film ; avec plusieurs vidéos,
 * elle devient une série (une vidéo = un épisode).
 */
class ArchiveProvider : MainAPI() {

    override var mainUrl = "https://archive.org"
    override var name = "Internet Archive"
    override var lang = "fr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Cartoon)

    // ------------------------------------------------------------------
    //  Catalogue : chaque rangée = une requête de recherche Archive.
    //  Tu peux en ajouter : "collection:xxx" ou "subject:(western)"…
    // ------------------------------------------------------------------
    override val mainPage = mainPageOf(
        "collection:feature_films AND language:(French OR fre OR Français)" to "Films en français",
        "collection:feature_films" to "Longs métrages",
        "collection:animationandcartoons" to "Dessins animés",
        "collection:classic_tv" to "Séries TV classiques",
        "collection:silent_films" to "Cinéma muet",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = advancedSearch(request.data, page)
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    // ------------------------------------------------------------------
    //  Recherche
    // ------------------------------------------------------------------
    override suspend fun search(query: String): List<SearchResponse> =
        advancedSearch("title:(${query.trim()})", 1)

    private suspend fun advancedSearch(q: String, page: Int): List<SearchResponse> {
        val url = "$mainUrl/advancedsearch.php" +
            "?q=${enc("($q) AND mediatype:movies")}" +
            "&fl%5B%5D=identifier&fl%5B%5D=title" +
            "&sort%5B%5D=${enc("downloads desc")}" +
            "&rows=40&page=$page&output=json"
        val docs = JSONObject(app.get(url).text)
            .getJSONObject("response")
            .getJSONArray("docs")

        return (0 until docs.length()).map { i ->
            val d = docs.getJSONObject(i)
            val id = d.getString("identifier")
            newMovieSearchResponse(d.str("title") ?: id, "$mainUrl/details/$id", TvType.Movie) {
                posterUrl = "$mainUrl/services/img/$id"
            }
        }
    }

    // ------------------------------------------------------------------
    //  Fiche (film ou série)
    // ------------------------------------------------------------------
    override suspend fun load(url: String): LoadResponse {
        val id = url.substringAfter("/details/").substringBefore("/").substringBefore("?")
        val meta = getMetadata(id)
        val m = meta.getJSONObject("metadata")

        val title = m.str("title") ?: id
        val poster = "$mainUrl/services/img/$id"
        val plot = m.str("description")?.let { Jsoup.parse(it).text() }
        val year = (m.str("year") ?: m.str("date"))?.take(4)?.toIntOrNull()
        val tags = m.str("subject")?.split(";", ",")?.map { it.trim() }?.filter { it.isNotEmpty() }

        val videos = videoFiles(meta.getJSONArray("files"))
            .filter { it.optString("source") == "original" }
            .ifEmpty { videoFiles(meta.getJSONArray("files")) }
            .sortedBy { it.getString("name") }

        if (videos.size <= 1) {
            // Film : data = identifiant seul → loadLinks proposera toutes les versions
            return newMovieLoadResponse(title, url, TvType.Movie, id) {
                posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = tags
            }
        }

        // Série : un épisode par vidéo originale. data = "identifiant|fichier"
        val episodes = videos.mapIndexed { index, f ->
            val fileName = f.getString("name")
            newEpisode("$id|$fileName") {
                name = f.str("title") ?: fileName.substringAfterLast("/").substringBeforeLast(".")
                episode = index + 1
                posterUrl = poster
            }
        }
        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            posterUrl = poster
            this.plot = plot
            this.year = year
            this.tags = tags
        }
    }

    // ------------------------------------------------------------------
    //  Liens vidéo + sous-titres
    // ------------------------------------------------------------------
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val id = data.substringBefore("|")
        val target = data.substringAfter("|", "")     // vide = film
        val files = getMetadata(id).getJSONArray("files")

        // Vidéos : l'original + ses conversions (MP4 h.264, 512Kb, Ogg…)
        val links = videoFiles(files).filter { f ->
            target.isEmpty() ||
                f.getString("name") == target ||
                f.optString("original") == target
        }
        links.forEach { f ->
            val format = f.optString("format", "Vidéo")
            callback(
                newExtractorLink(
                    source = name,
                    name = "$name - $format",
                    url = downloadUrl(id, f.getString("name")),
                ) {
                    referer = mainUrl
                    quality = f.optString("height").toIntOrNull() ?: Qualities.Unknown.value
                }
            )
        }

        // Sous-titres .srt / .vtt présents dans la fiche
        val base = target.substringBeforeLast(".")
        allFiles(files)
            .filter { Regex("""\.(srt|vtt)$""", RegexOption.IGNORE_CASE).containsMatchIn(it.getString("name")) }
            .filter { target.isEmpty() || it.getString("name").startsWith(base) }
            .forEach { f ->
                val fileName = f.getString("name")
                val lang = Regex("""[._-](fr|fre|french|en|eng|english)[._-]""", RegexOption.IGNORE_CASE)
                    .find(fileName)?.groupValues?.get(1) ?: fileName.substringAfterLast("/")
                subtitleCallback(SubtitleFile(lang, downloadUrl(id, fileName)))
            }

        return links.isNotEmpty()
    }

    // ------------------------------------------------------------------
    //  Utilitaires
    // ------------------------------------------------------------------
    private val videoExt = Regex("""\.(mp4|m4v|mkv|webm|ogv|avi|mpeg|mpg)$""", RegexOption.IGNORE_CASE)

    private suspend fun getMetadata(id: String) = JSONObject(app.get("$mainUrl/metadata/$id").text)

    private fun allFiles(files: JSONArray) = (0 until files.length()).map { files.getJSONObject(it) }

    private fun videoFiles(files: JSONArray) =
        allFiles(files).filter { videoExt.containsMatchIn(it.getString("name")) }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Encode chaque segment du chemin (espaces, accents…) sans toucher aux "/". */
    private fun downloadUrl(id: String, fileName: String) =
        "$mainUrl/download/$id/" + fileName.split("/").joinToString("/") { enc(it).replace("+", "%20") }

    /** Les champs Archive peuvent être une chaîne OU un tableau : on gère les deux. */
    private fun JSONObject.str(key: String): String? = when (val v = opt(key)) {
        null, JSONObject.NULL -> null
        is JSONArray -> (0 until v.length()).joinToString("; ") { v.optString(it) }.ifBlank { null }
        else -> v.toString().ifBlank { null }
    }
}
