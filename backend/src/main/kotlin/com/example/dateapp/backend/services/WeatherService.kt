package com.example.dateapp.backend.services

import com.google.gson.annotations.SerializedName
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import com.google.gson.Gson

class WeatherService(
    private val httpClient: HttpClient,
    private val gson: Gson = Gson()
) {
    private val baseUrl = "https://api.open-meteo.com/"

    suspend fun getCurrentWeather(latitude: Double, longitude: Double): WeatherSnapshot {
        val response = httpClient.get("${baseUrl}v1/forecast") {
            parameter("latitude", latitude)
            parameter("longitude", longitude)
            parameter("current", "temperature_2m,weather_code,is_day,precipitation,rain,showers,snowfall")
            parameter("timezone", "auto")
        }
        val body = gson.fromJson(response.bodyAsText(), WeatherResponse::class.java)
        val current = body?.current ?: return WeatherSnapshot(
            description = "天气未知",
            temperature = null,
            weatherCode = -1,
            isRainy = false
        )

        val code = current.weatherCode ?: -1
        val temp = current.temperature
        val desc = buildWeatherDescription(code, temp, current.precipitation, current.rain, current.showers, current.snowfall)

        return WeatherSnapshot(
            description = desc,
            temperature = temp,
            weatherCode = code,
            isRainy = desc.contains("雨") || desc.contains("rain", ignoreCase = true)
        )
    }

    private fun buildWeatherDescription(
        code: Int, temp: Double?, precip: Double?, rain: Double?, showers: Double?, snow: Double?
    ): String {
        val text = when (code) {
            0 -> "晴朗"; 1 -> "大致晴"; 2 -> "多云"; 3 -> "阴天"
            45, 48 -> "有雾"; 51, 53, 55 -> "毛毛雨"; 56, 57 -> "冻雨"
            61, 63, 65 -> "下雨"; 66, 67 -> "强降雨"
            71, 73, 75 -> "下雪"; 77 -> "雪粒"
            80, 81, 82 -> "阵雨"; 85, 86 -> "阵雪"
            95 -> "雷阵雨"; 96, 99 -> "强雷阵雨"
            else -> "天气平稳"
        }
        val parts = mutableListOf<String>()
        temp?.let { parts.add("$text ${"%.1f".format(it)}°C") } ?: parts.add(text)
        val maxPrecip = listOfNotNull(precip, rain, showers, snow).maxOrNull() ?: 0.0
        if (maxPrecip >= 0.1) parts.add("降水 ${"%.1f".format(maxPrecip)}mm")
        temp?.let {
            when { it >= 35.0 -> parts.add("高温"); it >= 30.0 -> parts.add("偏热"); it <= 5.0 -> parts.add("低温"); it <= 12.0 -> parts.add("偏冷") }
        }
        return parts.joinToString(" · ")
    }

    data class WeatherSnapshot(
        val description: String,
        val temperature: Double?,
        val weatherCode: Int,
        val isRainy: Boolean
    )

    data class WeatherResponse(val current: WeatherCurrent? = null)

    data class WeatherCurrent(
        val time: String? = null,
        @SerializedName("temperature_2m") val temperature: Double? = null,
        @SerializedName("weather_code") val weatherCode: Int? = null,
        @SerializedName("is_day") val isDay: Int? = null,
        val precipitation: Double? = null,
        val rain: Double? = null,
        val showers: Double? = null,
        val snowfall: Double? = null
    )
}
