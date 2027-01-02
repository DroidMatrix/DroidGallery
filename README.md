# DroidGallery

DroidGallery is an open-source Android gallery project for your own photos, with plans for Pinterest-inspired browsing and boards to organize them.

## Current status

Home shows accessible photos and videos from Android MediaStore, newest first, with rounded, staggered thumbnails loaded in the background. Grant photo access when prompted; Android may allow selecting individual items. Tap a photo to view it, pinch to zoom and pan, swipe sideways between loaded photos at normal size, or swipe down to dismiss. The viewer provides Share, Details, and a Board action to save photos to a board; Delete is not yet implemented. Videos open in an available external player. Create and search boards in the Boards tab, then open a photo and tap Board to add it. Board membership is stored locally as references to the original photos, which are not moved or copied. Board data is removed if the app is uninstalled. Vault is a placeholder and does not yet provide private storage. The floating navigation includes an update button in Settings.

The update button downloads an APK and opens Android's installer for your confirmation. Android may ask you to allow installs from DroidGallery. Release assets are checked for the app package, newer version and matching signing certificate.

## Build

Requires JDK 17 and Android SDK 35. Run `./gradlew assembleDebug` for a local debug APK. Release builds require the maintainer's signing properties, specified via `DROIDGALLERY_SIGNING_PROPERTIES` or the local signing configuration.

Icons adapted from [Lucide](https://lucide.dev/); see `LUCIDE-LICENSE`.

## Contributing

Ideas and contributions are welcome. Open an issue to discuss an improvement.
