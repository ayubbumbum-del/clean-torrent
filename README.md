# Clean Torrent

A simple torrent app for Android with no ads and no tracking.

- Add magnet links (paste, or tap a magnet link in your browser) or `.torrent` files
- See progress, speed, peers and time left
- Pause, resume, and remove (optionally deleting the files)
- Choose which folder downloads are saved to
- Keeps downloading in the background; "Quit" in the notification or Settings stops it

Built with Kotlin, Jetpack Compose and [libtorrent4j](https://github.com/aldenml/libtorrent4j).

## Getting the APK

Every push to `main` builds the app on GitHub Actions. Open the **Actions** tab,
pick the latest "Build APK" run, and download **CleanTorrent-apk** at the bottom.
Unzip it and install `CleanTorrent.apk` on your phone (allow "install unknown apps"
for your browser or file manager when Android asks).

## Building yourself

Install Android Studio (or the Android SDK + JDK 17) and run:

```
./gradlew assembleRelease
```
