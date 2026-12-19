# FLUX

Personal Android download manager with an integrated browser.

The repository contains a Kotlin/WebView browser shell with basic HTTP(S) downloads delegated to Android's DownloadManager, plus a GitHub Actions workflow that assembles and uploads a debug APK. An app-managed download queue, resumable/segmented transfer, media detection, filtering, and persistent browser history are not implemented yet. See [the architecture and staged plan](docs/ARCHITECTURE.md) and [known issues / verification gaps](docs/KNOWN_ISSUES.md).

**Current status:** GitHub Actions successfully built `app-debug.apk` with basic DownloadManager integration (run [50483059182](https://github.com/erenjeager79/Phoenix-dm/actions/runs/50483059182)) and uploaded it as the [`flux-debug-apk` artifact](https://github.com/erenjeager79/Phoenix-dm/actions/runs/50483059182/artifacts/17307268850) (14-day retention). Local installation/device verification has not been performed.
