# Technical notes

Details for developers: what was tested, what Music and iTunes allow over DACP, how to build, and how the code is laid out. For using the app, see the [README](../README.md).

## Platforms
- **Mac:** Music **1.6.6** on macOS **26.7**. Everything below was tested here.
- **Windows:** iTunes for Windows speaks the same DACP protocol and pairs the same way, and the app has no Mac-only code. **Not yet tested on Windows.** Things to check there:
  - Bonjour must be running (it installs with iTunes), and Windows Firewall must allow iTunes on your private network.
  - iTunes may not support every request that Music does. The limitations and protocol notes below were measured against Music on a Mac; iTunes may differ, for example in how `cue`, `playqueue-edit` and quoted query strings behave, and in whether `server-info` reports MAC addresses for Wake-on-LAN.
  - Whether the newer Apple Music app for Windows accepts remotes at all is unknown.
- **Client:** Android 10+ (minSdk 29), targetSdk 36. Tested on a Pixel 10 and Pixel 6a (Android 17) and a Galaxy Tab S6 (Android 12).

## What it does
- Pairs with Music or iTunes via the 4-digit code. Pairing requests are only accepted while the pairing screen is open.
- Play/pause, next, previous, seek, volume, shuffle, repeat.
- Now Playing with artwork and Music's Up Next list (read-only).
- Media session: notification shade, lock screen, and **volume keys control the computer** (remote playback device).
- **Library categories like Music's sidebar:** Playlists, Artists, Albums, Songs, Music Videos, Genres, Compilations and Composers. Artists, Genres and Composers open to their albums; an album page has **Play** and **Shuffle** buttons and lists songs in disc and track order.
- **Songs** sorted by **Title**, **Artist** or **Recently Added**, like Music's Songs view. Search covers titles, artists and albums. The list is a local cache (about 9,000 songs load from Music in under a second), so scrolling never touches the network.
- **Playlists and playlist folders.** A folder opens to its playlists, followed by all of their songs, as in Music.
- **Play and Shuffle buttons** on every album, playlist and folder page. As in Music, Play starts at the top with shuffle off; Shuffle turns shuffle on and starts on a random song.
- Tapping a song plays it with the rest of its list queued after it, so Next works:
  - **Songs and search:** the tapped song starts and the library follows in Music's own Songs order (artist, then album). With the Artist sort, Next is the row below; with Title or Recently Added, Next still follows artist order (see limitations). Tapping a song replaces Music's Up Next.
  - **Albums:** the tapped song starts and the album follows in track order.
  - **Playlists and folders:** play from the tapped row onward. Music only accepts jumps of under 100 rows, so for a song further down a long list the computer briefly plays a waypoint song every 99 rows (about 0.4 s each; row 542 of 548 takes about 3 s).
  - With shuffle on, the rest of the list plays shuffled. For playlists the app turns shuffle off for the jump and back on afterwards.
  - If Music lands on a different song (for example the cache is out of date), the app plays just the tapped song and refreshes the list.
  - Apple Music streaming tracks in your library play like local ones.
- **Tablets:** in landscape, Now Playing fills one half of the screen and the library and search the other. Portrait and phones use tabs.
- Reconnects by Bonjour service name, so the computer's IP can change. Clear states for "not on Wi-Fi", "VPN on", "computer asleep or Music closed" and "Music forgot this remote". Includes a Wake-on-LAN button.
- Battery: disconnects after 10 minutes of the computer being paused while the app is in the background, and stops retrying after 2 minutes when the computer can't be reached in the background.

## Limitations (measured on Music 1.6.6 for Mac)
- **Adding to Up Next isn't possible.** Music answers `playqueue-edit` (modes 0/3/4) with 404, and `playqueue-edit mode=2` and `cue command=add` with 204 without changing the queue.
- **Next follows Music's Songs order.** After a tapped library song, Music continues in its own artist/album order whatever sort the request asks for, so with the Title or Recently Added sort, Next isn't the row below.
- **Albums don't stop at the last track.** Music continues into the next albums in its library order after an album ends.
- **Playlist Shuffle picks its first song from the first 100 rows.** Music keeps whatever song is already playing at the front of a new shuffle order, so the app chooses the first song with a jump, and Music only accepts jumps of under 100 rows. In a list longer than 100 songs the first song comes from the top 100; the rest of the list is shuffled normally.
- **Slow streams can stall jumps.** Music ignores jumps while an Apple Music stream is loading, so the app waits (up to 10 s) for the first song to start. If Music hangs loading that song, it ignores all commands until it gives up and moves on; a playlist tap or Shuffle then starts on the wrong song.
- Shuffle and repeat are ignored by Music for some Apple Music contexts (seen with an Apple-curated playlist). The app reads state back and tells you when that happens.
- Headset and hardware media keys go to whichever phone app last played audio (Android routes them by local playback history), not to this remote. Volume keys also go to a phone app while it is playing. The notification and lock-screen controls are unaffected.
- The notification's output chip says "This phone" although playback is on the computer (cosmetic).

## Build

Install the **release** APK. The debug APK contains an exported test-only activity that can import a pairing.

Needs JDK 17+ and the Android SDK (platform 36, build-tools 36). Create `local.properties` with `sdk.dir=<path to your SDK>`.

```bash
./gradlew :protocol:test :app:testDebugUnitTest
```

```bash
./gradlew :app:assembleRelease
```

The release APK (about 3 MB) is `app/build/outputs/apk/release/app-release.apk`.

### Release signing
Published APKs are signed with the project's release key, so each new version installs over the last. Android only accepts an update signed with the same key, so **back up the keystore and its password**: if either is lost, existing users have to uninstall before installing a newly signed version.

- Keystore: `~/.android/musicremote-release.jks` (outside the repo; override with `-Pmusicremote.keystore=<path>`), key alias `musicremote`.
- Password (the keystore and the key use the same one): the `MUSICREMOTE_KEYSTORE_PASSWORD` environment variable or, on macOS, the Keychain item `musicremote-release`.
- With no keystore or password found, the release build falls back to the debug key and Gradle prints a warning. Don't publish that build.

To create a key on a new setup (on macOS), store a password in the Keychain (it prompts for it):

```bash
security add-generic-password -a "$USER" -s musicremote-release -w
```

Then create the keystore, entering the same password when asked:

```bash
keytool -genkeypair -v -keystore ~/.android/musicremote-release.jks -alias musicremote -keyalg RSA -keysize 4096 -validity 10000 -storetype PKCS12 -dname "CN=Music Remote"
```

Check which key signed an APK:

```bash
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

## Verification status
On real devices against a ~9,000-song library in Music on a Mac (nothing has been tested on Windows yet):
- Pairing from the app with code entry in Music, using a separate secret GUID; NsdManager discovery; pairing survives app restart and reinstall.
- Music relaunch: Music re-advertises under the same service name on a new port, and the app reconnects.
- Songs list scrolling on a Pixel 10: 0.4% janky frames, 5 ms median frame time.
- Now Playing position, artwork, shuffle/repeat state and volume match Music. Notification play/pause, lock-screen media card and volume keys work.
- Tap-to-play with Next for library songs, search results, playlists, rows deep in a 548-song folder, playlists inside folders, shuffle on (including row 0), and two quick taps in a row.
- Title / Artist / Recently Added sorting matches Music's order.
- Library categories on the tablet and Pixel 6a: album Play, Shuffle and track taps play in track order.
- Playlist Play and Shuffle on a playlist and a folder: Play starts row 1 with shuffle off; repeated Shuffle taps start different songs, and Next continues shuffled within the playlist.
- Landscape two-pane layout on a Galaxy Tab S6, with all Now Playing controls on screen.
- Unit tests: 16 protocol tests (DMAP, pairing, request lines) and 3 app tests.

Not yet verified: Windows and iTunes, a full Mac restart, Mac sleep and wake, an IP change, background battery use, and whether waypoint plays during long playlist jumps add to Music's skip counts.

## Layout
- `protocol/`: pure Kotlin/JVM. DMAP codec, pairing hash and `/pair` server, DACP client, unit tests.
  - Uses a small raw-socket HTTP client instead of OkHttp. Music returns **HTTP 500** if the quotes in `playspec?...='dmap.persistentid:0x…'` are percent-encoded, and OkHttp always encodes `'` in query strings.
- `app/`: Compose UI (Material 3, dynamic color), `ConnectionManager` (discovery, login, long poll, reconnect, idle, tap-to-play), Media3 `MediaSessionService` with a `SimpleBasePlayer` that mirrors the computer, Room cache with Paging, and an artwork cache.
- `phase0/`: the Python feasibility probe and its findings ([`phase0/RESULTS.md`](../phase0/RESULTS.md)).

## Protocol notes (verified on Music 1.6.6 for Mac)
- Music advertises `_touch-able._tcp` **only once at least one remote is paired** (and again by itself after a relaunch), on a **dynamic port** that changes every launch (not 3689). The instance name is the `servicename` Music sends to `/pair`; the app stores that. Release builds never store or reuse the computer's IP (debug builds keep one only so an emulator can connect).
- Home Sharing is not required.
- `/login?pairing-guid=0x…` → `mlid`. A new login ends other sessions using the same GUID. `server-info` reports `mstm` 1800 (session timeout) and `msma` MAC addresses (used for Wake-on-LAN).
- The pairing GUID (`cmpg`) is a random secret separate from the public `Pair` TXT value.
- `playstatusupdate?revision-number=N` long-polls; revision 1 answers immediately.
- `nowplayingartwork` returns 404. Artwork comes from `/databases/{db}/items/{itemId}/extra_data/artwork`, using the item id from `canp`.
- `canp` container fields are 0 even when playing from a playlist; the item id is reliable (and is 0 for some Autoplay tracks).
- Playing a row: `playspec` with `container-item-spec` queues only that song. Library songs use `cue?command=clear` + `cue?command=play&query=(mediakind 1,32)&sort=name&index=N`, where N is the song's row in `containers/{base}/items?sort=name&query=(same)`. Albums use `cue?command=play&query='daap.songalbumid:<id>'&sort=album&index=N`. Playlists and folders use container-only `playspec`, then `playqueue-edit?command=playnow&index=K` (K ≤ 99, 0.4 s apart). Details in `phase0/RESULTS.md`.
- Folders have no flag; a container is a folder when other containers name it as `mpco` (parent). Date added is `asda`.
- Volume: `setproperty?dmcp.volume=N` (0–100). Shuffle/repeat: `dacp.shufflestate` / `dacp.repeatstate`.

## Android requirements checked
- Foreground service type `mediaPlayback` with `FOREGROUND_SERVICE_MEDIA_PLAYBACK`. Media3 promotes the service while the computer is playing. On Android 12+ it can't start a foreground service from the background, so if the computer starts playing while the app has been closed for a while, the notification may appear without foreground status.
- Media-session notifications are exempt from the Android 13 notification permission.
- Local network access: no runtime permission is needed at targetSdk 36. Android's local network protection becomes mandatory for later target SDKs; revisit before raising targetSdk.
- No cleartext network-security config is needed: DACP traffic uses raw sockets, not an HTTP stack.
- The pairing GUID is encrypted with an Android Keystore AES-GCM key. App data is excluded from cloud backup and device transfer, and the GUID is never logged.

## Rules kept
LAN only (the pairing server rejects non-private addresses); nothing in the computer's library is modified (read-only DMAP queries plus transport commands).
