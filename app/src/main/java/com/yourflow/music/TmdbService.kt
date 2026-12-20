package com.yourflow.music

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.net.URL
import java.text.Normalizer
import java.util.Locale

data class TmdbMovieMatch(
    val title: String,
    val posterUrl: String?
)

object TmdbService {
    fun findMovie(apiKey: String, fileName: String): TmdbMovieMatch? {
        val cleaned = cleanFileName(fileName)
        if (cleaned.isBlank()) return null
        val fileYear = Regex("\\b(19\\d{2}|20\\d{2})\\b").find(fileName)?.value
        val query = cleaned.replace(Regex("\\b(19\\d{2}|20\\d{2})\\b"), "").trim()
        if (query.length < 2) return null

        val encoded = URLEncoder.encode(query, "UTF-8")
        val yearParam = fileYear?.let { "&year=$it" }.orEmpty()
        val endpoint = URL("https://api.themoviedb.org/3/search/movie?query=$encoded&include_adult=false&language=pt-BR&page=1$yearParam")
        val connection = (endpoint.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 10000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $apiKey")
        }
        try {
            if (connection.responseCode !in 200..299) {
                val code = connection.responseCode
                val details = runCatching { connection.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()
                throw IllegalStateException("TMDB respondeu HTTP $code" + if (details.isNullOrBlank()) "" else ": $details")
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val results = JSONObject(body).optJSONArray("results") ?: return null
            var best: TmdbMovieMatch? = null
            var bestScore = 0.0
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val title = item.optString("title").takeIf { it.isNotBlank() } ?: continue
                val originalTitle = item.optString("original_title")
                val releaseDate = item.optString("release_date")
                val resultYear = releaseDate.take(4).toIntOrNull()
                if (fileYear != null && resultYear != null && fileYear.toInt() != resultYear) continue
                val score = maxOf(similarity(query, title), similarity(query, originalTitle))
                val adjusted = if (fileYear != null && resultYear != null) score + 0.08 else score
                if (adjusted > bestScore) {
                    bestScore = adjusted
                    val posterPath = item.optString("poster_path").takeIf { it.isNotBlank() && it != "null" }
                    best = TmdbMovieMatch(
                        title = title,
                        posterUrl = posterPath?.let { "https://image.tmdb.org/t/p/w500$it" }
                    )
                }
            }
            return best?.takeIf { bestScore >= 0.72 }
        } finally {
            connection.disconnect()
        }
    }

    private fun cleanFileName(value: String): String {
        return value.substringBeforeLast('.', value)
            .replace(Regex("\\[[^]]*]|\\([^)]*\\)"), " ")
            .replace(Regex("(?i)\\b(1080p|720p|2160p|4k|8k|bluray|blu[ -]?ray|web[ -]?dl|webrip|hdrip|x264|x265|h264|h265|hevc|aac|dublado|legendado|dual audio)\\b"), " ")
            .replace(Regex("[._-]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun similarity(a: String, b: String): Double {
        val left = normalize(a)
        val right = normalize(b)
        if (left.isBlank() || right.isBlank()) return 0.0
        if (left == right) return 1.0
        val leftWords = left.split(' ').filter { it.length > 1 }.toSet()
        val rightWords = right.split(' ').filter { it.length > 1 }.toSet()
        if (leftWords.isEmpty() || rightWords.isEmpty()) return 0.0
        val intersection = leftWords.intersect(rightWords).size.toDouble()
        val union = leftWords.union(rightWords).size.toDouble()
        return intersection / union
    }

    private fun normalize(value: String): String {
        return Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
