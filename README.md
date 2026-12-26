# Clean Torrent

A simple torrent app for Android and Windows with no ads and no tracking.
The Android app is in `app/`, the Windows app in `desktop/`.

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

## Windows laptop app

`.github/workflows/laptop.yml` builds `CleanTorrent-Setup.exe`, installs it on a clean Windows
machine, checks that it downloads, and publishes it under **Releases**. It installs for the current
user, so no administrator password is needed. Built with Python, Qt (PySide6) and libtorrent.

To run from source, in `desktop/`:

```
pip install -r requirements.txt pytest
python run.py
python -m pytest tests
```
