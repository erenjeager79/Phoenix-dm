# FLUX

Personal Android download manager with an integrated browser.

The app includes a Kotlin/WebView browser shell, an Android foreground download service, and a simple persistent in-app recent-downloads list with cancellation for active segmented transfers and status diagnostics for Android-managed downloads, with a per-download confirmation before using a metered network. For unauthenticated HTTP(S) resources with verified byte-range support and stable validators, it stages a segmented download, reports byte-based progress in a foreground notification, and publishes the completed file to Downloads. Unsupported servers and session-bound requests fall back to Android's DownloadManager. See [architecture and staged plan](docs/ARCHITECTURE.md) and [known issues / verification gaps](docs/KNOWN_ISSUES.md).

**Verification limits:** JVM tests cover the range planner, HTTP probe, and segmented writer, including loopback HTTP integration. The Android app integration is CI-build verified but has not been tested on a physical device or against production/authenticated servers. The GitHub Actions workflow builds and uploads a debug APK, and retries failed Gradle builds with backoff.
