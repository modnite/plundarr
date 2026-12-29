package dev.arrhub.jellyfin

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.arrhub.auth.KeystoreCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

interface JellyfinStore {
    /** null = Jellyfin not set up (the default). */
    val config: Flow<JellyfinConfig?>
    suspend fun save(config: JellyfinConfig)
    /** Forget Jellyfin and wipe its encryption key. */
    suspend fun clear()
    suspend fun current(): JellyfinConfig? = config.first()
}

private val Context.jellyfinDataStore: DataStore<Preferences> by preferencesDataStore(name = "arrhub_jellyfin")

/** Same scheme as the Radarr/Sonarr store (Keystore AES-GCM + DataStore), with its own key and file. */
class EncryptedJellyfinStore(context: Context) : JellyfinStore {
    private val dataStore = context.applicationContext.jellyfinDataStore
    private val cipher = KeystoreCipher("arrhub_jellyfin_v1")
    private val json = Json { ignoreUnknownKeys = true }

    override val config: Flow<JellyfinConfig?> =
        dataStore.data.map { decode(it[BLOB]) }.distinctUntilChanged().flowOn(Dispatchers.IO)

    override suspend fun save(config: JellyfinConfig) {
        val plain = json.encodeToString(JellyfinConfig.serializer(), config).encodeToByteArray()
        val blob = Base64.encodeToString(cipher.encrypt(plain), Base64.NO_WRAP)
        dataStore.edit { it[BLOB] = blob }
    }

    override suspend fun clear() {
        dataStore.edit { it.clear() }
        cipher.deleteKey()
        dev.arrhub.api.LastSeen.clear()
    }

    private fun decode(blob: String?): JellyfinConfig? {
        if (blob.isNullOrEmpty()) return null
        return runCatching {
            val plain = cipher.decrypt(Base64.decode(blob, Base64.NO_WRAP)).decodeToString()
            json.decodeFromString(JellyfinConfig.serializer(), plain)
        }.getOrNull()
    }

    private companion object {
        val BLOB = stringPreferencesKey("jellyfin_v1")
    }
}
