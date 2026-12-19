# FLUX

Personal Android download manager with an integrated browser.

The repository contains a Kotlin/WebView browser shell with basic HTTP(S) downloads delegated to Android's DownloadManager, plus a GitHub Actions workflow that assembles and uploads a debug APK. An app-managed download queue, resumable/segmented transfer, media detection, filtering, and persistent browser history are not implemented yet. See [the architecture and staged plan](docs/ARCHITECTURE.md) and [known issues / verification gaps](docs/KNOWN_ISSUES.md).

**Current status:** GitHub Actions passed all 19 JVM unit tests and built `app-debug.apk` (run [50488440254](https://github.com/erenjeager79/Phoenix-dm/actions/runs/50488440254)), uploading the [`flux-debug-apk` artifact](https://github.com/erenjeager79/Phoenix-dm/actions/runs/50488440254/artifacts/17309717981) (14-day retention). Device installation and live-server download testing have not been performed.
