# Music Remote

Control the music on your computer from your Android phone or tablet, like Apple's old iTunes Remote app.

Browse your library, pick a song, album or playlist, and it plays on your computer's speakers. Your phone is just the remote.

- **Mac:** works with the Music app (tested on macOS 26.7).
- **Windows:** made for iTunes for Windows, which uses the same remote system. It hasn't been tested on Windows yet; [see the notes below](#windows).

## What you can do
- Play, pause, skip, go back, jump within a song, and change the volume.
- See what's playing, with album art, and what's coming up next.
- Browse your library the way Music shows it: **Playlists, Artists, Albums, Songs, Music Videos, Genres, Compilations and Composers**. Playlist folders work too.
- Sort songs by **title**, **artist** or **recently added**, and search your whole library.
- **Quick scrolling:** a scrollbar appears while you scroll long lists. Drag it to jump, and a bubble shows the letter you're at (or the month, when sorted by recently added). It hides again when you stop.
- Tap a song to play it, and the rest of the album or playlist plays after it.
- **Play** and **Shuffle** buttons on every album and playlist.
- Control playback from your phone's notifications and lock screen. The phone's **volume buttons** change the computer's volume.
- **Tablets:** turn the tablet sideways to see what's playing on one half of the screen and your library on the other.

## Install
You need an Android phone or tablet running **Android 10 or newer**.

1. On your phone, open the [latest release](https://github.com/pastery1744/android-itunesremote/releases/latest) and download the `.apk` file.
2. Open the downloaded file. If Android asks, allow your browser or Files app to install apps.
3. Tap **Install**.

The app isn't in the Play Store, so Android may warn you that it comes from an unknown source. That's expected for apps installed this way.

## Connect to your computer
Your phone and your computer need to be on the **same Wi-Fi network**.

1. Open **Music Remote** on your phone. It shows a 4-digit code.
2. On your computer:
   - **Mac:** open **Music**. In the sidebar, under **Devices**, click your phone's name.
   - **Windows:** open **iTunes**. Click the remote icon with your phone's name, near the top left.
3. Type the 4-digit code on your computer.

That's it. The app remembers your computer and reconnects by itself next time.

**To disconnect for good:** in the app, open the menu (⋮) and tap **Forget this computer**. On the computer, use **Forget All Remotes**: in Music it's under Settings > Advanced; in iTunes it's under Edit > Preferences > Devices.

## Good to know
- **"Up Next" is view-only.** You can see what's coming up, but Music doesn't let remotes add songs to it.
- **After an album ends, Music keeps going** into the next album in your library instead of stopping.
- **Tapping a song in Songs:** the songs that follow are in artist order, even if you sorted by title or date added. This is how Music works.
- **Songs far down a long playlist** can take a few seconds to start. You may hear a split second of other songs while the app gets there.
- **Shuffle on a playlist of more than 100 songs** always starts with one of the first 100. Everything after that is fully shuffled.
- **Headphone buttons** control whatever app last played audio on your phone, not this remote. The notification and lock-screen controls always work.
- If your computer is asleep or Music is closed, the app tells you and offers a **Wake** button. Your library stays browsable while you're offline.

## Windows
iTunes for Windows uses the same remote system as Music on the Mac, so the app should work with it, but this hasn't been tested yet. If it doesn't connect:
- Make sure iTunes is open and your phone is on the same Wi-Fi.
- Allow iTunes through **Windows Firewall** on private networks.
- Check that **Bonjour** is running. It installs with iTunes.

It's not known yet whether the newer **Apple Music app for Windows** supports remotes.

## Privacy
- The app only talks to your computer over your home network. Nothing goes to the internet.
- It never changes your music library: no edits, ratings or deletions. It only reads the library and controls playback.
- The pairing key is stored encrypted on your phone and isn't included in phone backups.

## For developers
Building from source, how the remote protocol works, and what was tested are in [docs/TECHNICAL.md](docs/TECHNICAL.md).

## License
GPL-3.0. See [LICENSE](LICENSE).
