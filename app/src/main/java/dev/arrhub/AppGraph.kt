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
        dev.arrhub.api.ServerTrust.load(context)
        dev.arrhub.api.ServerNames.init(context)
        dev.arrhub.auth.OwnKey.init(context)
        dev.arrhub.api.LastSeen.init(context)
        // Posters come from the same servers, so they use the same client. Only the first call counts.
        coil3.SingletonImageLoader.setSafe { ctx ->
            coil3.ImageLoader.Builder(ctx).components { add(coil3.network.okhttp.OkHttpNetworkFetcherFactory(callFactory = { dev.arrhub.api.ArrHttp.client })) }.build()
        }
        dev.arrhub.jellyfin.JellyfinDevice.init(context)
        if (dev.arrhub.jellyfin.Offline.supported(context)) dev.arrhub.jellyfin.Offline.init(context)
    }
}
