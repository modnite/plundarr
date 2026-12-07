# Plundarr

Radarr and Sonarr in one Android app. Switch between your movies and shows with one tap, and stay signed in until you log out.

Works on phones, tablets and Android TV / Google TV (including 32-bit ARM devices such as Chromecast with Google TV).

## Features
- **Sign in once.** Enter each server's address or IP, port, HTTPS on/off, API key and optional URL base. The connection is tested, then stored encrypted with an Android Keystore key until you tap Log out.
- **Radarr ⇄ Sonarr switcher.** If only one is set up, only that one shows.
- **Library** with posters, search, filters, details, cast, collections and multi-select delete.
- **Add** movies and shows: pick quality profile and root folder, optionally start searching right away. Voice search from the TV remote.
- **Queue** with live progress, remove / blocklist, and manual import.
- **Calendar** of upcoming releases and episode airings.
- **Notifications** for grabs, finished and failed downloads, items needing attention, server health and outages, and what releases today.
- **Optional Jellyfin** playback, remote control and Chromecast.
- **Backup and restore** of server settings to a passphrase-encrypted file.
- Light, dark and AMOLED themes with accent colours.

Talks to `{server}/api/v3/...` with the `X-Api-Key` header. Works with Radarr v3–v5 and Sonarr v3–v4. No analytics, no third-party accounts.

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
