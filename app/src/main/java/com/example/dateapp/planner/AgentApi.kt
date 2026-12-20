package com.example.dateapp.planner

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.*

interface AgentApi {
    @GET("api/config") suspend fun config(): Capabilities

    @GET("api/jobs") suspend fun history(): List<Outing>

    @GET("api/jobs/{id}") suspend fun get(@Path("id") id: String): Outing

    @POST("api/jobs") suspend fun create(@Body request: CreatePlan): Outing

    @DELETE("api/jobs/{id}") suspend fun delete(@Path("id") id: String)

    @DELETE("api/jobs") suspend fun clear()

    @POST("api/jobs/{id}/feedback/{vote}")
    suspend fun vote(@Path("id") id: String, @Path("vote") vote: Int)

    @POST("api/jobs/{id}/share") suspend fun share(@Path("id") id: String): Invitation

    @DELETE("api/jobs/{id}/share") suspend fun revoke(@Path("id") id: String)

    @POST("api/shared") suspend fun resolve(@Body invitation: Invitation): SharedPlan
}

val localHosts = setOf("10.0.2.2", "localhost", "127.0.0.1")

fun serviceUrl(input: String, debug: Boolean): HttpUrl? {
    val url = input.trim().toHttpUrlOrNull() ?: return null
    if (
        url.username.isNotEmpty() ||
            url.password.isNotEmpty() ||
            url.query != null ||
            url.fragment != null ||
            url.encodedPath != "/"
    )
        return null
    return url.takeIf { it.isHttps || (debug && it.host in localHosts) }
}

private val invitePattern = Regex("[A-Za-z0-9_-]{43}")

fun inviteKey(text: String, origin: HttpUrl): String? {
    val url = text.trim().toHttpUrlOrNull() ?: return null
    if (url.newBuilder().fragment(null).build() != origin) return null
    val part = url.fragment?.takeIf { it.startsWith("invite/") } ?: return null
    return part.substringAfter('/').takeIf(invitePattern::matches)
}

// Cookie values never cross service origins, including two ports on the same host.
internal class PrivateSession(context: Context, private val origin: HttpUrl) : CookieJar {
    private val store = context.getSharedPreferences("agent_sessions", Context.MODE_PRIVATE)
    private val slot = origin.toString()
    private val alias = "jiaqi.session.v1"
    private var cookie: Cookie? = null
    private var restored = false

    private fun key(): SecretKey {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(alias, null) as? SecretKey)?.let {
            return it
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                        alias,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    private fun restore(): Cookie? {
        val bytes = Base64.decode(store.getString(slot, null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(slot.toByteArray())
        return Cookie.parse(
            origin,
            String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8),
        )
    }

    private fun persist(item: Cookie) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(slot.toByteArray())
        val bytes = cipher.iv + cipher.doFinal(item.toString().toByteArray())
        store.edit { putString(slot, Base64.encodeToString(bytes, Base64.NO_WRAP)) }
    }

    private fun same(url: HttpUrl) =
        url.host == origin.host && url.port == origin.port && url.scheme == origin.scheme

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!same(url)) return
        val item =
            cookies.firstOrNull {
                it.hostOnly &&
                    it.matches(url) &&
                    it.name in setOf("jiaqi", "__Host-jiaqi") &&
                    invitePattern.matches(it.value)
            } ?: return
        val previous = cookie
        cookie = item
        restored = true
        if (
            item.value != previous?.value ||
                item.name != previous.name ||
                item.expiresAt - previous.expiresAt > 3_600_000L
        ) {
            runCatching { persist(item) }
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!same(url)) return emptyList()
        if (!restored) {
            cookie = runCatching { restore() }.getOrNull()
            restored = true
        }
        return listOfNotNull(
            cookie?.takeIf { it.expiresAt > System.currentTimeMillis() && it.matches(url) }
        )
    }
}

internal fun agentService(base: HttpUrl, sessions: CookieJar): AgentApi {
    val client =
        OkHttpClient.Builder()
            .cookieJar(sessions)
            .connectTimeout(6, TimeUnit.SECONDS)
            // A sleeping host may need a minute to serve the first request.
            .readTimeout(85, TimeUnit.SECONDS)
            .callTimeout(95, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("X-Jiaqi", "1").build())
            }
            .build()
    return Retrofit.Builder()
        .baseUrl(base)
        .client(client)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(AgentApi::class.java)
}
