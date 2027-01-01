package dev.arrhub.api

import dev.arrhub.auth.ServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class ArrApiException(val code: Int, message: String, val body: String = "") : IOException(message)

val ArrJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
    isLenient = true
}

/** Shared OkHttp client. Every request carries the X-Api-Key header of its server. */
object ArrHttp {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .dns(ServerNames)
        .apply { with(ServerTrust) { trustOwnServers() } }
        .build()

    /** For calls the server answers slowly, such as a release search across every indexer. */
    private val slowClient: OkHttpClient by lazy { client.newBuilder().readTimeout(150, TimeUnit.SECONDS).build() }

    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

    fun url(config: ServerConfig, path: String, query: Map<String, String> = emptyMap()): HttpUrl {
        val base = config.baseUrl.trimEnd('/')
        val builder = "$base/api/${config.service.apiVersion}/${path.trimStart('/')}".toHttpUrl().newBuilder()
        query.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        return builder.build()
    }

    suspend fun get(config: ServerConfig, path: String, query: Map<String, String> = emptyMap()): JsonElement =
        call(config, Request.Builder().url(url(config, path, query)).get())

    suspend fun getSlow(config: ServerConfig, path: String, query: Map<String, String> = emptyMap()): JsonElement =
        call(config, Request.Builder().url(url(config, path, query)).get(), slowClient)

    suspend fun getUrl(config: ServerConfig, url: HttpUrl): JsonElement =
        call(config, Request.Builder().url(url).get())

    suspend fun postUrl(config: ServerConfig, url: HttpUrl, body: JsonElement): JsonElement =
        call(config, Request.Builder().url(url).post(body.toString().toRequestBody(JSON_TYPE)), slowClient)

    suspend fun post(config: ServerConfig, path: String, body: JsonElement, query: Map<String, String> = emptyMap()): JsonElement =
        call(config, Request.Builder().url(url(config, path, query)).post(body.toString().toRequestBody(JSON_TYPE)))

    suspend fun put(config: ServerConfig, path: String, body: JsonElement, query: Map<String, String> = emptyMap()): JsonElement =
        call(config, Request.Builder().url(url(config, path, query)).put(body.toString().toRequestBody(JSON_TYPE)))

    suspend fun delete(config: ServerConfig, path: String, query: Map<String, String> = emptyMap()): JsonElement =
        call(config, Request.Builder().url(url(config, path, query)).delete())

    private fun own(text: String): String? =
        runCatching { ((ArrJson.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject)["error"] as kotlinx.serialization.json.JsonPrimitive).content }.getOrNull()?.takeIf { it.isNotBlank() }

    /** A question to Plundarr Server with a Jellyfin sign-in in place of a key. */
    suspend fun ask(url: HttpUrl, authorization: String): JsonElement = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(url).header("Authorization", authorization).post("{}".toRequestBody(JSON_TYPE)).build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw ArrApiException(resp.code, own(text) ?: "Server answered ${resp.code}", text)
            ArrJson.parseToJsonElement(text)
        }
    }

    private suspend fun call(config: ServerConfig, builder: Request.Builder, http: OkHttpClient = client): JsonElement =
        withContext(Dispatchers.IO) {
            val request = builder
                .header("X-Api-Key", config.apiKey)
                .header("Accept", "application/json")
                .build()
            http.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val msg = when (resp.code) {
                        401 -> "The API key was rejected (401). Check it in Settings."
                        404 -> "Not found (404). Check the address, port and URL base."
                        // Plundarr Server says in words what an account can't do.
                        else -> own(text)?.takeIf { resp.code == 403 || resp.code == 429 } ?: "Server answered ${resp.code}: ${text.take(300)}"
                    }
                    throw ArrApiException(resp.code, msg, text)
                }
                if (text.isBlank()) kotlinx.serialization.json.JsonNull else ArrJson.parseToJsonElement(text)
            }
        }
}
