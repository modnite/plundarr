# Plundarr Server

Plundarr as a website you open in a browser, with one sign-in for your library, downloads, player and settings. It runs on top of your own Radarr, Sonarr, Prowlarr and Jellyfin, which stay unmodified. The phone and TV apps can use the same address.

## Start it

You need Docker. This starts Plundarr together with a new Radarr, Sonarr, Prowlarr and Jellyfin:

```sh
DATA=/path/to/your/media docker compose -f compose.example.yml up -d --build
```

Then open `http://<this computer>:7575`. The first page has three choices:

- **Set up everything new** asks for an account, folders, downloaders, indexers and quality, then sets up all four servers. You don't have to open their own pages.
- **Link servers I already have** needs each address and API key. Nothing on them is moved or changed.
- **Restore from backup** takes a backup from Plundarr Server or from the phone app.

If you run some of the servers already, delete those from the compose file and link them instead. With `PLUNDARR_RADARR_URL` and the others set and their config folders shared, Plundarr finds the keys by itself.

Downloaders aren't included. Link the ones you use (qBittorrent, SABnzbd, NZBGet and others) in Plundarr. Give them the same `DATA` folder at `/data`, so finished files can be moved into the library.

Do the setup before the address can be reached by anyone else. Until it is finished, whoever opens the page first can do it.

## Accounts

You sign in with a Jellyfin account. Plundarr checks the password with Jellyfin and doesn't store it. Jellyfin administrators can change everything. For everyone else, choose in **Settings, People and devices** whether they can only watch or also add titles.

## Phones and TVs

In **Settings, People and devices**, choose **Add a device**. In the app on a new phone (1.4.2 or later), choose **Plundarr Server**, scan the code and sign in to Jellyfin. The code works once and stops after 10 minutes. Open Plundarr by its network address first, because the phone uses the same address. If that is HTTPS, the phone has to trust the certificate, and one you made yourself is not enough.

On a TV, choose **Copy from another device** and scan its code with a phone that already has Plundarr.

Without a camera, download the setup file from the same dialog and pick it in the app under **Restore from backup**. The file replaces the servers saved in the app.

Each device gets a key of its own, not your real API keys, and you can remove it at any time.

## Backups

**Settings, Copy and back up** makes one file with Plundarr's settings and the backups of all four servers, by hand or on a schedule. It can be restored on a new, empty installation.

The file contains your real API keys and accounts, so keep it private. It doesn't contain your movies and shows. Jellyfin's part (people and watch history) is only included when its config folder is shared with Plundarr, as in the example.

## HTTPS

Traffic is plain HTTP. Outside your home network, put Plundarr behind a reverse proxy with HTTPS. Browsers also need HTTPS for casting and for notifications.

## Other apps

Apps made for Radarr, Sonarr, Prowlarr or Jellyfin can use Plundarr's address with a path and a device key, or go to the servers directly.

| Path | Goes to |
|---|---|
| `/radarr/`, `/sonarr/`, `/prowlarr/` | That server's API and pictures. Needs a device key or a signed-in browser. Plundarr swaps it for the real key. |
| `/jellyfin/` | Jellyfin, unchanged. Jellyfin checks its own sign-ins. |
| `/plundarr/v1/` | Plundarr's own API. |

The servers' own web pages, backups, log files and host settings can't be reached through Plundarr, because they can reveal the real keys. A device key still gives full control of the library, so treat it like a password.

## Settings for the container

| Variable | Default | What it is |
|---|---|---|
| `PLUNDARR_LISTEN` | `:7575` | Address and port |
| `PLUNDARR_CONFIG` | `/config` | Plundarr's own settings and backups |
| `PLUNDARR_DATA` | `/data` | Your media, used to make folders during setup |
| `PLUNDARR_ENGINES` | `/engines` | The other servers' config folders |
| `PLUNDARR_RADARR_URL`, `_SONARR_URL`, `_PROWLARR_URL`, `_JELLYFIN_URL` | | Addresses. Can also be set in Plundarr |
| `PLUNDARR_RADARR_KEY` and so on | | API keys, when the config folders aren't shared |
| `PLUNDARR_JELLYFIN_BACKUPS` | found by itself | Jellyfin's backup folder |

## Working on it

The server is Go with only the standard library, and the page is plain JavaScript modules in `web/`, with no build step. `go test ./...` runs the tests. Set `PLUNDARR_WEB=web` to serve the page from disk while you edit it.

The other servers keep their own licences (GPL). Plundarr Server only talks to them over their APIs and is MIT like the rest of this repository.
