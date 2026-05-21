package com.example.dateapp.backend.config

/**
 * Application configuration read from system properties (set via local.properties in Gradle).
 */
object AppConfig {
    val aiBaseUrl: String by lazy {
        requireNotNull(System.getProperty("ai.baseUrl")) { "ai.baseUrl not set" }
            .trimEnd('/') + "/"
    }
    val aiApiKey: String by lazy {
        requireNotNull(System.getProperty("ai.apiKey")) { "ai.apiKey not set" }
    }
    val aiModel: String by lazy {
        System.getProperty("ai.model") ?: "deepseek-v4-flash"
    }
    val aiDecisionModel: String by lazy {
        System.getProperty("ai.decisionModel") ?: "deepseek-v4-flash"
    }
    val amapApiKey: String by lazy {
        requireNotNull(System.getProperty("amap.apiKey")) { "amap.apiKey not set" }
    }
    val serverPort: Int by lazy {
        System.getProperty("server.port")?.toIntOrNull() ?: 8080
    }
}
