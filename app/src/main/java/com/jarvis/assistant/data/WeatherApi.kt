package com.jarvis.assistant.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Categoria visual do clima (a UI escolhe o ícone a partir dela). */
enum class WeatherKind { CLEAR, PARTLY_CLOUDY, CLOUDY, FOG, DRIZZLE, RAIN, SNOW, THUNDERSTORM }

data class WeatherReport(
    val temperature: Double,
    val todayMax: Double,
    val todayMin: Double,
    /** Maior probabilidade de chuva de hoje, 0..100. Null se a API não informou. */
    val rainProbability: Int?,
    val weatherCode: Int,
    val isDay: Boolean,
    val kind: WeatherKind,
    /** Frase que combina com "com ...": "céu limpo", "chuva fraca", "trovoadas"... */
    val condition: String,
) {
    /** Para o card: "Céu limpo", "Chuva fraca"... */
    val conditionTitle: String
        get() = condition.replaceFirstChar { it.uppercase() }

    /** Texto falado pelo Jarvis no passo 3 da rotina. */
    fun spokenSummary(city: String): String {
        val place = city.trim().ifEmpty { "a sua região" }
        val rain = when (val p = rainProbability) {
            null -> "Não consegui obter a chance de chuva para hoje."
            else -> when {
                p <= 10 -> "Não deve chover hoje."
                p < 40 -> "A chance de chuva hoje é baixa, de $p por cento."
                p < 70 -> "Há chance de chuva hoje, de $p por cento. Vale levar um guarda-chuva."
                else -> "A chance de chuva hoje é alta, de $p por cento. Leve um guarda-chuva."
            }
        }
        return "Agora faz ${spokenDegrees(temperature)} em $place, com $condition. $rain"
    }

    companion object {
        fun spokenDegrees(value: Double): String {
            val n = value.roundToInt()
            return when {
                n == 1 -> "1 grau"
                n == -1 -> "menos 1 grau"
                n < 0 -> "menos ${abs(n)} graus"
                else -> "$n graus"
            }
        }
    }
}

data class GeoResult(
    val name: String,
    val region: String,
    val country: String,
    val latitude: Double,
    val longitude: Double,
) {
    val label: String
        get() = listOf(name, region, country).filter { it.isNotBlank() }.distinct().joinToString(", ")
}

/**
 * Open-Meteo: gratuita, sem chave de API e sem cadastro.
 *  - previsão:  https://api.open-meteo.com/v1/forecast
 *  - geocoding: https://geocoding-api.open-meteo.com/v1/search
 */
object WeatherApi {

    private const val FORECAST_URL = "https://api.open-meteo.com/v1/forecast"
    private const val GEOCODING_URL = "https://geocoding-api.open-meteo.com/v1/search"

    suspend fun fetch(latitude: Double, longitude: Double): Result<WeatherReport> =
        withContext(Dispatchers.IO) {
            attempt {
                val url = String.format(
                    Locale.US,
                    "%s?latitude=%.4f&longitude=%.4f" +
                        "&current=temperature_2m,weather_code,is_day" +
                        "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                        "&timezone=auto&forecast_days=1",
                    FORECAST_URL, latitude, longitude
                )
                parseForecast(JSONObject(httpGet(url)))
            }
        }

    /** Procura cidades pelo nome (para preencher cidade + coordenadas nas configurações). */
    suspend fun searchCity(name: String): Result<List<GeoResult>> =
        withContext(Dispatchers.IO) {
            attempt {
                val query = name.trim()
                if (query.length < 2) return@attempt emptyList()
                val url = "$GEOCODING_URL?name=${URLEncoder.encode(query, "UTF-8")}&count=5&language=pt&format=json"
                val results = JSONObject(httpGet(url)).optJSONArray("results") ?: return@attempt emptyList()
                (0 until results.length()).map { i ->
                    val r = results.getJSONObject(i)
                    GeoResult(
                        name = r.optString("name"),
                        region = r.optString("admin1"),
                        country = r.optString("country"),
                        latitude = r.getDouble("latitude"),
                        longitude = r.getDouble("longitude"),
                    )
                }
            }
        }

    // ------------------------------------------------------------------
    private fun parseForecast(json: JSONObject): WeatherReport {
        val current = json.getJSONObject("current")
        val daily = json.getJSONObject("daily")

        val code = current.getInt("weather_code")
        val rainArray = daily.optJSONArray("precipitation_probability_max")
        val rain = if (rainArray != null && rainArray.length() > 0 && !rainArray.isNull(0)) rainArray.getInt(0) else null

        return WeatherReport(
            temperature = current.getDouble("temperature_2m"),
            todayMax = daily.getJSONArray("temperature_2m_max").getDouble(0),
            todayMin = daily.getJSONArray("temperature_2m_min").getDouble(0),
            rainProbability = rain,
            weatherCode = code,
            isDay = current.optInt("is_day", 1) == 1,
            kind = kindOf(code),
            condition = conditionOf(code),
        )
    }

    /** Códigos WMO usados pela Open-Meteo. */
    private fun kindOf(code: Int): WeatherKind = when (code) {
        0 -> WeatherKind.CLEAR
        1, 2 -> WeatherKind.PARTLY_CLOUDY
        3 -> WeatherKind.CLOUDY
        45, 48 -> WeatherKind.FOG
        51, 53, 55, 56, 57 -> WeatherKind.DRIZZLE
        61, 63, 65, 66, 67, 80, 81, 82 -> WeatherKind.RAIN
        71, 73, 75, 77, 85, 86 -> WeatherKind.SNOW
        95, 96, 99 -> WeatherKind.THUNDERSTORM
        else -> WeatherKind.CLOUDY
    }

    private fun conditionOf(code: Int): String = when (code) {
        0 -> "céu limpo"
        1 -> "céu quase limpo"
        2 -> "céu parcialmente nublado"
        3 -> "céu nublado"
        45, 48 -> "neblina"
        51 -> "garoa fraca"
        53 -> "garoa"
        55 -> "garoa forte"
        56, 57 -> "garoa congelante"
        61 -> "chuva fraca"
        63 -> "chuva moderada"
        65 -> "chuva forte"
        66, 67 -> "chuva congelante"
        71 -> "neve fraca"
        73 -> "neve"
        75 -> "neve forte"
        77 -> "grãos de neve"
        80 -> "pancadas de chuva fracas"
        81 -> "pancadas de chuva"
        82 -> "pancadas de chuva fortes"
        85, 86 -> "pancadas de neve"
        95 -> "trovoadas"
        96, 99 -> "trovoadas com granizo"
        else -> "tempo instável"
    }

    private fun httpGet(urlString: String): String {
        val conn = URL(urlString).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 8_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "JarvisAssistant/1.0")
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Open-Meteo respondeu HTTP $code")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /** Executa [block] até 2 vezes (rede móvel falha à toa) sem engolir cancelamento. */
    private fun <T> attempt(block: () -> T): Result<T> {
        var last: Exception? = null
        repeat(2) {
            try {
                return Result.success(block())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        return Result.failure(last ?: IOException("Falha desconhecida ao consultar a Open-Meteo."))
    }
}
