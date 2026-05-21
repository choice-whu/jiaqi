package com.example.dateapp.backend.services

import com.example.dateapp.backend.config.AppConfig
import com.google.gson.annotations.SerializedName
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import com.google.gson.Gson

class AmapHttpService(
    private val httpClient: HttpClient,
    private val gson: Gson = Gson()
) {
    private val baseUrl = "https://restapi.amap.com/"

    suspend fun placeTextSearch(
        keywords: String,
        city: String = "武汉",
        cityLimit: Boolean = true,
        offset: Int = 10
    ): AmapPlaceSearchResponse {
        val response = httpClient.get("${baseUrl}v3/place/text") {
            parameter("keywords", keywords)
            parameter("city", city)
            parameter("citylimit", cityLimit)
            parameter("offset", offset)
            parameter("key", AppConfig.amapApiKey)
        }
        return gson.fromJson(response.bodyAsText(), AmapPlaceSearchResponse::class.java)
            ?: AmapPlaceSearchResponse()
    }

    suspend fun geocode(address: String, city: String = "武汉"): AmapGeocodeResponse {
        val response = httpClient.get("${baseUrl}v3/geocode/geo") {
            parameter("address", address)
            parameter("city", city)
            parameter("key", AppConfig.amapApiKey)
        }
        return gson.fromJson(response.bodyAsText(), AmapGeocodeResponse::class.java)
            ?: AmapGeocodeResponse()
    }
}

// ── Response models ──

data class AmapPlaceSearchResponse(
    val status: String? = null,
    val info: String? = null,
    val pois: List<AmapPoiItem>? = null
)

data class AmapPoiItem(
    val name: String? = null,
    val address: String? = null,
    val location: String? = null,
    val pname: String? = null,
    val cityname: String? = null,
    val adname: String? = null,
    val type: String? = null,
    @SerializedName("typecode") val typeCode: String? = null,
    @SerializedName("biz_type") val bizType: List<String>? = null,
    @SerializedName("business_area") val businessArea: String? = null,
    val tel: String? = null,
    val distance: String? = null
)

data class AmapGeocodeResponse(
    val status: String? = null,
    val info: String? = null,
    val geocodes: List<AmapGeocodeItem>? = null
)

data class AmapGeocodeItem(
    @SerializedName("formatted_address") val formattedAddress: String? = null,
    val location: String? = null
)
