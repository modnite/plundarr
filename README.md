<p align="center">
  <img src="docs/icon.png" width="128" alt="Plundarr icon">
</p>

<h1 align="center">Plundarr</h1>

<p align="center">
  One app for your own Radarr, Sonarr, Prowlarr and Jellyfin.<br>
  Phone, tablet, Android TV and Samsung TV.
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue" alt="MIT license"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+">
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin and Jetpack Compose">
</p>

<p align="center">
  <img src="docs/screenshots/phone-library.jpg" width="19%" alt="Movie library">
  <img src="docs/screenshots/phone-show-library.jpg" width="19%" alt="Show library">
  <img src="docs/screenshots/phone-movie.jpg" width="19%" alt="Movie details">
  <img src="docs/screenshots/phone-show.jpg" width="19%" alt="Show details and episodes">
  <img src="docs/screenshots/phone-activity.jpg" width="19%" alt="Activity: calendar">
</p>

<p align="center">
  <img src="docs/screenshots/tv-library.jpg" width="32%" alt="Android TV movie library">
  <img src="docs/screenshots/tv-activity.jpg" width="32%" alt="Android TV queue and calendar">
  <img src="docs/screenshots/tv-show.jpg" width="32%" alt="Android TV show details">
</p>

If you run Radarr and Sonarr at home, you probably have a browser tab for each and another app for Jellyfin. Plundarr puts all of that in one app. Flip between movies and shows, add something new, see what's downloading, and press play when it's ready.

## Before you install

Plundarr is a client. It doesn't download, store or stream anything on its own, and there's no Plundarr account. [Plundarr Server](server/README.md) is optional: it puts everything behind one address and adds a website for your computer's browser. You need:

- Radarr (v3 to v5) and/or Sonarr (v3 to v4) running somewhere your phone can reach, plus each one's address, port and API key. The key is under Settings > General in each app.
- Prowlarr, if you want to manage your indexers from your phone. It's optional.
- Jellyfin, if you want to watch from inside Plundarr. It's optional.

## What it does

- **Stays signed in.** Enter each server once. Plundarr tests the connection, then keeps the details encrypted on the device until you log out.
- **Movies and shows side by side.** Movies and Shows each have their own place in the menu, one from Radarr and one from Sonarr. If you only use one, you only see one.
- **One bar to get around (phone).** Movies, Shows, Activity, Search and Settings are always at the bottom, with the number of downloads on Activity. Search takes your voice too.
- **Library.** The app opens here, with whatever you were in the middle of watching at the top. The button beside the title holds the rest: everything, on disk, missing, unwatched, cam copies, your movies grouped by collection, posters or a list, and poster size. Open any title for details and cast. Start a search for anything missing. Press Select to do something to several at once.
- **Cam and telesync copies.** Radarr's own search leaves a cam copy alone when the quality profile doesn't allow upgrades. Plundarr lists these as Cam copies beside the title and swaps one, or all of them, for a proper release when one is out.
- **Add.** Search for a movie or show, pick a quality profile and folder, and start the search right away if you like. For a show you choose which episodes to get, and your choices are remembered. Several titles can be added at once. On Android TV you can search by voice from the remote.
- **Activity: queue.** Live progress for everything downloading, refreshed every 3 seconds, with remove, blocklist and manual import when something gets stuck. The libraries follow the queue: a title shows up or turns Downloaded by itself when it's grabbed, imported or added.
- **Activity: calendar.** Two weeks of upcoming movie releases and episode airings. Open one to go to its page.
- **Choose a release.** See what every indexer has for a movie, a season or an episode, and download the one you want, also one Radarr or Sonarr turned down.
- **Files and watched marks.** See and delete a title's files, change its quality or folder, and mark a whole movie or show as watched.
- **Notifications.** Grabs, finished and failed downloads, imports that need a hand, and new things ready to watch in Jellyfin, each with the movie's or show's poster and backdrop. Server health alerts too: a server you can't reach, failing indexers, download client trouble, and missing or full media folders. Each kind can be turned off.
- **Prowlarr.** Optional, under Settings > Servers. Add, edit and remove indexers, see which are failing or paused, test them, turn them on or off, and sync them to Radarr and Sonarr.
- **Android TV.** The same APK has a TV layout: a top row with Movies, Shows, Activity, Search (also by voice, from the remote) and Settings. Below it are what you were watching, what was added last, and a six-column poster grid with each title's name and status under it.
- **Samsung TV.** A separate app with the same TV layout, for Samsung TVs running Tizen. It covers the libraries, collections, cam upgrades, queue, calendar, choosing releases, files, Prowlarr indexers and Jellyfin playback. Notifications, backups to a file and voice search are Android only. See [Samsung TV](#samsung-tv) below.
- **Jellyfin.** Play and resume straight from your library, keep watched progress in sync, control other Jellyfin players, and cast to a Chromecast. Each phone and TV signs in to Jellyfin on its own, so signing in on one doesn't sign the other out.
- **Play now, while it downloads.** With [Plundarr Server](server/README.md#playing-a-download-before-it-finishes), a movie or episode that qBittorrent or SABnzbd is still downloading can be watched seconds after it starts, on phones, TVs and the website.
- **Player.** Audio and subtitles in your language are picked for you. In a show, the audio and subtitles you pick in one episode carry on to the next ones, also when you come back days later. If a film has no subtitles, Plundarr can fetch a matching one through Jellyfin's subtitle downloader (Open Subtitles, for example), and you can shift the timing for that film if it's off. On a phone, swipe up or down for brightness (left side) and volume (right side), swipe sideways to seek, hold for 2x speed and double-tap either side to skip. Brightness goes to full while you watch, and background play can keep the sound going with the screen off. Each of these can be switched off under Settings > Playback.
- **Skip intro, skip credits, next episode.** When Jellyfin knows where an intro, recap or the credits are, a button skips them, on phones, Android TV and Samsung TV. At the end of an episode the next one starts after a 5-second countdown, on into the next season, unless you choose to watch the credits. Turn on "Auto skip" in the player or in Settings to do all of that by itself for shows, with no countdown. Jellyfin finds the intros and credits with the [Intro Skipper](https://github.com/intro-skipper/intro-skipper) plugin; without it the countdown still comes up for the last 5 seconds.
- **Offline downloads (phone).** Signed in to Jellyfin with a username, a phone can download movies and episodes to watch with no connection: the original file, or a smaller copy Jellyfin converts. Subtitles come along, Wi-Fi only by default, and where you stop watching reaches Jellyfin once you're back online. Not on TVs.
- **Copy and back up.** Send your setup straight to another phone or TV by scanning a code, or save your servers and app settings to a passphrase-protected file and restore them later.
- **Text size and buttons.** Normal, large or extra large text, set per device. Turn "Manage buttons" off and a title only shows what you need to watch it, which suits people who only want to press play.
- **Themes.** Light, dark or pure black, with a choice of accent colours or any colour of your own (Your choice), or your wallpaper's colour on Android 12 and newer. The accent tints every background a little, phone and TV alike, and carries into the video player.

Plundarr only talks to your own servers, plus public lookups for cast details. No analytics and no tracking.

## Install

One APK covers phones, tablets and Android TV, on 32-bit and 64-bit ARM. After the first install, Plundarr checks this page for new versions and offers to update itself (Settings > Updates), so you only do this once.

### Phone or tablet

Open [is.gd/plundarr](https://is.gd/plundarr) on the phone, or download the APK from [Releases](https://github.com/modnite/plundarr/releases), then open the file. If Android asks, allow your browser to install apps.

### Android TV and Google TV

TVs have no normal browser, so use the free Downloader app by AFTVnews to fetch the file. Nothing else is needed: no computer, no cables.

1. On the TV, open the Play Store, search for **Downloader** and install it.
2. Let Downloader install apps:
   - On Google TV (Chromecast with Google TV, TCL, Hisense, Sony and others), go to Settings > System > About, scroll to **Android TV OS build** and press OK on it seven times until it says you're a developer. Then go to Settings > Apps > Security & restrictions > Unknown sources and switch on Downloader.
   - On older Android TV boxes, go to Settings > Device Preferences > Security & restrictions > Unknown sources and switch on Downloader.
   - Menu names differ a little between brands. If you can't find the setting, just carry on: Downloader will offer to open it for you when it needs it.
3. Open Downloader. In the address box, type `is.gd/plundarr` and press Go.
4. When the download finishes, choose **Install**, then **Open**. Downloader then offers to delete the file it saved. Choose **Delete**, Plundarr no longer needs it.

If Plundarr is already set up on your phone, you don't have to type the servers in again on a new TV or phone. Choose **Copy from another device** on the new device's first screen (or Settings > Copy and back up > Copy here), then on the phone that's set up go to Settings > Copy and back up > Send and scan the code it shows. It works the same phone to TV and phone to phone. Both need to be on the same network.

### Samsung TV

Samsung only installs apps from outside its store with a developer certificate made for your TV, so this one needs a computer and about half an hour the first time. Download `plundarr-tizen-X.Y.Z.wgt` from [Releases](https://github.com/modnite/plundarr/releases) and follow [tizen/README.md](tizen/README.md). Copy from another device works the same way as on Android TV.

`is.gd/plundarr` always points at the newest release. The full address, if you'd rather type that, is `https://github.com/modnite/plundarr/releases/latest/download/plundarr.apk`.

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
- Plain HTTP is allowed because a lot of home servers don't have HTTPS. The setup screen warns you when it's off. A home certificate is trusted only for a Plundarr Server whose code you scanned, and only at that address.
- Android's automatic cloud backup is off, so your API keys only leave the device if you make a backup file yourself.

## Not affiliated
Plundarr is an independent project and isn't affiliated with or endorsed by the Radarr, Sonarr, Prowlarr or Jellyfin projects.

## License
[MIT](LICENSE)

The Android app uses the [Albert Sans](https://github.com/usted/Albert-Sans) typeface by The Albert Sans Project Authors, under the [SIL Open Font License 1.1](licenses/Albert-Sans-OFL.txt).

It decodes Dolby and DTS sound with [Jellyfin's build of FFmpeg for Media3](https://github.com/jellyfin/jellyfin-androidx-media), under the [GNU General Public License 3](licenses/GPL-3.0.txt), so the finished APK as a whole falls under that license too.

It draws styled subtitles with [ass-kt](https://github.com/peerless2012/libass-android), under the [MIT license](https://github.com/peerless2012/libass-android/blob/master/LICENSE), which contains [libass and the libraries it uses](server/web/js/vendor/libass/COPYRIGHT).

The website and the Samsung app draw styled subtitles with [JavascriptSubtitlesOctopus](https://github.com/libass/JavascriptSubtitlesOctopus) in [Jellyfin's build](https://github.com/jellyfin/JavascriptSubtitlesOctopus), under the [MIT license](server/web/js/vendor/libass/LICENSE), with [libass and the libraries it uses](server/web/js/vendor/libass/COPYRIGHT).

