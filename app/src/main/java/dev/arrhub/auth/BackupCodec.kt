package dev.arrhub.auth

import android.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import dev.arrhub.jellyfin.JellyfinConfig
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Backups can be protected or not. Protected files are separate from the Keystore-encrypted app storage: they are encrypted with a
 * passphrase the user chooses (PBKDF2-HMAC-SHA256 -> AES-256-GCM), so they can be restored on a new
 * phone or after reinstalling. Without the passphrase the file is useless.
 */
@Serializable
private data class BackupFile(
    val format: String = FORMAT,
    val version: Int = 1,
    val encrypted: Boolean = true,
    val kdf: String? = "PBKDF2WithHmacSHA256",
    val iterations: Int = 0,
    val salt: String? = null,
    val iv: String? = null,
    val data: String? = null,
    /** Only in unprotected backups: the servers in plain JSON. */
    val servers: List<ServerConfig>? = null,
    /** Only in unprotected backups (version 2+): the optional Jellyfin remote. */
    val jellyfin: JellyfinConfig? = null,
    /** Only in unprotected backups: app settings (theme, layout, notifications). Older apps ignore it. */
    val settings: Map<String, Map<String, JsonElement>>? = null,
)

/** Version 2 plaintext inside encrypted backups. Version 1 held a bare List<ServerConfig>. */
@Serializable
private data class BackupPayload(
    val servers: List<ServerConfig> = emptyList(),
    val jellyfin: JellyfinConfig? = null,
    val settings: Map<String, Map<String, JsonElement>>? = null,
)

/** What a backup restores. [jellyfin] and [settings] are null when the backup didn't include them. */
data class BackupContents(
    val servers: List<ServerConfig>,
    val jellyfin: JellyfinConfig? = null,
    val settings: Map<String, Map<String, JsonElement>>? = null,
)

private const val FORMAT = "plundarr-backup"
/** Accepted on restore so backups made before the rename still work. */
private val KNOWN_FORMATS = setOf(FORMAT, "sodarr-backup", "arrhub-backup")

class BackupException(message: String, cause: Throwable? = null) : Exception(message, cause)

object BackupCodec {
    private const val ITERATIONS = 310_000
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val listSerializer = ListSerializer(ServerConfig.serializer())
    private val random = SecureRandom()

    const val MIN_PASSPHRASE = 8

    /**
     * Pass null (or empty) for an unprotected backup. The file then holds API keys in plain text.
     * [jellyfin] should never hold a password; Plundarr only ever stores a token.
     */
    fun encode(
        configs: List<ServerConfig>,
        passphrase: CharArray?,
        jellyfin: JellyfinConfig? = null,
        settings: Map<String, Map<String, JsonElement>>? = null,
    ): ByteArray {
        if (passphrase == null || passphrase.isEmpty()) {
            val file = BackupFile(version = 2, encrypted = false, kdf = null, servers = configs, jellyfin = jellyfin, settings = settings)
            return json.encodeToString(BackupFile.serializer(), file).encodeToByteArray()
        }
        require(passphrase.size >= MIN_PASSPHRASE)
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(passphrase, salt, ITERATIONS), GCMParameterSpec(128, iv))
        val plain = json.encodeToString(BackupPayload.serializer(), BackupPayload(configs, jellyfin, settings)).encodeToByteArray()
        val file = BackupFile(
            version = 2,
            iterations = ITERATIONS,
            salt = b64(salt), iv = b64(iv), data = b64(cipher.doFinal(plain)),
        )
        return json.encodeToString(BackupFile.serializer(), file).encodeToByteArray()
    }

    /** True if restoring this file needs a passphrase. Throws if it isn't a backup at all. */
    fun needsPassphrase(bytes: ByteArray): Boolean = parse(bytes).encrypted

    private fun parse(bytes: ByteArray): BackupFile {
        val file = runCatching { json.decodeFromString(BackupFile.serializer(), bytes.decodeToString()) }
            .getOrNull()?.takeIf { it.format in KNOWN_FORMATS }
            ?: throw BackupException("That file isn't a Plundarr backup.")
        if (file.version > 2) throw BackupException("This backup was made by a newer version of the app.")
        return file
    }

    fun decode(bytes: ByteArray, passphrase: CharArray?): BackupContents {
        val file = parse(bytes)
        if (!file.encrypted) {
            return BackupContents(file.servers ?: throw BackupException("That backup file is damaged."), file.jellyfin, file.settings)
        }
        if (passphrase == null || passphrase.isEmpty()) throw BackupException("Enter the backup's passphrase.")
        if (file.salt == null || file.iv == null || file.data == null) throw BackupException("That backup file is damaged.")
        if (file.iterations !in 10_000..10_000_000) throw BackupException("That backup file is damaged.")
        val plain = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, deriveKey(passphrase, unb64(file.salt), file.iterations),
                GCMParameterSpec(128, unb64(file.iv)))
            cipher.doFinal(unb64(file.data))
        } catch (e: AEADBadTagException) {
            throw BackupException("Wrong passphrase.", e)
        } catch (e: Exception) {
            throw BackupException("That backup file is damaged.", e)
        }
        return runCatching {
            // Version 1 encrypted a bare list of servers; version 2 an object with servers and jellyfin.
            val element = json.parseToJsonElement(plain.decodeToString())
            if (element is JsonArray) BackupContents(json.decodeFromJsonElement(listSerializer, element))
            else json.decodeFromJsonElement(BackupPayload.serializer(), element).let { BackupContents(it.servers, it.jellyfin, it.settings) }
        }.getOrElse { throw BackupException("That backup file is damaged.", it) }
    }

    private val SYNC_AAD = "plundarr-sync-1".encodeToByteArray()

    /**
     * Phone-to-TV sync: the same contents as a backup, sealed with the one-time random key from the TV's
     * QR code (AES-256-GCM, no passphrase). Output is iv (12 bytes) followed by the ciphertext.
     */
    fun seal(
        key: ByteArray,
        configs: List<ServerConfig>,
        jellyfin: JellyfinConfig?,
        settings: Map<String, Map<String, JsonElement>>?,
    ): ByteArray {
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(SYNC_AAD)
        val plain = json.encodeToString(BackupPayload.serializer(), BackupPayload(configs, jellyfin, settings)).encodeToByteArray()
        return iv + cipher.doFinal(plain)
    }

    /** Opens what [seal] made. Throws [BackupException] if it was made with another key or changed on the way. */
    fun open(key: ByteArray, sealed: ByteArray): BackupContents {
        if (sealed.size < 12 + 16) throw BackupException("Nothing usable was received.")
        val plain = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12))
            cipher.updateAAD(SYNC_AAD)
            cipher.doFinal(sealed, 12, sealed.size - 12)
        } catch (e: Exception) {
            throw BackupException("That didn't come from this code.", e)
        }
        return runCatching {
            json.decodeFromString(BackupPayload.serializer(), plain.decodeToString()).let { BackupContents(it.servers, it.jellyfin, it.settings) }
        }.getOrElse { throw BackupException("The data was damaged.", it) }
    }

    /** The sync payload as plain JSON bytes, for [sealBytes] (Samsung TV sync). */
    fun syncPayload(configs: List<ServerConfig>, jellyfin: JellyfinConfig?, settings: Map<String, Map<String, JsonElement>>?): ByteArray =
        json.encodeToString(BackupPayload.serializer(), BackupPayload(configs, jellyfin, settings)).encodeToByteArray()

    /** AES-256-GCM with [aad]: iv (12 bytes), then ciphertext and tag. Same layout as [seal]. */
    fun sealBytes(key: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray {
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        return iv + cipher.doFinal(plain)
    }

    /** Opens what [sealBytes] made. Throws [BackupException] for another key, another [aad] or changed data. */
    fun openBytes(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray {
        if (sealed.size < 12 + 16) throw BackupException("Nothing usable was received.")
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12))
            cipher.updateAAD(aad)
            cipher.doFinal(sealed, 12, sealed.size - 12)
        } catch (e: Exception) {
            throw BackupException("That didn't come from this code.", e)
        }
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase, salt, iterations, 256)
        try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(bytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)
}
