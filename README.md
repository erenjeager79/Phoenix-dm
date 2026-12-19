# FLUX

Personal Android download manager with an integrated browser.

The repository contains a Kotlin/WebView browser shell with basic HTTP(S) downloads delegated to Android's DownloadManager, plus a GitHub Actions workflow that assembles and uploads a debug APK. An app-managed download queue, resumable/segmented transfer, media detection, filtering, and persistent browser history are not implemented yet. See [the architecture and staged plan](docs/ARCHITECTURE.md) and [known issues / verification gaps](docs/KNOWN_ISSUES.md).

**Current status:** GitHub Actions passed all 21 JVM tests (including loopback HTTP integration) and built `app-debug.apk` (run [50489056586](https://github.com/erenjeager79/Phoenix-dm/actions/runs/50489056586)), uploading the [`flux-debug-apk` artifact](https://github.com/erenjeager79/Phoenix-dm/actions/runs/50489056586/artifacts/17310211797) (14-day retention). Device installation and external-server download testing have not been performed.
