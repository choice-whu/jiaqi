package com.example.dateapp.core.network

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST

data class BackendRecommendRequest(
    val category: String,
    val lat: Double,
    val lng: Double,
    val time: String? = null,
    val avoidNames: List<String> = emptyList(),
    val topicId: String? = null
)

data class BackendRecommendResponse(
    val card: BackendCardResult? = null,
    val candidates: List<BackendCardResult> = emptyList(),
    val traceId: String = "",
    val environment: BackendEnvironmentInfo? = null
)

data class BackendCardResult(
    val displayName: String,
    val tag: String?,
    val intro: String?,
    val distanceLabel: String,
    val distanceMeters: Int,
    val lat: Double,
    val lng: Double,
    val source: String
)

data class BackendEnvironmentInfo(
    val time: String,
    val weather: String,
    val locationLabel: String
)

interface BackendApiService {

    @POST("api/v1/recommend")
    suspend fun recommend(
        @Body request: BackendRecommendRequest
    ): Response<BackendRecommendResponse>

    @GET("health")
    suspend fun health(): Response<Map<String, String>>
}
