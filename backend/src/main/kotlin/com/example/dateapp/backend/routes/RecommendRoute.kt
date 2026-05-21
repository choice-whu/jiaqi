package com.example.dateapp.backend.routes

import com.example.dateapp.backend.services.RecommendService
import com.google.gson.Gson
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

fun Route.recommendRoute(recommendService: RecommendService) {
    post("/api/v1/recommend") {
        val body = call.receiveText()
        val gson = Gson()
        val request = gson.fromJson(body, RecommendService.RecommendRequest::class.java)
            ?: return@post call.respondText("invalid request", status = io.ktor.http.HttpStatusCode.BadRequest)

        val response = recommendService.recommend(request)
        call.respondText(gson.toJson(response), contentType = io.ktor.http.ContentType.Application.Json)
    }

    get("/health") {
        call.respondText("""{"status":"ok"}""", contentType = io.ktor.http.ContentType.Application.Json)
    }
}
