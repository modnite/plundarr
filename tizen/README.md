# Plundarr for Samsung TV

A separate app for Samsung smart TVs (Tizen), with the same layout as the Android TV version: a top row (Movies / Shows, search, Activity, Settings), a View button for the filters and a poster grid, Radarr and Sonarr libraries with collections, cam and telesync upgrades, Activity (the download queue beside the calendar), Prowlarr indexers, and Jellyfin playback on the TV with audio and subtitle choices. It has no notifications or accent colour picker (it uses the default Gold), and Prowlarr indexers can be edited and tested here but added only from Android.

Samsung doesn't allow apps from outside its store without a developer certificate, so installing it takes some setup on a computer. If you've installed Jellyfin on a Samsung TV this way before, it's the same process.

## What you need

- A Samsung TV running Tizen (most models from 2017 on).
- A Windows, Mac or Linux computer on the same network as the TV.
- A free Samsung account, for the certificate.
- `plundarr-tizen-X.Y.Z.wgt` from [Releases](https://github.com/modnite/plundarr/releases). It's unsigned: you sign it with your own certificate as part of installing.

## Install

### The easy way: Jellyfin2Samsung

[Jellyfin2Samsung](https://github.com/Jellyfin2Samsung/Samsung-Jellyfin-Installer) is a small installer made for Jellyfin that also takes other `.wgt` files. It creates the certificate for your TV and installs the file for you. Follow its guide to put the TV in Developer Mode, then pick the Plundarr `.wgt` in its settings instead of the Jellyfin one. See its FAQ if it complains about the certificate.

### By hand: Tizen Studio

1. Install [Tizen Studio](https://developer.tizen.org/development/tizen-studio/download) (the command line version is enough). In its Package Manager, add **Samsung Certificate Extension** and **TV Extensions**.
2. On the TV, open **Apps**, then press `1`, `2`, `3`, `4`, `5` on the remote. Switch **Developer mode** on, type your computer's IP address and restart the TV.
3. Connect to the TV: `sdb connect <TV IP>`, then `sdb devices` to see its name.
4. Open **Certificate Manager**, add a **Samsung** certificate profile, sign in with your Samsung account and choose the TV when it asks for devices. This puts the TV's ID (DUID) in the certificate.
5. Sign the file with that profile and install it:

   ```sh
   tizen package -t wgt -s <profile name> -- plundarr-tizen-X.Y.Z.wgt
   tizen install -n plundarr-tizen-X.Y.Z.wgt -t <TV name from sdb devices>
   ```

Plundarr then shows up under Apps on the TV. A certificate made this way lasts about a year. To update, sign and install the new file the same way; your servers and sign-ins stay.

## Setting it up

If Plundarr is already set up on your Android phone, choose **Copy from another device** on the TV's first screen, then on the phone go to Settings > Copy and back up > Send and scan the code. The phone and TV need to be on the same network. Otherwise, type in each server's address, port and API key with the remote.

## Build from source

Needs Node.js 18 or newer.

```sh
npm install
node build.js --min      # writes build/www
```

`build/www` is the app. `tizen package -t wgt -s <profile> -- build/www` turns it into a signed `.wgt`.

To try it in a desktop browser without a TV, put any short MP4 at `tools/media/test.mp4` and run `node tools/mock.js`. It serves the app on port 8080 and fake Radarr (7878), Sonarr (8989) and Jellyfin (8096) servers; the API key is `testkey`. Open `http://localhost:8080/?ip=127.0.0.5` at 1920x1080. Arrow keys, Enter and Escape stand in for the remote.

## How Copy from another device works

A Samsung TV app can't accept incoming connections, so the TV fetches from the phone. The QR code holds a session id, a one-time 256-bit key and the TV's address: `plundarr://sync?v=2&s=<id>&k=<key>&t=<tv ip>`. The phone listens on port 47870 and the TV looks for it on its own /24 network.

- `GET /sync/<id>` returns base64(iv + AES-256-GCM(payload) + tag), with AAD `plundarr-sync-1`. The payload is the same JSON a backup file holds.
- `POST /sync/<id>/reply` takes the same format with AAD `plundarr-sync-1-reply`, holding `OK` or `QC:<code>`. With a code, the phone approves the TV's own Jellyfin Quick Connect sign-in, so the TV gets its own token.
