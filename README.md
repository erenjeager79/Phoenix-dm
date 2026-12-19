# FLUX

Personal Android download manager with an integrated browser.

The repository contains an initial Kotlin/WebView browser shell and a GitHub Actions workflow that assembles and uploads a debug APK. Download management, resumable/segmented transfers, media detection, filtering, and persistent browser history are not implemented yet. See [the architecture and staged plan](docs/ARCHITECTURE.md) and [known issues / verification gaps](docs/KNOWN_ISSUES.md).

**Current status:** local Android compilation and device verification are unavailable in this workspace because neither a JDK nor Gradle is installed. The workflow is configured to build `app-debug.apk`; that build remains unverified until CI runs successfully. No APK binary is claimed in this repository.
