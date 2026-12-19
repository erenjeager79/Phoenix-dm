# FLUX

Personal Android download manager with an integrated browser.

The repository contains an initial Kotlin/WebView browser shell and a GitHub Actions workflow that assembles and uploads a debug APK. Download management, resumable/segmented transfers, media detection, filtering, and persistent browser history are not implemented yet. See [the architecture and staged plan](docs/ARCHITECTURE.md) and [known issues / verification gaps](docs/KNOWN_ISSUES.md).

**Current status:** GitHub Actions successfully built `app-debug.apk` (run [50481829912](https://github.com/erenjeager79/Phoenix-dm/actions/runs/50481829912)) and uploaded it as the `flux-debug-apk` artifact (14-day retention). Download it from the run's Artifacts section. Local installation/device verification has not been performed.
