# Plundarr

One Android app for your self-hosted Radarr, Sonarr and Jellyfin. Browse and add movies and shows, watch the download queue, and play what's ready, all in one place and signed in until you log out.

**Plundarr is a client, not a server.** It doesn't download, store or stream anything by itself. You need your own Radarr and/or Sonarr already running and reachable from your phone or TV. Jellyfin is optional and adds playback. Plundarr just puts them all behind one app so managing your media is simpler.

Works on phones, tablets and Android TV / Google TV (including 32-bit ARM devices such as Chromecast with Google TV).

## What you need
- Radarr (v3–v5) and/or Sonarr (v3–v4), with each server's address or IP, port and API key.
- Optional: a Jellyfin server and account, for playing your library and Chromecast.

## Features
- **Sign in once.** Enter each server's address or IP, port, HTTPS on/off, API key and optional URL base. The connection is tested, then stored encrypted with an Android Keystore key until you tap Log out.
- **Radarr ⇄ Sonarr switcher.** If only one is set up, only that one shows.
- **Library** with posters, search, filters, details, cast, collections and multi-select delete.
- **Add** movies and shows: pick quality profile and root folder, optionally start searching right away. Voice search from the TV remote.
- **Queue** with live progress, remove / blocklist, and manual import.
- **Calendar** of upcoming releases and episode airings.
- **Notifications** for grabs, finished and failed downloads, items needing attention, servers going offline, and what releases today.
- **Jellyfin (optional):** Play and Resume from your library, watched progress, a remote for other Jellyfin players, and Chromecast.
- **Backup and restore** of server settings to a passphrase-encrypted file.
- Light, dark and AMOLED themes with accent colours.

Talks straight to your own servers (`{server}/api/v3/...` with the `X-Api-Key` header for Radarr and Sonarr). No analytics, no Plundarr account, no cloud service in between.

## Build
Requires JDK 17 and the Android SDK (API 35).

```sh
./gradlew assembleDebug      # app/build/outputs/apk/debug/
./gradlew assemblePreview    # installs beside the main app as "Plundarr Preview"
```

Or open the folder in Android Studio (Ladybug or newer).

Stack: Kotlin, Jetpack Compose (Material 3), OkHttp, kotlinx.serialization, DataStore, WorkManager, Media3, Coil. minSdk 26, targetSdk 35.

## Security notes
- Plain HTTP is allowed because many home servers have no HTTPS; the setup screen warns when it is off. Self-signed HTTPS certificates are not trusted.
- Android auto backup is disabled so API keys never leave the device except through an explicit, encrypted backup.

## Not affiliated
Plundarr is an independent client. It is not affiliated with or endorsed by the Radarr, Sonarr or Jellyfin projects.

## License
[MIT](LICENSE)
