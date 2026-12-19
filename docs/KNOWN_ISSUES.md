# Known issues and verification gaps

Updated: 2026-12-19

## Blockers

- **Local build and device installation are unverified.** The debug APK builds successfully in GitHub Actions and is uploaded as the `flux-debug-apk` artifact (14-day retention). This sandbox cannot download the artifact from GitHub's external artifact storage host, and no Android device is available here for installation verification.
- **Intermittent dependency throttling:** one push-triggered build received HTTP 429 responses from Maven Central while fetching Gradle plugin dependencies. The same source commit built and uploaded the APK successfully in the PR-triggered run `50483059182`. Branch pushes now rely on the PR workflow instead of launching duplicate builds; `main` pushes still build.

## Defect record: Java/Kotlin target mismatch

- **Symptom:** `:app:compileDebugKotlin` failed because Java compilation targeted JVM 1.8 while Kotlin targeted JVM 17.
- **Component:** `app/build.gradle.kts` Android compile configuration.
- **Root cause:** Kotlin `jvmTarget` was configured to 17, but Java `sourceCompatibility` and `targetCompatibility` were left at their Android plugin defaults (1.8).
- **Correction:** Set both Java compatibility values to `JavaVersion.VERSION_17` to match Kotlin.
- **Regression check:** `:app:assembleDebug` passed in GitHub Actions run `50481829912`; the debug APK artifact was uploaded.
- **Prevention:** Keep Java and Kotlin bytecode targets synchronized when editing compiler configuration.

## Defect record: unresolved Kotlin Android property references

- **Symptom:** `compileDebugKotlin` reported unresolved `singleLine`, `setVisibility`, and `setProgress` references in the Activity.
- **Component:** `MainActivity.kt` address field and WebView loading indicator callbacks.
- **Verified cause:** The address field used a setter-only Java property shorthand; separately, callbacks are nested inside `WebView.apply`, where the implicit receiver's `progress` integer property shadowed the Activity's `ProgressBar` field. Those calls therefore resolved against the WebView receiver instead of the Activity view.
- **Correction:** Call `setSingleLine(true)` explicitly and qualify callback accesses as `this@MainActivity.progress` before calling the progress bar methods.
- **Regression check:** CI `:app:assembleDebug` passed in run `50481829912`.
- **Prevention:** Use explicit setters for setter-only Java APIs and qualify outer Activity members in callbacks nested inside receiver lambdas.

- **Advanced download and browser features remain absent.** Basic WebView download events enqueue through Android's system `DownloadManager` and save to public Downloads. The new pure byte-range planner is only an allocation utility; it is not yet connected to network transfers. There is no app-managed queue/UI, HTTP range/validator probing, adaptive segmentation, resume/retry controls, integrity hashing, media sniffer, ad/tracker filter, or custom SAF export/recovery flow. Download requests do not yet forward WebView cookies, so authenticated downloads may fail.

## Risks to track during implementation

- WebView lifecycle, threading, renderer termination, privacy settings, and provider-dependent feature availability.
- Range servers may ignore or mishandle requests; segmented writes must be gated by observed 206/Content-Range and stable validators, with single-stream fallback.
- Android background limits differ by API level; transfer service/job strategy and notification behavior require target-SDK-specific verification.
- Authorized media detection is inherently limited for encrypted, DRM-protected, inaccessible, or page-script-generated streams; do not bypass access controls.
- Adblock native libraries and filter lists have update, licensing, ABI, APK-size, and security implications not yet audited.

The initial browser shell has known build defects documented above; the APK remains unverified. The requested download-manager functionality is not implemented.
