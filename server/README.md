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

In **Settings, People and devices**, choose **Add a device**. In the app on a new phone, choose **Plundarr Server**, scan the code and sign in to Jellyfin. On a phone that is already set up, the same button is in **Settings, Copy and back up** (1.4.3 or later). The code works once and stops after 10 minutes. Open Plundarr by its network address first, because the phone uses the same address. If that is HTTPS with a certificate you made yourself, see below.

On a TV, choose **Copy from another device** and scan its code with a phone that already has Plundarr.

Without a camera, download the setup file from the same dialog and pick it in the app under **Restore from backup**. The file replaces the servers saved in the app.

Each device gets a key of its own, not your real API keys, and you can remove it at any time.

## Backups

**Settings, Copy and back up** makes one file with Plundarr's settings and the backups of all four servers, by hand or on a schedule. It can be restored on a new, empty installation.

The file contains your real API keys and accounts, so keep it private. It doesn't contain your movies and shows. Jellyfin's part (people and watch history) is only included when its config folder is shared with Plundarr, as in the example.

## HTTPS

Traffic is plain HTTP. Outside your home network, put Plundarr behind a reverse proxy with HTTPS. Browsers also need HTTPS for casting and for notifications.

A home address such as `plundarr.lan` usually has a certificate from your own authority, for example Caddy's `tls internal`, and phones refuse those. Copy the authority's certificate to Plundarr's config folder as `ca.crt` (Caddy keeps it in `pki/authorities/local/root.crt`). Never copy the key next to it. The code in **Add a device** then carries the certificate's fingerprint, and the app trusts it for that address only.

A Chromecast or a Samsung TV can't be given a certificate. Set `PLUNDARR_CAST_URL` to an address they can open, such as `http://192.0.2.10:7575`.

## Other apps

Apps made for Radarr, Sonarr, Prowlarr or Jellyfin can use Plundarr's address with a path and a device key, or go to the servers directly.

| Path | Goes to |
|---|---|
| `/radarr/`, `/sonarr/`, `/prowlarr/` | That server's API and pictures. Needs a device key or a signed-in browser. Plundarr swaps it for the real key. |
| `/jellyfin/` | Jellyfin, unchanged. Jellyfin checks its own sign-ins. |
| `/plundarr/v1/` | Plundarr's own API. |

The servers' own web pages, backups, log files and host settings can't be reached through Plundarr, because they can reveal the real keys. A device key still gives full control of the library, so treat it like a password. Radarr's and Sonarr's own keys work too, each only on that server's address here and only in the `X-Api-Key` header, with the same limits. An app at home that is still linked straight to them can also use those keys to find Plundarr's encrypted address and get a key of its own there.

## Playing a download before it finishes

Plundarr hands a film to Jellyfin while it is still on its way, as if it were complete, so every app can play, convert or cast it. The download itself goes on as usual. When Radarr or Sonarr has imported the real file, the stand-in disappears and your place in the film stays.

**Torrents, with qBittorrent.** Plundarr asks for the start of the file first, waits for each part to arrive and checks it. Skipping far ahead waits until the download gets there. Plundarr also gives torrents to qBittorrent itself, asking for the start first, and puts them in your library the moment they finish. The library and qBittorrent then have the same file under two names, so sharing goes on and it takes no extra space. Such a torrent gets the category Radarr or Sonarr uses with `-imported` behind it. When qBittorrent stops it because it was shared enough, Plundarr removes it from there; the library keeps the film. When you ask for a title and its torrent has few seeders, or hasn't got going after five seconds, Plundarr starts another one of the same quality beside it, if there is one. It keeps the first that can be played and removes the other with its files. A torrent you pick yourself is left alone.

**Usenet, with SABnzbd.** Plundarr reads the film straight from your Usenet provider while SABnzbd downloads it, so it starts within seconds and you can skip anywhere at once. Give Plundarr SABnzbd's settings folder at `/engines/sabnzbd`, read-only. It takes the provider's address and login from there, so there is nothing to sign in to, and it notices when you change them.

- Leave connections free for it: SABnzbd's and Plundarr's (`PLUNDARR_USENET_CONNECTIONS`) together have to stay under what your provider allows. SABnzbd is often just as fast with 20.
- Plundarr then also sends Usenet downloads to SABnzbd itself and puts them in your library as soon as they finish, with the names from your Radarr or Sonarr settings. Releases with missing parts are skipped first. A better release takes the place of the old file once Radarr or Sonarr agrees that it is better; the old one only goes when the new one is next to it. Subtitles in the download are saved next to the video. Anything out of the ordinary (an old file with subtitles of its own, a recycle bin, a special without a number, a name Plundarr isn't sure about) is still left to Radarr and Sonarr. Settings > Downloaders > Save Usenet downloads hands all of it back to them.
- Compressed releases, mostly old ones, can't play before they are unpacked. The button says to wait for the download.
- Password-protected releases work when the password came with the release.

**Finding releases.** Plundarr reads the list of indexers from Prowlarr's own folder (`/engines/prowlarr`, read-only) and asks them itself, all at once. That saves the two seconds that Prowlarr leaves between questions. Sites that need signing in or check for a person, and any indexer that doesn't answer, still go through Prowlarr, and Radarr and Sonarr keep using it for new releases. Set `PLUNDARR_INDEXERS` to `prowlarr` to send every search through Prowlarr again.

**When Prowlarr is away.** Plundarr keeps its own copy of the indexers with their keys, the descriptions of all sites and the forms to add one (`indexers.json`, `indexer-sites.gz` and `indexer-kinds.gz` in the config folder, so keep that folder private). While Prowlarr doesn't answer, searches go on, the indexer screens show the copy without the keys, and an indexer can be tested, added, changed or removed. Prowlarr hears of it when it is back. Site descriptions then come from the same place Prowlarr gets them. Indexers that check for a person can't be asked without Prowlarr.

Every few hours each indexer is asked the same question both ways, and `ledger.json` counts whether the answers match.

**Letting Radarr and Sonarr search through Plundarr.** Off unless you turn it on. `PUT /plundarr/v1/indexers` with `{"feeds": true}`, signed in as an admin, points their indexers at Plundarr and stops Prowlarr from handing out its list. `{"feeds": false}` puts it all back, and needs Prowlarr to be there. Without signing in, set `PLUNDARR_FEEDS` to `on` or `off`: Plundarr then makes it so half a minute after it starts, and tries again every ten minutes until it works. `PLUNDARR_INNER_URL` is the address they reach Plundarr at, `http://plundarr:7575` unless you set it.

**New releases.** Plundarr reads the newest releases of every indexer each ten minutes. When something you follow is among them, it looks everywhere for the best release and takes it, with the quality, size and delay settings from Radarr and Sonarr. Those two keep watching as well and see what Plundarr sent, so nothing is taken twice and nothing is missed when one of them is down. To leave it to them alone, an administrator sends `PUT /plundarr/v1/watching {"own": false}`.

**Reading names.** Plundarr reads clear release names itself: the title, year or episode, quality and custom formats. Names with another language, fansub numbering, dates or anything else out of the ordinary are still read by Radarr and Sonarr, and so are all of them when a custom format goes by something other than the name. `PLUNDARR_NAMES=arr` leaves every name to them.

**The lists.** Plundarr keeps its own copy of Radarr's and Sonarr's lists and works out the wanted list and the calendar from it. Every hour it compares those with their answers; `GET /plundarr/v1/library` tells an administrator whether they are the same. Radarr and Sonarr stay in charge, but when one of them is down, the apps still get its lists, wanted list and calendar from the copy. Plundarr also looks up the episodes of your shows at [TVmaze](https://www.tvmaze.com) and compares them with Sonarr's. TVmaze gets the shows' TheTVDB numbers.

**Adding something while Radarr or Sonarr is down.** The search then answers from TVmaze for shows, and from [TMDB](https://www.themoviedb.org) for movies. Plundarr keeps what you add, lists it with the others, and hands it over as soon as Radarr or Sonarr is back. Nothing is downloaded for it before then.

**Changing something while Radarr or Sonarr is down.** Following a title, season or episode, its quality, folder and tags, removing a title or its files, and quality profiles, formats, tags and root folders can still be changed then. Plundarr makes the change in its copy and passes it on when that server is back.

**Videos that would stutter.** Some H.265 mp4 files lack the table that says when each picture is shown, so they stutter on every device. Plundarr checks every mp4 it saves, and soon after also those that Radarr or Sonarr took in, and adds the table (about ten seconds a film; picture and sound stay as they are). It works on a copy, so a torrent that is still shared isn't touched. On a disk with shared copies, such as Btrfs, that takes hardly any space. On others the copy needs as much again while a torrent is shared, and Plundarr leaves the file alone when less than 20 GB would stay free. Before it is saved such a file can't be watched: Plundarr picks another release for that where there is one.

**When Radarr or Sonarr is away.** Searching, downloading and saving go on with what the copy of their lists and settings says (keys and passwords are left out of it). A finished file gets the same name and folder as they would give it, and replaces an older one only when it is better by the title's quality profile. New episodes come from TVmaze, under the number Sonarr would give them. Once the server is back it is told what came. While it is there it decides, and Plundarr counts whether it would have done the same.

A film that comes out or an episode that is on counts as such right away. After six hours the details of titles are renewed as well, from TMDB and TVmaze, and films that are new in a followed collection are added. Following a collection, naming, quality sizes, the delay profile and excluded titles can be changed all the time; the server hears of it later. Import lists wait until it is back.

The rest is answered as well: the queue (from the download clients themselves), history and blocked releases, files and what their names should be, what is in a folder, health, disks, and the screens with indexers, download clients, lists and notifications. Things can be taken out of the queue, blocked or allowed again, saved by hand, searched for and renamed, and settings can be changed. A download that got stuck is looked after in the same way. What Plundarr can't do it doesn't claim: such a request fails as it would without the copy. Once an hour, while the server is there, Plundarr answers a number of the same questions itself, and counts in `ledger.json` where the answers differ.

**The language keeper.** `keeper/keeper.py` runs beside Plundarr as a small program of its own, in the image `onerahmet/openai-whisper-asr-webservice`, and looks at what a name can't tell. It gives a new foreign show the profile "Any, no English version" when no release of it has English sound, and looks again every week. It listens to every new film and episode. Without English sound it must have English subtitles that follow the speech (within 0.4 seconds, with no drift). If they are missing, it takes them from Jellyfin's subtitle service and moves them into place. If none fit, it sets the file aside for two weeks, refuses that release and has another one looked for, three times at most. What it can't solve it leaves in `notices.json` in Plundarr's config folder, and Plundarr shows that among Sonarr's or Radarr's warnings. It asks Radarr and Sonarr through Plundarr with their own keys, so it goes on while they are away. Set `VIA` to nothing to let it ask them directly. Where the only English subtitles are Blu-ray pictures, it also has Jellyfin take them out of the file ahead of time, while nobody is watching, so they show at once in the apps.

**Fixes from Jellyfin.** `jellyfin-watch` is a separate small service for people who run their own version of Jellyfin and don't want to follow every release. Twice a day it reads Jellyfin's code, its security reports and the public CVE list, and picks out what is worth having by fixed rules, without any AI:

- A security report counts when the version you run is in its range and the code it points at is still there.
- Any other change is judged by its code, in `jellyfin-watch/judge.py`. It gets points for what the code does: who may do something, file paths, what is stored or deleted, things that may be missing, how things wait for each other, how something is played. Being in a stable release, having a test and a title that says "crash" add to that. It is told about from 6 points.
- Then it is compared with your own server: your log, what your files are, what gets converted, your settings, plugins and apps. That gives one of four answers, with the reason: it happens to you, you use this, it could affect you, or it doesn't affect you. A security hole is only ruled out if nobody can use it here.
- It then tries whether the change fits your version. That compares text only. It doesn't build or test anything.

Nothing is dropped without a word. What the rules can't judge and what doesn't affect you have their own lists in the report, and so does what was left out: changes without program code, and large ones in which nothing looks like a repair.

What it knows about your server is in `config/plundarr/notices/jellyfin.json`. Plundarr Server writes that once a day with the Jellyfin key it already has, when nobody is watching. It holds numbers and names of programs, no titles, people or addresses. The service itself has no key.

It asks Jellyfin which version it is, or looks at your own one with `OURS_REPO` and `OURS_REF`. What it finds is shown under Settings, System, Needs a look, and the phone app tells about it when "Other server warnings" is on. The full list is `report.md` in its own folder. A fix leaves the list by itself once your version has it. To turn one down, put its id on a line in `settled.txt` in the same folder. It changes nothing else, and it says so when it hasn't been able to look for a week.

It can still be wrong. In a trial with 53 serious fixes whose titles say little, it told about 46 and put 7 with the ones it can't judge. A problem that leaves nothing in the log can only be "you use this" or "could affect you".

**Still left to Radarr and Sonarr.** `ledger.json` in the config folder counts by day what Plundarr did itself and what it left to them, with the reason. For changes, unclear names and files it isn't certain of, they decide, and Plundarr counts whether it would have come to the same. What they download and save by themselves is counted as left to them too.

For movies this needs a TMDB API key of your own, which is free for personal use. Enter it on the website under Settings, Servers, Movie details, or set `PLUNDARR_TMDB_KEY`. The key stays on the server and is never shown again. With a key, Plundarr also asks TMDB about your movies once a day and compares its details with Radarr's.

Information and pictures from TVmaze are used under [CC BY-SA](https://creativecommons.org/licenses/by-sa/4.0/). This product uses the TMDB API but is not endorsed or certified by TMDB.

For both:

- Radarr, Sonarr, the download client, Jellyfin and Plundarr must all see your media folder at the same path, such as `/data`.
- An app that is linked straight to Radarr or Sonarr finds Plundarr by itself when it runs on the same machine, on port 7575. Otherwise add the device to Plundarr.
- Apps ask `GET /plundarr/v1/arriving` what can be played (`?engine=radarr&id=5` for one title), and start it with `POST /plundarr/v1/arriving/play`.

## Settings for the container

| Variable | Default | What it is |
|---|---|---|
| `PLUNDARR_LISTEN` | `:7575` | Address and port |
| `PLUNDARR_CONFIG` | `/config` | Plundarr's own settings and backups |
| `PLUNDARR_DATA` | `/data` | Your media, used to make folders during setup |
| `PLUNDARR_ENGINES` | `/engines` | The other servers' config folders |
| `PLUNDARR_COMPRESSOR_URL` | none | Where the compressor is, such as `http://compressor:7576` |
| `PLUNDARR_RADARR_URL`, `_SONARR_URL`, `_PROWLARR_URL`, `_JELLYFIN_URL` | | Addresses. Can also be set in Plundarr |
| `PLUNDARR_RADARR_KEY` and so on | | API keys, when the config folders aren't shared |
| `PLUNDARR_QBITTORRENT_URL` | | Turns on playing torrents before they finish, for example `http://192.0.2.10:8080` |
| `PLUNDARR_QBITTORRENT_KEY` | | qBittorrent's API key (5.2 and newer, in its Web UI options). Or use `_USER` and `_PASSWORD` |
| `PLUNDARR_NAMES` | | `arr` has Radarr and Sonarr read every release name |
| `PLUNDARR_UNPACK` | | `leave` keeps Plundarr from turning on Direct Unpack in SABnzbd, which unpacks archives while they come in. It does so once; turned off in SABnzbd afterwards, it stays off |
| `PLUNDARR_STUCK` | | `leave` has downloads that Radarr and Sonarr stopped at wait for you |
| `PLUNDARR_INDEXERS` | | `prowlarr` sends every search through Prowlarr |
| `PLUNDARR_FEEDS` | | `on` or `off`: whether Radarr and Sonarr search through Plundarr. Empty leaves it as it is |
| `PLUNDARR_INNER_URL` | `http://plundarr:7575` | Where Radarr and Sonarr reach Plundarr |
| `PLUNDARR_SABNZBD_CONFIG` | `/engines/sabnzbd/sabnzbd.ini` | SABnzbd's settings file. When it is there, films play from Usenet before they are complete |
| `PLUNDARR_USENET_CONNECTIONS` | `30` | How many connections to the Usenet provider Plundarr may use |
| `PLUNDARR_ARRIVING` | `/data/arriving` | Where the stand-ins for unfinished downloads go. Jellyfin has to see it at the same path |
| `PLUNDARR_SELF_URL` | `http://plundarr:7575` | Plundarr's address as Jellyfin sees it |
| `PLUNDARR_JELLYFIN_BACKUPS` | found by itself | Jellyfin's backup folder |
| `PLUNDARR_CA` | `ca.crt` in the config folder | Your own certificate authority, handed to phones |
| `PLUNDARR_PUBLIC_URL` | | Plundarr's https address on the internet, for example `https://plundarr.example.com`. See below |
| `PLUNDARR_FILMS_URL` | | Where films come from when the public address shouldn't carry them, for example `https://films.example.com:44444`. See below |
| `PLUNDARR_PROXIES` | | Addresses or networks of the web server in front of Plundarr, separated by commas. Only these are believed when they say who is calling |
| `PLUNDARR_CAST_URL` | | Plain address for Chromecasts and Samsung TVs |

## Reaching it from outside

Put a web server that has a real certificate, such as Caddy, in front of Plundarr and forward only port 443 of your router to it. Then set `PLUNDARR_PUBLIC_URL` to that address and `PLUNDARR_PROXIES` to the address the web server calls from. Don't forward Plundarr's own port, or those of Radarr, Sonarr and Jellyfin.

- Everyone outside has to sign in, and Jellyfin is reached through Plundarr, under `/jellyfin`. Its list of users and its admin pages stay closed there.
- After ten wrong tries an address has to wait. Radarr's and Sonarr's own API keys aren't accepted from outside, only those Plundarr gave to a device.
- Setup, servers, backups, logs and adding a device work only at home. Your own public address doesn't count as home, because providers often share one between customers. Let the name lead straight to the server in your own network.
- When the provider keeps port 443 closed, a service such as Cloudflare can pass visitors on to a port that is open. Films shouldn't go through it, so give them an address of their own in `PLUNDARR_FILMS_URL`, straight to your house. Whoever plays something is sent on to it, without seeing it. Only films and sound answer there, with a sign-in.
- Linked phones and TVs are told the address when they are at home, try it, and use it from then on, so what they send is encrypted both at home and outside.

## Making old files smaller

Films and episodes in H.264 take two to five times the space they need. Plundarr can turn them into HEVC on the server's graphics chip, for what is in the library and for every new download. It is off until you turn it on, and needs a second container, `compressor` (see `compose.example.yml`), with Jellyfin's ffmpeg and an Intel graphics chip that encodes HEVC in 10 bits (7th generation or newer).

- **It tries first.** Four pieces of the file are made smaller at several qualities and compared with the original by VMAF, a score for how alike two pictures look to people. The smallest one that scores 95 of 100 is used. A file that wouldn't become at least a quarter smaller that way, such as a grainy film, is left as it is.
- **It checks afterwards.** Every picture has to be there at its own time; sound, subtitles, chapters, names and languages have to be the same as before; and six pieces of the finished file are scored again. Only then does it take the original's place.
- **It gives way.** The work stands still within two seconds after someone starts to watch, at once when a film is opened through Plundarr, and while a download is being unpacked. Other jobs on the server can hold it too, by touching `<config>/compressor/hold` at least every five minutes. If Plundarr itself stops, so does the compressor.
- **Everything still knows the file.** It keeps its name and place, so Jellyfin keeps what was watched, and Radarr and Sonarr don't download it again.
- **Originals are kept for 7 days** (0 to 90), in a folder `.plundarr-original` next to the file, and can be put back until then. After that they are gone.
- **Left alone:** AV1, HDR and Dolby Vision, interlaced video, files under 1200 kbit/s, new downloads in their first 3 hours, and files that are still shared as a torrent, because the library and the torrent are one and the same on the disk. HEVC over 3500 kbit/s can be included.

`GET /plundarr/v1/compress` says how it is going. `PUT` with `{"on": true, "keep": 7, "also": false}` changes the settings; `also` is for the HEVC files. `POST /plundarr/v1/compress/back` with `{"file": "..."}` puts an original back.

## Downloads that get stuck

Radarr and Sonarr stop at a finished download when anything about it is unclear, and then wait for someone to look. Plundarr settles these itself, a minute and a half after they stopped:

- What was downloaded for a title you have, and is as long as that film or episode should be, goes into the library. That covers "matched by ID", episodes without a title yet and odd names.
- What can't be used is removed and blocked, and another release is looked for: programs posing as videos, archives in torrents, samples, files without sound, another film or episode. After three in a week for one title it waits for a new release.
- What isn't needed is taken out of the queue. A torrent stays in the download client and is still shared, in the category with `-imported` behind it.
- A full disk or a folder that can't be reached isn't the download's fault. Plundarr waits, and after an hour it says so among the server's warnings.

Torrents are looked at as soon as their list of files is known, so a fake is gone within seconds. A torrent from more than a day before its episode is on is refused too, unless you picked it or it is anime, and so is one that got nothing for six hours. Downloads that someone put in the client by hand are never removed.

When a Usenet release is packed in archives, Plundarr looks for one that is as good without them first, and takes the packed one only when there is none.

## How fast downloads show up

While something is about to finish, Plundarr asks Radarr and Sonarr to look at their download clients every 5 seconds instead of once a minute. This works with any client. Setting Jellyfin up through Plundarr, or repairing the links on the Servers page, also shortens Jellyfin's wait for new files from 60 seconds to 2, unless you chose another value.

## Working on it

The server is Go with only the standard library, and the page is plain JavaScript modules in `web/`, with no build step. `go test ./...` runs the tests. Set `PLUNDARR_WEB=web` to serve the page from disk while you edit it.

The other servers keep their own licences (GPL). Plundarr Server only talks to them over their APIs and is MIT like the rest of this repository.
