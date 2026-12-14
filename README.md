# Clean Torrent

A simple torrent app for Android with no ads and no tracking.

- Add magnet links (paste, or tap a magnet link in your browser) or `.torrent` files
- See progress, speed, peers and time left
- Pause, resume, and remove (optionally deleting the files)
- Choose which folder downloads are saved to
- Keeps downloading in the background; "Quit" in the notification or Settings stops it

Built with Kotlin, Jetpack Compose and [libtorrent4j](https://github.com/aldenml/libtorrent4j).

## Getting the APK

Every push to `main` builds the app on GitHub Actions and publishes it under
**Releases**. On your phone, open this repo on github.com, tap **Releases**, open the
newest one and tap `CleanTorrent.apk` to download and install it (allow "install unknown apps"
for your browser or file manager when Android asks).

## Building yourself

Install Android Studio (or the Android SDK + JDK 17) and run:

```
./gradlew assembleRelease
```
