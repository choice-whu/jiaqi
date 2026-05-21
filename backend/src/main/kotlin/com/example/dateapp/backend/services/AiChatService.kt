package com.example.dateapp.backend.services

import com.example.dateapp.backend.config.AppConfig
import com.example.dateapp.core.model.ChatMessage
import com.example.dateapp.core.model.ChatRequest
import com.example.dateapp.core.model.ChatResponseFormat
import com.example.dateapp.core.model.ChatThinkingConfig
import com.google.gson.Gson
import com.google.gson.JsonParser
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import org.slf4j.LoggerFactory

data class AiChatServiceRequest(
    val systemPrompt: String? = null,
    val prompt: String,
    val maxCompletionTokens: Int,
    val model: String = AppConfig.aiDecisionModel,
    val temperature: Double = 0.08,
    val presencePenalty: Double? = null,
    val preferJsonResponseFormat: Boolean = true
)

class AiChatService(
    private val httpClient: HttpClient,
    private val gson: Gson = Gson()
) {
    private val logger = LoggerFactory.getLogger(AiChatService::class.java)

    suspend fun requestJsonContent(request: AiChatServiceRequest): String {
        val startedAt = System.currentTimeMillis()
        logger.debug("ai request model={} promptLen={} maxTokens={}", request.model, request.prompt.length, request.maxCompletionTokens)

        val body = try {
            executeRequest(request, useJsonFormat = request.preferJsonResponseFormat)
        } catch (e: AiHttpException) {
            if (e.code in setOf(400, 422) && (request.preferJsonResponseFormat || request.presencePenalty != null)) {
                logger.debug("ai retry_legacy code={}", e.code)
                executeRequest(
                    request.copy(temperature = request.temperature.coerceAtMost(0.7), presencePenalty = null),
                    useJsonFormat = false
                )
            } else throw e
        }

        logger.debug("ai elapsed={}ms bodyLen={}", System.currentTimeMillis() - startedAt, body.length)

        val content = extractMessageContent(body)
            ?: error("AI response did not contain message content: ${body.take(400)}")

        return extractJsonValue(content)
    }

    private suspend fun executeRequest(request: AiChatServiceRequest, useJsonFormat: Boolean): String {
        val messages = buildList {
            request.systemPrompt?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { add(ChatMessage(role = "system", content = it)) }
            add(ChatMessage(role = "user", content = request.prompt))
        }

        val chatRequest = ChatRequest(
            model = request.model,
            messages = messages,
            temperature = request.temperature,
            presencePenalty = request.presencePenalty,
            maxTokens = request.maxCompletionTokens,
            responseFormat = if (useJsonFormat) ChatResponseFormat(type = "json_object") else null,
            thinking = if (request.model.lowercase().startsWith("deepseek")) {
                ChatThinkingConfig(type = "disabled")
            } else null
        )

        val response = httpClient.post("${AppConfig.aiBaseUrl}v1/chat/completions") {
            header("Authorization", "Bearer ${AppConfig.aiApiKey}")
            contentType(ContentType.Application.Json)
            setBody(gson.toJson(chatRequest))
        }

        if (response.status.value !in 200..299) {
            throw AiHttpException(response.status.value, response.bodyAsText().take(400))
        }

        return response.bodyAsText()
    }

    private fun extractMessageContent(rawBody: String): String? {
        val root = JsonParser.parseString(rawBody).asJsonObject
        val choices = root.getAsJsonArray("choices") ?: return null
        val first = choices.firstOrNull()?.asJsonObject ?: return null

        first.getAsJsonObject("message")?.get("content")?.asString?.let { return it }
        first.get("text")?.asString?.let { return it }
        first.getAsJsonObject("delta")?.get("content")?.asString?.let { return it }

        return null
    }

    private fun extractJsonValue(rawContent: String): String {
        val trimmed = rawContent.trim()
        val fencedBlocks = Regex("```(?:json)?\\s*([\\s\\S]*?)\\s*```", RegexOption.IGNORE_CASE)
            .findAll(trimmed)
            .mapNotNull { it.groupValues.getOrNull(1)?.trim() }
            .toList()

        val candidates = buildList { add(trimmed); addAll(fencedBlocks) }

        return candidates.firstNotNullOfOrNull { findBalancedJson(it) }
            ?: error("AI response did not contain JSON object or array")
    }

    private fun findBalancedJson(content: String): String? {
        var start = -1
        var open = ' '; var close = ' '
        var depth = 0
        var inStr = false; var escaped = false

        for (i in content.indices) {
            val c = content[i]
            if (start == -1) {
                if (c == '{' || c == '[') { start = i; open = c; close = if (c == '{') '}' else ']'; depth = 1 }
                continue
            }
            if (escaped) { escaped = false; continue }
            when (c) {
                '\\' -> if (inStr) escaped = true
                '"' -> inStr = !inStr
                open -> if (!inStr) depth++
                close -> if (!inStr) { depth--; if (depth == 0) return content.substring(start, i + 1) }
            }
        }
        return null
    }

    private class AiHttpException(val code: Int, detail: String) :
        IllegalStateException("AI HTTP $code: $detail")
}
