package dev.arrhub.auth

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

interface CredentialStore {
    /** Saved Radarr/Sonarr servers. Empty map = logged out (or nothing to browse), show SetupScreen. */
    val configs: Flow<Map<ArrService, ServerConfig>>
    /** Every saved server, Prowlarr included. For setup and backups. */
    val allConfigs: Flow<Map<ArrService, ServerConfig>>
    /** The optional Prowlarr server, or null when it isn't set up. */
    val prowlarr: Flow<ServerConfig?>
    suspend fun save(config: ServerConfig)
    suspend fun clear(service: ArrService)
    /** Log out: wipes every saved server and the encryption key. */
    suspend fun clearAll()
}

private val Context.credentialDataStore: DataStore<Preferences> by preferencesDataStore(name = "arrhub_credentials")

/**
 * Stays logged in across app restarts and reboots until [clearAll] is called.
 * All servers are stored as one AES-GCM encrypted JSON blob in DataStore; the key is in the Keystore.
 */
class EncryptedCredentialStore(context: Context) : CredentialStore {

    private val dataStore = context.applicationContext.credentialDataStore
    private val cipher = KeystoreCipher()
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(ServerConfig.serializer())

    override val allConfigs: Flow<Map<ArrService, ServerConfig>> =
        dataStore.data
            .map { prefs -> decode(prefs[BLOB]) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)

    override val configs: Flow<Map<ArrService, ServerConfig>> =
        allConfigs.map { all -> all.filterKeys { it.isLibrary } }.distinctUntilChanged()

    override val prowlarr: Flow<ServerConfig?> =
        allConfigs.map { it[ArrService.PROWLARR] }.distinctUntilChanged()

    override suspend fun save(config: ServerConfig) = update { it + (config.service to config) }

    override suspend fun clear(service: ArrService) = update { it - service }

    override suspend fun clearAll() {
        dataStore.edit { it.clear() }
        cipher.deleteKey()
        dev.arrhub.api.LastSeen.clear()
    }

    private suspend fun update(change: (Map<ArrService, ServerConfig>) -> Map<ArrService, ServerConfig>) {
        dataStore.edit { prefs ->
            val next = change(decode(prefs[BLOB]))
            if (next.isEmpty()) prefs.remove(BLOB) else prefs[BLOB] = encode(next)
        }
    }

    private fun encode(map: Map<ArrService, ServerConfig>): String {
        val plain = json.encodeToString(serializer, map.values.toList()).encodeToByteArray()
        return Base64.encodeToString(cipher.encrypt(plain), Base64.NO_WRAP)
    }

    /**
     * If the blob can't be decrypted (key wiped by the OS, e.g. after a device restore),
     * we treat it as logged out rather than crash; the user just sets up again.
     */
    private fun decode(blob: String?): Map<ArrService, ServerConfig> {
        if (blob.isNullOrEmpty()) return emptyMap()
        return runCatching {
            val plain = cipher.decrypt(Base64.decode(blob, Base64.NO_WRAP)).decodeToString()
            json.decodeFromString(serializer, plain).associateBy { it.service }
        }.getOrDefault(emptyMap())
    }

    suspend fun current(): Map<ArrService, ServerConfig> = allConfigs.first()

    private companion object {
        val BLOB = stringPreferencesKey("servers_v1")
    }
}
