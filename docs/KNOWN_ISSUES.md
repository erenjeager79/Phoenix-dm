# Known issues and verification gaps

Updated: 2026-12-19

## Blockers

- **Debug build is not yet verified.** An initial Kotlin/WebView app shell, Gradle build files, and a GitHub Actions build workflow now exist. `java -version` reports `java: command not found`; `gradle --version` reports `gradle: command not found`. Compilation, APK assembly, installation, and device/runtime checks are UNVERIFIED until CI and device testing succeed.
- **Core requested product features are absent.** There is no download engine, persisted transfer queue, segmented/resumable transfer, media detector, ad/tracker filter, or download storage/export implementation.

## Risks to track during implementation

- WebView lifecycle, threading, renderer termination, privacy settings, and provider-dependent feature availability.
- Range servers may ignore or mishandle requests; segmented writes must be gated by observed 206/Content-Range and stable validators, with single-stream fallback.
- Android background limits differ by API level; transfer service/job strategy and notification behavior require target-SDK-specific verification.
- Authorized media detection is inherently limited for encrypted, DRM-protected, inaccessible, or page-script-generated streams; do not bypass access controls.
- Adblock native libraries and filter lists have update, licensing, ABI, APK-size, and security implications not yet audited.

No application-level defect has yet been discovered because there is no implementation to test. This is not a claim that the requested application is complete.
