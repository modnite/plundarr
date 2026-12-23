# Plundarr Server (early)

One address and one sign-in in front of your own Radarr, Sonarr, Prowlarr and Jellyfin, which run unmodified. The current Plundarr phone app works through it as it is.

This is a first version: a gateway and a small page to manage devices. There is no desktop library yet, and setting up the servers themselves still happens in their own pages.

## Start it

`compose.example.yml` has everything together. If your servers already run somewhere, keep only the `plundarr` part and set their addresses.

Open `http://<server>:7575` and sign in with a **Jellyfin administrator** account. A new Jellyfin needs its own first-run setup before that works. The password is checked with Jellyfin and never stored.

## Add a phone or TV

1. Add a device on the page and download its setup file.
2. In Plundarr on the device, choose **Restore from backup**, pick the file, then **Test and save**.
3. Sign in to Jellyfin in the app with your usual account.

The file replaces the servers saved in the app. It holds a key made for that device only, not your real API keys, and you can remove the device from the page at any time.

## How it works

| Path | Goes to |
|---|---|
| `/radarr/`, `/sonarr/`, `/prowlarr/` | That server's API and pictures. Needs a device key or a signed-in browser. Plundarr swaps it for the real key. |
| `/jellyfin/` | Jellyfin, unchanged. Jellyfin checks its own sign-ins. |
| `/plundarr/v1/` | Plundarr's own API: sign-in, status and devices. |

The other servers' web pages, backups, log files and host settings aren't reachable through Plundarr, because they can reveal the real API key. A device key still gives full control of the library, so treat it like a password.

Traffic is plain HTTP. On anything but your home network, put it behind HTTPS.

Upstream servers keep their own licences (GPL). Plundarr Server only talks to them over their APIs and is MIT like the rest of this repository.
