# DroidGallery

DroidGallery is an open-source Android gallery project for your own photos, with plans for Pinterest-inspired browsing and boards to organize them.

## Current status

The first alpha is a Kotlin starter: it shows a centered Hello World and checks GitHub releases for updates, including alpha releases. The gallery and boards are planned and are not yet implemented.

The update button downloads an APK and opens Android's installer for your confirmation. Android may ask you to allow installs from DroidGallery. Release assets are checked for the app package, newer version and matching signing certificate.

## Build

Requires JDK 17 and Android SDK 35. Run `./gradlew assembleDebug` for a local debug APK. Release builds require the maintainer's signing properties, specified via `DROIDGALLERY_SIGNING_PROPERTIES` or the local signing configuration.

## Contributing

Ideas and contributions are welcome. Open an issue to discuss an improvement.
