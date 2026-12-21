package dev.arrhub

import android.content.Context
import dev.arrhub.auth.CredentialStore
import dev.arrhub.auth.EncryptedCredentialStore
import dev.arrhub.jellyfin.EncryptedJellyfinStore
import dev.arrhub.jellyfin.JellyfinStore

/** Tiny service locator: one credential store for the whole app. */
object AppGraph {
    lateinit var credentialStore: CredentialStore
        private set

    /** Optional Jellyfin remote; empty unless the user sets it up. */
    lateinit var jellyfinStore: JellyfinStore
        private set

    fun init(context: Context) {
        if (!::credentialStore.isInitialized) {
            credentialStore = EncryptedCredentialStore(context.applicationContext)
        }
        if (!::jellyfinStore.isInitialized) {
            jellyfinStore = EncryptedJellyfinStore(context.applicationContext)
        }
        dev.arrhub.jellyfin.JellyfinDevice.init(context)
        if (dev.arrhub.jellyfin.Offline.supported(context)) dev.arrhub.jellyfin.Offline.init(context)
    }
}
