# Known issues and verification gaps

Updated: 2026-12-19

## Blockers

- **Device and production-server verification are unverified.** All 21 JVM tests (including real loopback HTTP server coverage) and the APK build pass in CI run `50489056586`, which uploaded the current APK artifact. No Android device or external production server is available here for runtime/performance verification; this sandbox also cannot download artifacts from GitHub's external artifact storage host.
- **Intermittent dependency throttling:** one push-triggered build received HTTP 429 responses from Maven Central while fetching Gradle plugin dependencies. The same source commit built and uploaded the APK successfully in the PR-triggered run `50483059182`. Branch pushes now rely on the PR workflow instead of launching duplicate builds; `main` pushes still build.

## Defect record: Java/Kotlin target mismatch

- **Symptom:** `:app:compileDebugKotlin` failed because Java compilation targeted JVM 1.8 while Kotlin targeted JVM 17.
- **Component:** `app/build.gradle.kts` Android compile configuration.
- **Root cause:** Kotlin `jvmTarget` was configured to 17, but Java `sourceCompatibility` and `targetCompatibility` were left at their Android plugin defaults (1.8).
- **Correction:** Set both Java compatibility values to `JavaVersion.VERSION_17` to match Kotlin.
- **Regression check:** `:app:assembleDebug` passed in GitHub Actions run `50481829912`; the debug APK artifact was uploaded.
- **Prevention:** Keep Java and Kotlin bytecode targets synchronized when editing compiler configuration.

## Defect record: empty-body probe test fixture

- **Symptom:** `HttpRangeProbeTest.rejectsEncodedOrEmptyRangeBodies` failed on the empty-response assertion.
- **Component:** `HttpRangeProbeTest.probeWith` fixture invocation.
- **Verified root cause:** The helper defaults to `byteArrayOf(1)`; the test omitted the `body` argument, so it supplied a one-byte body while expecting an empty response.
- **Correction:** Pass `body = byteArrayOf()` explicitly in the empty-body case.
- **Regression check:** All 15 JVM unit tests passed in CI run `50487535840`.
- **Prevention:** Keep mock response-body setup explicit in negative-path tests.

## Defect record: unresolved Kotlin Android property references

- **Symptom:** `compileDebugKotlin` reported unresolved `singleLine`, `setVisibility`, and `setProgress` references in the Activity.
- **Component:** `MainActivity.kt` address field and WebView loading indicator callbacks.
- **Verified cause:** The address field used a setter-only Java property shorthand; separately, callbacks are nested inside `WebView.apply`, where the implicit receiver's `progress` integer property shadowed the Activity's `ProgressBar` field. Those calls therefore resolved against the WebView receiver instead of the Activity view.
- **Correction:** Call `setSingleLine(true)` explicitly and qualify callback accesses as `this@MainActivity.progress` before calling the progress bar methods.
- **Regression check:** CI `:app:assembleDebug` passed in run `50481829912`.
- **Prevention:** Use explicit setters for setter-only Java APIs and qualify outer Activity members in callbacks nested inside receiver lambdas.

- **Advanced download and browser features remain incomplete.** WebView download events now start an app foreground service. For unauthenticated URLs, the service probes range support and uses the tested segmented writer only when range responses and validators pass strict checks; otherwise it falls back to Android `DownloadManager`. Requests with WebView cookies/referrers can use segmented transfer after explicit metered-network consent; credentials are stripped on cross-origin redirects. Unsupported/unsafe responses still fall back to DownloadManager. Segmented output is staged privately and published to Downloads (MediaStore on Android 10+). This integration is CI-build verified only; no Android device, background-kill, authenticated-site, or production-server test has been performed. The app has a persistent recent-downloads list, cancellation for active segmented transfers, and now queries Android DownloadManager state/reason for delegated downloads while showing the active network's transport, metering, and validation status. FLUX asks before allowing a download over a network Android marks metered; the user must explicitly accept possible data charges. It still lacks in-app cancellation of system-managed transfers, pause/resume, persistent retry state, and integrity hashing. Segmented transfers report byte-based percentage progress in the foreground notification; fallback transfers use Android DownloadManager notifications.

## Risks to track during implementation

- WebView lifecycle, threading, renderer termination, privacy settings, and provider-dependent feature availability.
- Range servers may ignore or mishandle requests; segmented writes must be gated by observed 206/Content-Range and stable validators, with single-stream fallback.
- Android background limits differ by API level; transfer service/job strategy and notification behavior require target-SDK-specific verification.
- Authorized media detection is inherently limited for encrypted, DRM-protected, inaccessible, or page-script-generated streams; do not bypass access controls.
- Adblock native libraries and filter lists have update, licensing, ABI, APK-size, and security implications not yet audited.

The basic system DownloadManager path is implemented and was included in a successful APK build. The newer range-probe change is not yet connected to real transfers, and its corrected unit test awaits CI verification.
