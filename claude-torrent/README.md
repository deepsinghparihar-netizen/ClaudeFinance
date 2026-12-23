# Claude Torrent

A torrent and file downloader for Android, written in plain Java with no Gradle and no libraries. It was built for a Pixel 7 and uses the same look as Ink Launcher.

Package: `org.claudetorrent`. Minimum Android 8.0. Target Android 14.

## Version history

| Version | Date | Changes |
| --- | --- | --- |
| 1.0 | 19 December 2026 | First version. Torrent engine, web seeds, direct downloads, search across four sources, folder picker saving, foreground service. |
| 1.1 | 23 December 2026 | Favourites. A long-press menu on results with copy, share, open in the browser and open in another torrent app. A source filter on the results line. Sources can be switched off or on. Voice search. Clear and keep-history options for recent searches. Add your own search source by address. |
| 1.2 | 23 December 2026 | DHT, peer exchange, incoming connections with router port mapping, in-order download, download limit, continue after a restart, backup and restore, more sort orders, a test button and link following for your own sources. Light theme, icons in the search box, placeholder rows, in-app messages, sheets that drag closed, a percentage on each download. |

## Build

Run `./build.sh`. It looks for aapt2, d8, zipalign, apksigner and android.jar under `~/android-toolchain`. Set `ANDROID_TOOLCHAIN` to use another folder. It needs a JDK for javac and keytool.

The script writes `Claude-Torrent-1.2.apk` in this folder.

`signing.keystore` signs every version. Keep this file. If it is lost, an update cannot install over the old app and you would have to uninstall first. The first build creates it when it is missing. Its password and alias are both `claudetorrent`. Do not put it in a public repository.

Version 1.0 was built in a Linux cloud container with build-tools 35 and the android-35 platform jar. The script has not been run on the Mac yet.

## Install

Copy the APK to the phone and open it, or run `adb install -r Claude-Torrent-1.2.apk`.

## How to use it

Type in the search box, or paste a magnet link, a .torrent link, a 40 character info hash, or any http or https file link. The Paste button reads the clipboard. Other apps can open magnet links and .torrent files with Claude Torrent, and can share a link to it.

Tap a result to see its files. Untick the files you do not want, then tap Download. The first time, the app asks for a folder through the Android folder picker. After that it offers "Use the same folder" or "Choose another folder". Android does not allow the storage root or the Download folder itself, so pick or create a folder inside one of them.

The Downloads page shows progress, speed and time left. Tap a download for details and actions. Long-press a search result to add it to Favourites, copy or share its link, or open it in the browser or another torrent app. Filter on the results line shows one source at a time. Speak in the search box takes a voice search. Manage holds Pause all, Resume all and Clear finished.

Settings holds:

- Share while downloading, the upload limit and the download limit.
- Wi-Fi only and the number of active downloads.
- Find peers without trackers (DHT), Peer exchange, Accept incoming connections, Continue after a restart.
- The tracker list, Favourites, Keep search history and Sources.
- Theme: Dark, Light, or Same as the phone.
- Save a backup and Restore a backup. The backup file holds favourites, your sources, trackers and settings. It does not hold the downloads list.

A download's sheet has Download in order. With it on, pieces arrive first to last, and a single-file download can be opened before it is complete.

## Where search looks

All four sources carry content that is free to share. The app does not search pirate indexes. A pasted magnet or .torrent link works for anything you are entitled to download.

| Source | What it covers | How it downloads |
| --- | --- | --- |
| Internet Archive | Video, audio, books, software | Torrent with web seed |
| Project Gutenberg | Public domain books | Direct EPUB file |
| F-Droid | Open source Android apps | Direct APK file |
| Official release pages | Ubuntu 26.04, Ubuntu 24.04, Kubuntu 24.04, Debian CD, Debian DVD, Fedora, Arch Linux, Kali Linux | Torrent or magnet read from the page at search time |

Every URL was confirmed on 19 December 2026. Two were left out because they could not be confirmed. The Linux Mint torrent page returned 404. The Tails listing had no .torrent links.

### Adding your own source

Settings, Sources, Add a source takes a name and a search address. Put `%s` where the search words go, for example `https://example.org/search?q=%s`. A feed address works too.

Add several at once takes one source per line, written as `Name | address`. Lines with no name, no `%s`, or a name already in use are skipped.

The app fetches that address as a plain page and lists every magnet link and .torrent link it finds. When the results page has no such links, the app opens up to ten results on the same site whose text contains a search word, and takes the first magnet or .torrent link from each. It does not run scripts, sign in, or pass verification checks. Test this address on the Add a source sheet searches for the word linux and tells you how many links came back. Your sources get the same self-check as the built-in ones. Tap one to switch it off or on.

Long-press any source to remove it. That works for the built-in sources and the release pages too. Bring back the built-in sources appears at the bottom of the list once one is removed.

Your sources are kept in the app's settings, so installing a new version over the old one keeps them. Uninstalling the app deletes them, which is what Save a backup is for.

The app ships with no extra sources and has no block list: any http or https address is accepted. What you add is your choice and your responsibility.

### How the sources stay current

The app tests each source once a day and after every search. A source that fails twice is rested for 15 minutes, and the rest grows up to 6 hours while it keeps failing. A rested source is skipped, so one dead site does not slow a search. It comes back by itself when it answers again. Settings, Sources shows the state of each one. Tap a source there to switch it off or on.

The release pages are read live, so a new point release appears without an app update. A new major version at a new address needs one line changed in `Sources.java`.

There is no AI model inside the app. This is a self-check, which keeps the app free, offline from any account, and private.

### Health labels

10 or more seeds is Healthy. 3 to 9 is Fair. 1 to 2 is Weak. 0 is Dead. A torrent with a working web seed is labelled Web seed and is never called Dead. Results are cached for 24 hours.

## Trackers

The built-in list is in `Trackers.java` and can be edited in Settings. It has seven UDP trackers and one HTTP tracker. None needs an account. The cloud container that built the app only allows port 443, so none of the eight could be reached from there. They are unconfirmed until the app runs on the phone.

## What was tested, and how

Run `tests/run.sh` for the unit and local tests. Run `tests/run.sh live` for the tests that need the internet.

| Check | Result |
| --- | --- |
| Unit tests: bencode, info hash, magnet, piece mapping, web seed URLs, UDP packets, announce escaping | 68 passed, 0 failed |
| Local integration: web seed download, repair of a damaged piece, file selection, peer download from a local seeder with one corrupted piece, magnet metadata, UDP tracker announce and scrape, direct file resume | 30 passed, 0 failed |
| Network tests: a DHT lookup that follows one local node to a closer one and announces to it, a peer that dials in to our listener, in-order piece requests | 13 passed, 0 failed |
| Live: all four sources searched, Big Buck Bunny torrent parsed, a 15.5 MB Internet Archive item downloaded | 15 passed, 0 failed. 30 of 30 pieces verified. Average 842 KB/s, peak 2,907 KB/s |
| Live swarm: Debian netinst, 794,820,608 bytes | 3 passed, 3 failed. The web seed gave 404 MB in 120 seconds, average 3,448 KB/s, and the re-check agreed. No tracker answered and no peer connected, because the container blocks every port except 443 |
| Emulator, Android 13: install, search list, detail sheet, notification permission, folder picker, torrent download, direct download, pause, force stop, resume with re-check, remove with and without files, magnet and .torrent intents, settings, rotation, install over the old version | All worked. Downloaded files matched the source SHA-1. No crash in the log |

## Not tested yet

- A real Pixel 7. Everything above ran in an emulator or on a desktop JVM.
- Real peers and the UDP trackers. The peer code is proven only against the local test seeder.
- The real DHT network. The lookup is proven only against two local test nodes.
- Peer exchange. No test peer sends it.
- Router port mapping (UPnP). It needs a home router.
- Continue after a restart, backup and restore, the light theme, voice search and the other 1.1 and 1.2 screens on a real phone.
- Magnet links that need metadata from a live swarm.
- Uploading to real peers.
- Open folder and Open file.
- Wi-Fi only and the active download limit.
- The lost folder flow and the low space warning.
- Gutenberg and F-Droid downloads on the phone. Their searches and links were tested from the desktop.
- A phone restart during a download.
- `build.sh` on the Mac.

## Known gaps

- No protocol encryption. Peers that demand it will refuse the connection.
- No IPv6 peers.
- The DHT only asks. It does not answer other nodes' questions, so it is a guest on the network.
- Peer exchange only listens. The app does not send its own peer list.
- No feed watching. A feed address can be added as a search source, but new items are not fetched by themselves.
- No sort by date. The sources do not all give a date.
- The screens do not draw behind the status and gesture bars, and there is no predictive back animation.
- Type marks on results are words (Film, Audio, Book, App), with no drawn glyphs.
- When a file is unticked, the pieces that overlap a wanted file still write a small part of it.
- The folder picker cannot use the storage root or the Download folder itself.
- Open before complete works for single-file downloads only.

## Improvements made before 1.0

Design:

1. Thin dividers between rows in place of boxes.
2. Tabular figures, so numbers do not shift as they change.
3. Clay focus ring and clay cursor on the search box.
4. A sweeping bar while a search runs.
5. Coloured dots for health: sage, kraft, red.
6. A sage bar on finished downloads.
7. Touch targets of 48 dp for Settings and Manage.
8. Sheets slide up and fade the page behind them.
9. Recent searches on the empty home page.
10. A light haptic on the main actions.

Function:

1. Direct downloads of plain web files, with resume.
2. Sources that test themselves, rest when broken and return when working.
3. Release pages read live at search time.
4. Paste button, and a bare info hash works as input.
5. Share a link from another app to start a download.
6. Pause all, Resume all and Clear finished.
7. A direct file never overwrites an existing file of the same name.
8. Web seeds retry failed pieces and remember redirects.
9. Trackers are told when a download stops.
10. Built-in trackers are added to magnets that have none.
11. Metadata is served to other peers.
12. Long-press a result to copy its link.

## Handover notes

### The look

Everything is drawn in code. There are no layout XML files. `Tokens.java` holds the palette and sizes, and `Ui.java` holds the builders for text, buttons, rows, chips, bars and sheets.

| Token | Value |
| --- | --- |
| Background | #000000 |
| Card | #1C1B19 |
| Clay accent | #D97757 |
| Ivory text | #F4F3EE |
| Sage | #9CBF9F |
| Kraft | #D4A27F |
| Red | #E0604F |

Titles use Source Serif 4. Body text uses the system font. Sheets are overlays inside the one activity.

### The engine

The engine has no Android imports, so it runs on a plain JVM for tests.

- `Bencode`, `Meta`, `Magnet`: parsing. The info hash is taken from the exact bytes of the info dictionary.
- `Tracker`: HTTP and UDP announce and scrape.
- `Peer`: the peer wire protocol and the metadata extension.
- `WebSeed`: HTTP range requests for pieces.
- `Dht`: finds peers through the DHT network. Its bootstrap addresses are at the top of the file.
- `Listener` and `Upnp`: accept peers that connect to us, and ask the router to open the port.
- `Download`: one download. It picks pieces rarest first, checks each with SHA-1, and bans a peer after three bad pieces.
- `Storage`: the interface for file access. `DiskStorage` is for tests. `SafStorage` writes through the Android folder picker.

On Android, `Engine` keeps the list and saves it, `TorrentService` keeps downloads alive, and `MainActivity` is the whole interface.

### Adding a search source

Write a class that implements `Search.Provider` with four methods: `name`, `covers`, `search` and `probe`. Add it to `Search.PROVIDERS`. The self-check, the rest timer and the Sources page pick it up with no other change. Only add sources whose content is free to share.

## Rules this code follows

The code was written from the public BitTorrent specifications: BEP 3, 5, 9, 10, 11, 12, 15, 19, 23, 47 and 48, and the UPnP Internet Gateway Device specification. Nothing was copied from another app. There are no ads, no accounts, no analytics and no paid services.

## Licences

Source Serif 4 is used under the SIL Open Font License. The licence text is in `assets/licences/SourceSerif4-OFL.txt`.
