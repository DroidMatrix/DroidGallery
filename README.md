# DroidGallery

DroidGallery is an open-source Android gallery project for your own photos, with plans for Pinterest-inspired browsing and boards to organize them.

## Current status

Home shows accessible photos and videos from Android MediaStore, newest first, with rounded, staggered thumbnails loaded in the background. Manage photo access under Settings → Permissions. Android may allow selecting individual items. Hold a photo or video on Home for quick actions, including Move to Trash on Android 11 and later. Tap a photo to view it, pinch to zoom and pan, swipe sideways between loaded photos at normal size, or swipe down to dismiss. The viewer provides Share, Details, and a Board action to save photos to a board; On Android 11 and later, the viewer’s Delete action moves supported photos to Android’s Trash after confirmation. Open Settings → Trash to restore photos and videos or permanently delete them. Tap a video to play it in DroidGallery. Tap the video to show or hide the playback controls and use the options menu for mute, speed, or full screen. Connect Board storage under Settings → Permissions and confirm Internal storage → DCIM in the Android picker. If you start a board before connecting, DroidGallery keeps the name you entered and creates it after you grant access. Each board is a real folder under `DCIM/DroidGallery/Boards/`. On Android 11 and later, tap Board in the photo viewer to search for a destination or create a new board, then move the photo there. Android asks for permission to modify the photo before it moves. Rename boards to rename their folders. Boards must be empty before they can be deleted. Earlier virtual boards are not imported. Vault is a placeholder and does not yet provide private storage. The floating navigation includes an update button in Settings.

The update button downloads an APK and opens Android's installer for your confirmation. Android may ask you to allow installs from DroidGallery. Release assets are checked for the app package, newer version and matching signing certificate.

On Android 12 and later, **Settings → Permissions → Media management** lets you opt into DroidGallery confirmations for Trash, restore, and permanent deletion. Choose Set up full access to finish permission setup for board moves too. Android requires full photo access and photo location permission for this. DroidGallery does not read photo locations. You can revoke access from Android settings.

## Build

Requires JDK 17 and Android SDK 35. Run `./gradlew assembleDebug` for a local debug APK. Release builds require the maintainer's signing properties, specified via `DROIDGALLERY_SIGNING_PROPERTIES` or the local signing configuration.

Icons adapted from [Lucide](https://lucide.dev/); see `LUCIDE-LICENSE`.

## Contributing

Ideas and contributions are welcome. Open an issue to discuss an improvement.
