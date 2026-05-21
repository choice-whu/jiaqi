package com.example.dateapp.core.model

// ── Route & POI ──

data class RouteTargetRequest(
    val title: String,
    val category: String,
    val displayLocation: String?,
    val searchKeyword: String?,
    val latitude: Double?,
    val longitude: Double?,
    val sourceLabel: String,
    val tag: String?
)

enum class RouteTransportMode(val label: String, val emoji: String) {
    WALK("步行", "🚶"),
    DRIVE("打车", "🚕")
}

data class TimelineRoutePlan(
    val title: String,
    val category: String,
    val sourceLabel: String,
    val tag: String?,
    val originLabel: String,
    val destinationLabel: String,
    val transportMode: RouteTransportMode,
    val durationMinutes: Int,
    val durationLabel: String,
    val distanceMeters: Int,
    val distanceLabel: String,
    val arrivalLabel: String,
    val previewImageUrl: String?,
    val sourceBadge: String,
    val originLatitude: Double,
    val originLongitude: Double,
    val destinationLatitude: Double,
    val destinationLongitude: Double
)

data class NearbyMallContext(
    val name: String,
    val distanceMeters: Int,
    val label: String
)

data class DecisionPoiCandidate(
    val displayName: String,
    val routeLabel: String,
    val routeKeyword: String,
    val category: String,
    val tag: String?,
    val typeDescription: String?,
    val address: String?,
    val latitude: Double,
    val longitude: Double,
    val directDistanceMeters: Int,
    val distanceLabel: String,
    val isOpenNow: Boolean?,
    val openingHours: String?,
    val source: String = "amap_sdk_poi"
)

data class RouteResolvedPlace(
    val label: String,
    val latitude: Double,
    val longitude: Double,
    val resolutionSource: String,
    val directDistanceMeters: Int,
    val isOpenNow: Boolean? = null,
    val openingHours: String? = null
)

// ── Environment ──

data class DecisionEnvironmentSnapshot(
    val currentTime: java.time.ZonedDateTime,
    val currentTimeLabel: String,
    val weatherCondition: String,
    val userLocationLabel: String,
    val latitude: Double,
    val longitude: Double,
    val locationSource: String,
    val weatherSource: String
)

data class UserLocationSnapshot(
    val label: String,
    val latitude: Double,
    val longitude: Double,
    val source: String
)

// ── Place Resolution ──

enum class PlaceConfidence { HIGH, MEDIUM, LOW, UNRESOLVED }

data class ResolvedPlace(
    val displayName: String,
    val routeKeyword: String,
    val latitude: Double?,
    val longitude: Double?,
    val directDistanceMeters: Int?,
    val distanceLabel: String?,
    val confidence: PlaceConfidence,
    val source: String,
    val isSuspiciousDistanceMismatch: Boolean,
    val isOpenNow: Boolean? = null,
    val openingHours: String? = null
)

// ── Location ──

data class LocationCoordinate(
    val latitude: Double,
    val longitude: Double,
    val label: String? = null,
    val accuracyMeters: Float? = null,
    val locationType: Int? = null
)
