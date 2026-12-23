package dev.arrhub.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.UnknownHostException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

@Serializable
data class SystemStatus(
    val appName: String = "",
    val instanceName: String = "",
    val version: String = "",
)

/** A failed connection test, with a message meant for the user. */
class ConnectionTestException(message: String, cause: Throwable? = null) : Exception(message, cause)

class ArrStatusClient(
    private val http: OkHttpClient = dev.arrhub.api.ArrHttp.client.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** GET {baseUrl}/api/v3/system/status (v1 for Prowlarr) with the X-Api-Key header. */
    suspend fun check(config: ServerConfig): Result<SystemStatus> = withContext(Dispatchers.IO) {
        runCatching {
            val request = try {
                Request.Builder()
                .url("${config.baseUrl}/api/${config.service.apiVersion}/system/status")
                .header("X-Api-Key", config.apiKey.trim())
                .header("Accept", "application/json")
                .build()
            } catch (e: IllegalArgumentException) {
                throw ConnectionTestException("That address isn't a valid host name or IP.", e)
            }
            try {
                http.newCall(request).execute().use { response ->
                    when (response.code) {
                        200 -> Unit
                        401, 403 -> throw ConnectionTestException("The server rejected the API key.")
                        404 -> throw ConnectionTestException(
                            "Reached a server, but not ${config.service.displayName}'s API. Check the port and URL base."
                        )
                        else -> throw ConnectionTestException("Server answered with HTTP ${response.code}.")
                    }
                    val body = response.body?.string().orEmpty()
                    val status = runCatching { json.decodeFromString(SystemStatus.serializer(), body) }
                        .getOrElse {
                            throw ConnectionTestException(
                                "Got a page that isn't ${config.service.displayName}. A login page or proxy may be in the way."
                            )
                        }
                    // Catches the common mix-up of putting Sonarr's port in the Radarr box.
                    if (status.appName.isNotBlank() &&
                        !status.appName.equals(config.service.displayName, ignoreCase = true)
                    ) {
                        throw ConnectionTestException(
                            "That address is ${status.appName}, not ${config.service.displayName}."
                        )
                    }
                    status
                }
            } catch (e: ConnectionTestException) {
                throw e
            } catch (e: UnknownHostException) {
                throw ConnectionTestException("Can't find that address. Check the host name or IP.", e)
            } catch (e: ConnectException) {
                throw ConnectionTestException("Nothing answered on that port. Check the port and that the server is reachable from this network.", e)
            } catch (e: SocketTimeoutException) {
                throw ConnectionTestException("Timed out. The port may be blocked or not forwarded.", e)
            } catch (e: SSLException) {
                throw ConnectionTestException(
                    if (config.useHttps) "HTTPS failed. The server may not use HTTPS on this port, or its certificate isn't trusted."
                    else "Secure connection error.", e
                )
            } catch (e: IOException) {
                throw ConnectionTestException("Connection failed: ${e.message ?: e.javaClass.simpleName}", e)
            }
        }
    }
}
