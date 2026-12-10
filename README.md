<p align="center">
  <img src="docs/icon.png" width="128" alt="Plundarr icon">
</p>

<h1 align="center">Plundarr</h1>

<p align="center">
  One Android app for your own Radarr, Sonarr, Prowlarr and Jellyfin.<br>
  Phone, tablet and Android TV.
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue" alt="MIT license"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+">
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin and Jetpack Compose">
</p>

<p align="center">
  <img src="docs/screenshots/phone-movies.jpg" width="19%" alt="Movie library">
  <img src="docs/screenshots/phone-shows.jpg" width="19%" alt="TV library">
  <img src="docs/screenshots/phone-dune.jpg" width="19%" alt="Movie details">
  <img src="docs/screenshots/phone-file-cast.jpg" width="19%" alt="File details and cast">
  <img src="docs/screenshots/phone-calendar.jpg" width="19%" alt="Calendar">
</p>

<p align="center">
  <img src="docs/screenshots/tv-movies.jpg" width="32%" alt="Android TV movie library">
  <img src="docs/screenshots/tv-shows.jpg" width="32%" alt="Android TV show library">
  <img src="docs/screenshots/tv-lupin.jpg" width="32%" alt="Android TV show details">
</p>

If you run Radarr and Sonarr at home, you probably have a browser tab for each and another app for Jellyfin. Plundarr puts all of that in one app. Flip between movies and shows at the top, add something new, see what's downloading, and press play when it's ready.

## Before you install

Plundarr is a client. It doesn't download, store or stream anything on its own, and there's no Plundarr server or account. You need:

- Radarr (v3 to v5) and/or Sonarr (v3 to v4) running somewhere your phone can reach, plus each one's address, port and API key. The key is under Settings > General in each app.
- Prowlarr, if you want to manage your indexers from your phone. It's optional.
- Jellyfin, if you want to watch from inside Plundarr. It's optional.

## What it does

- **Stays signed in.** Enter each server once. Plundarr tests the connection, then keeps the details encrypted on the device until you log out.
- **Movies and shows side by side.** A switch at the top moves between Radarr and Sonarr. If you only use one, you only see one.
- **Library.** The app opens here, with whatever you were in the middle of watching at the top. Search, filter by unwatched, missing or on disk, and open any title for details, cast and collections. Start a search for anything missing. Long-press to select and delete several at once.
- **Add.** Search for a movie or show, pick a quality profile and folder, and start the search right away if you like. On Android TV you can search by voice from the remote.
- **Queue.** Live progress for everything downloading, with remove, blocklist and manual import when something gets stuck.
- **Calendar.** Two weeks of upcoming movie releases and episode airings.
- **Notifications.** Grabs, finished and failed downloads, imports that need a hand, and new things ready to watch in Jellyfin. Server health alerts too: a server you can't reach, failing indexers, download client trouble, and missing or full media folders. Each kind can be turned off.
- **Prowlarr.** Optional, under Settings. Add and remove indexers, see which are failing or paused, test them, turn them on or off, and sync them to Radarr and Sonarr.
- **Android TV.** The same APK has a TV layout with poster rows, a side menu and voice search from the remote.
- **Jellyfin.** Play and resume straight from your library, keep watched progress in sync, control other Jellyfin players, and cast to a Chromecast. On a phone, hold the video for 2x speed and double-tap either side to skip. Each phone and TV signs in to Jellyfin on its own, so signing in on one no longer signs the other out.
- **Backup.** Save your servers and app settings to a passphrase-protected file and restore them on another phone or TV.
- **Themes.** Light, dark or pure black, with a choice of accent colours.

Plundarr only talks to your own servers, plus public lookups for cast details. No analytics and no tracking.

## Install

Download the APK from [Releases](https://github.com/modnite/plundarr/releases) and open it on your phone or Android TV. One APK covers both, on 32-bit and 64-bit ARM. You may need to allow installs from your browser or file manager first.

## Build
Requires JDK 17 and the Android SDK (API 35).

```sh
./gradlew assembleRelease    # app/build/outputs/apk/release/ (R8-optimised)
./gradlew assembleDebug      # app/build/outputs/apk/debug/
```

Release builds use your own key if you set `plundarr.storeFile`, `plundarr.storePassword`, `plundarr.keyAlias` and `plundarr.keyPassword` in `~/.gradle/gradle.properties`. Without them they're signed with the local debug key.

Or open the folder in Android Studio (Ladybug or newer).

Stack: Kotlin, Jetpack Compose (Material 3), OkHttp, kotlinx.serialization, DataStore, WorkManager, Media3, Coil. minSdk 26, targetSdk 35.

## Security notes
- Plain HTTP is allowed because a lot of home servers don't have HTTPS. The setup screen warns you when it's off. Self-signed HTTPS certificates aren't trusted.
- Android's automatic cloud backup is off, so your API keys only leave the device if you make a backup file yourself.

## Not affiliated
Plundarr is an independent project and isn't affiliated with or endorsed by the Radarr, Sonarr, Prowlarr or Jellyfin projects.

## License
[MIT](LICENSE)
