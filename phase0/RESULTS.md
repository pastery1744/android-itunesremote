# Phase 0 results

Environment: macOS 26.7, Music 1.6.6. iTunes for Windows uses the same DACP protocol, but none of these findings have been checked against it yet. The probe (`dacp_probe.py`) ran on the same Mac and talked to Music over its LAN address, not loopback.

| Step | Result |
|---|---|
| 1. Advertise `_touch-remote._tcp`, Music shows it | PASS |
| 2. Pair with 4-digit code | PASS: `GET /pair?pairingcode=…&servicename=<16 hex>`, UA `Music/1.6.6 (Macintosh; OS X 26.7)`; `cmpa{cmpg,cmnm,cmty}` reply accepted |
| 3. Discover, login, play/pause | PASS: `/login?pairing-guid=0x…` returns `mlid`; `playpause` returns 204 both ways |
| 4. Play status | PASS: `playstatusupdate?revision-number=1` returns `cmst` with caps/cann/cana/canl/canp/cant/cast/cash/carp; volume via `getproperty?properties=dmcp.volume` |
| 5. Streaming playlist list and play | PASS: an Apple Music subscription playlist (100 tracks, all streaming, no local files) listed 100/100 via DACP, and `playspec` on track 1 played it |

## Findings that matter for the Android app
- Music advertises `_touch-able._tcp` **only after a remote is paired**. Before that, nothing listens. After a Music relaunch it re-advertises by itself under the same name.
- The port is **dynamic** and changes every launch, not 3689. Always resolve via NSD; never hard-code.
- `_touch-able` instance name == the `servicename` sent to `/pair` (persist this). TXT has `DbId`, `CtlN` (library name), `DvTy=Music`.
- Home Sharing was **not** needed.
- DACP item rows do not flag streaming vs local; both are `aeMK=1` "file" items. Streaming tracks are listed and playable like local ones.
- `canp` showed container=0 / container-item=0 even when playing from a playlist; the item id is reliable, the container fields are not.
- The database can hold more items than the base container (songs that exist only in subscription playlists). Size the cache for the database count.
- A ~9,000-row base container (1.6 MB DMAP) came back in under 0.1 s unpaged.
- `server-info` reports `mstm: 1800`, probably a 30-minute session timeout, and `msma` values that look like the Mac's interface MAC addresses (used for Wake-on-LAN).
- `.local` lookup via the system resolver took ~16 s; use the address NSD hands back.
- The probe reused the public `Pair` TXT value as the login GUID, as old clients did. The Android app generates a separate secret `cmpg`; pairing that way was later verified on a phone.
- A new `/login` with a pairing GUID ends any other session using the same GUID. Each paired device has its own GUID, so this only matters when test devices share one pairing.

## Playing a song in context (found during phone testing)
- `playspec` with `container-item-spec` or `item-spec` queues **only that song** (Up Next: `curr` 1, nothing after), for the base library and for playlists. `playqueue-edit command=add mode=1` (with or without `queuefilter=playlist:`) does the same.
- `playspec` with only `container-spec` queues the whole container from row 0 (`main` section, shown 100 at a time). This also works for playlist folders, whose rows are the union of their playlists.
- After that, `playqueue-edit?command=playnow&index=N` jumps N rows ahead with the rest still queued, but only for N < ~100 (the loaded window), and only after a short gap (~0.4 s); with no gap it silently stays on row 0. Larger N is ignored. Jumping in steps of 99 reaches any row but briefly plays each waypoint song. Whether that increments skip counts was not tested.
- `cue?command=clear` then `cue?command=play&query=('com.apple.itunes.mediakind:1','com.apple.itunes.mediakind:32')&index=N&sort=name` starts library song N. N is the row in `/databases/{db}/containers/{base}/items?…&type=music&sort=name&query=(same)`; checked at rows 150, 5000 and 9000. That is Music's own name order (ignores "The").
- Whatever `sort` is sent (`name`, `artist`, `album`, `dateadded`, `releasedate`), Music then continues in the **base container's default order**, which is Music's Songs order (artist, then album). So Next after a tapped song follows that order.
- Shuffle on: `cue` play still starts the tapped song and shuffles the rest. Playlist jumps would land on the wrong row of a shuffled queue, so the app sets `dacp.shufflestate=0`, jumps, then sets it back to 1; Music keeps the current song and reshuffles the rest.
- Albums: `cue?command=clear`, then `cue?command=play&query='daap.songalbumid:<unsigned album id>'&sort=album&index=N` starts track N of the album (rows ordered by disc, then track number), with the rest of the album following in order. After the last track Music continues into the following albums.
- Shuffle and the current song: when shuffle is turned on (or a container is started with shuffle on), the song already playing stays first in the new order, so repeated "start this playlist shuffled" requests kept starting the same song. Turning shuffle off and on, or `cue?command=clear` first, did not reliably change that. Starting unshuffled, jumping to a random row, then turning shuffle on does.
- While a streamed song is still loading (position stays 0), Music ignores `playqueue-edit` jumps and `setproperty` changes. A load took about 5 s at times during testing, and once Music hung on one stream for more than 10 s, ignoring AppleScript's `next track` too, before moving on by itself.
- Containers have no folder flag. A folder is a container that other containers name as their parent (`mpco`).
- Date added is `daap.songdateadded` (`asda`, Unix seconds).

## Not tested
- Whether `_touch-able` comes back after a full Mac restart (a Music relaunch is verified).
- Whether waypoint plays during long playlist jumps add to skip counts.

Fixtures (raw DMAP) go in `fixtures/`, which is git-ignored: they contain library and track names and the Mac's MAC addresses. Pairing state is kept in `~/Library/Application Support/dacp-phase0/pairing.json` (chmod 600), never in the project.
