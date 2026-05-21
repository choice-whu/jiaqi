package com.example.dateapp.backend

import com.example.dateapp.backend.config.AppConfig
import com.example.dateapp.backend.routes.recommendRoute
import com.example.dateapp.backend.services.AiChatService
import com.example.dateapp.backend.services.AmapHttpService
import com.example.dateapp.backend.services.RecommendService
import com.example.dateapp.backend.services.WeatherService
import com.example.dateapp.core.model.WuhanKnowledge
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.server.application.*
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.routing.*
import org.slf4j.LoggerFactory

fun main() {
    val logger = LoggerFactory.getLogger("com.example.dateapp.backend")

    val httpClient = HttpClient(CIO) {
        engine { requestTimeout = 25_000 }
    }

    val aiChatService = AiChatService(httpClient)
    val amapService = AmapHttpService(httpClient)
    val weatherService = WeatherService(httpClient)
    val cityKnowledge = WuhanKnowledge()

    val recommendService = RecommendService(
        aiChatService = aiChatService,
        amapService = amapService,
        weatherService = weatherService,
        cityKnowledge = cityKnowledge
    )

    val port = AppConfig.serverPort
    logger.info("Jiaqi backend starting on port $port")
    logger.info("AI model: ${AppConfig.aiModel} / decision: ${AppConfig.aiDecisionModel}")

    embeddedServer(Netty, port = port) {
        routing {
            recommendRoute(recommendService)
        }
    }.start(wait = true)
}
