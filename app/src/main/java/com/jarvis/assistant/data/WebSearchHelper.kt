package com.jarvis.assistant.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

object WebSearchHelper {

    suspend fun searchContext(query: String): String = withContext(Dispatchers.IO) {
        val today = LocalDate.now().format(DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale("pt", "BR")))
        val snippets = runCatching { fetchGoogleNewsRss(query) }.getOrDefault(emptyList())

        if (snippets.isEmpty()) {
            return@withContext "Data de hoje: $today. Nenhuma notícia recente encontrada para essa busca."
        }

        buildString {
            appendLine("Data de hoje: $today.")
            appendLine("Notícias e informações recentes encontradas na internet:")
            snippets.take(4).forEachIndexed { index, item ->
                appendLine("${index + 1}. $item")
            }
        }.trim()
    }

    private fun fetchGoogleNewsRss(query: String): List<String> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val host = "https://google.com"
        val urlString = "https://$host/rss/search?q=$encoded&hl=pt-BR&gl=BR&ceid=BR:pt-419"

        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5_000
            readTimeout = 5_000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Android; Mobile)")
        }

        return try {
            if (conn.responseCode !in 200..299) return emptyList()

            val factory = DocumentBuilderFactory.newInstance()
            val builder = factory.newDocumentBuilder()
            val doc = conn.inputStream.use { builder.parse(it) }
            val items = doc.getElementsByTagName("item")

            val results = mutableListOf<String>()
            for (i in 0 until minOf(items.length, 5)) {
                val el = items.item(i) as? Element ?: continue
                val title = el.getElementsByTagName("title").item(0)?.textContent?.trim().orEmpty()
                val pubDate = el.getElementsByTagName("pubDate").item(0)?.textContent?.trim().orEmpty()
                if (title.isNotBlank()) {
                    results.add(if (pubDate.isNotBlank()) "$title ($pubDate)" else title)
                }
            }
            results
        } finally {
            conn.disconnect()
        }
    }
}
