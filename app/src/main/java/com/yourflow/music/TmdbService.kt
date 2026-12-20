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
        val fileYear = Regex("\\b(19\\d{2}|20\\d{2})\\b").find(fileName)?.value
        val cleaned = cleanFileName(fileName)
        val query = cleaned
            .replace(Regex("\\b(19\\d{2}|20\\d{2})\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (query.length < 2) return null

        val encoded = URLEncoder.encode(query, "UTF-8")
        val yearParam = fileYear?.let { "&year=$it" }.orEmpty()
        val endpoint = URL("https://api.themoviedb.org/3/search/movie?query=$encoded&include_adult=false&language=pt-BR&page=1$yearParam")
        val connection = (endpoint.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
        }
        try {
            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                val details = runCatching { connection.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()
                throw IllegalStateException("TMDB respondeu HTTP $responseCode" + if (details.isNullOrBlank()) "" else ": $details")
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val results = JSONObject(body).optJSONArray("results") ?: return null

            var bestTitle: TmdbMovieMatch? = null
            var bestTitleScore = 0.0
            var bestPoster: TmdbMovieMatch? = null
            var bestPosterScore = 0.0

            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val title = item.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: continue
                val originalTitle = item.optString("original_title")
                val releaseDate = item.optString("release_date")
                val resultYear = releaseDate.take(4).toIntOrNull()
                if (fileYear != null && resultYear != null && fileYear.toInt() != resultYear) continue

                val score = maxOf(similarity(query, title), similarity(query, originalTitle))
                val adjustedScore = if (fileYear != null && resultYear != null) (score + 0.08).coerceAtMost(1.0) else score
                if (adjustedScore > bestTitleScore) {
                    bestTitleScore = adjustedScore
                    bestTitle = TmdbMovieMatch(title, null)
                }

                val posterPath = item.optString("poster_path")
                    .takeIf { it.isNotBlank() && it != "null" }
                if (posterPath != null && adjustedScore > bestPosterScore) {
                    bestPosterScore = adjustedScore
                    bestPoster = TmdbMovieMatch(
                        title = title,
                        posterUrl = "https://image.tmdb.org/t/p/w500$posterPath"
                    )
                }
            }

            // Prefer a result with artwork when its title score is close to the best title match.
            if (bestPoster != null && bestPosterScore >= 0.72 &&
                bestPosterScore >= bestTitleScore - 0.10) return bestPoster

            return bestTitle?.takeIf { bestTitleScore >= 0.72 }
        } finally {
            connection.disconnect()
        }
    }

    private fun cleanFileName(value: String): String {
        return value.substringBeforeLast('.', value)
            .replace(Regex("\\[[^]]*]"), " ")
            .replace(Regex("\\((?=[^)]*(?:1080p|720p|2160p|4k|bluray|webrip|x26[45]))[^)]*\\)", RegexOption.IGNORE_CASE), " ")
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
        if (left.startsWith(right) || right.startsWith(left)) {
            val shorter = minOf(left.length, right.length).toDouble()
            val longer = maxOf(left.length, right.length).toDouble()
            if (shorter / longer >= 0.75) return 0.88
        }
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
