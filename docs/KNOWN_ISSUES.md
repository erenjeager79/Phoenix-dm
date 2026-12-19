# Known issues and verification gaps

Updated: 2026-12-19

## Blockers

- **Debug APK build has not yet passed CI.** The Java/Kotlin target mismatch was corrected. Subsequent Kotlin compile errors were caused by a WebView receiver shadowing the Activity's `progress` view inside callbacks. The callback references are now explicitly qualified with `this@MainActivity`; this correction is pending CI verification. No APK has yet been produced. Local builds and device validation are unavailable because this workspace has no Java or Gradle installation.

## Defect record: Java/Kotlin target mismatch

- **Symptom:** `:app:compileDebugKotlin` failed because Java compilation targeted JVM 1.8 while Kotlin targeted JVM 17.
- **Component:** `app/build.gradle.kts` Android compile configuration.
- **Root cause:** Kotlin `jvmTarget` was configured to 17, but Java `sourceCompatibility` and `targetCompatibility` were left at their Android plugin defaults (1.8).
- **Correction:** Set both Java compatibility values to `JavaVersion.VERSION_17` to match Kotlin.
- **Regression check:** `:app:assembleDebug` in the Android GitHub Actions workflow must complete and upload the APK; status pending.
- **Prevention:** Keep Java and Kotlin bytecode targets synchronized when editing compiler configuration.

## Defect record: unresolved Kotlin Android property references

- **Symptom:** `compileDebugKotlin` reported unresolved `singleLine`, `setVisibility`, and `setProgress` references in the Activity.
- **Component:** `MainActivity.kt` address field and WebView loading indicator callbacks.
- **Verified cause:** The address field used a setter-only Java property shorthand; separately, callbacks are nested inside `WebView.apply`, where the implicit receiver's `progress` integer property shadowed the Activity's `ProgressBar` field. Those calls therefore resolved against the WebView receiver instead of the Activity view.
- **Correction:** Call `setSingleLine(true)` explicitly and qualify callback accesses as `this@MainActivity.progress` before calling the progress bar methods.
- **Regression check:** CI `:app:assembleDebug`; pending.
- **Prevention:** Use explicit setters for setter-only Java APIs and qualify outer Activity members in callbacks nested inside receiver lambdas.

- **Core requested product features are absent.** There is no download engine, persisted transfer queue, segmented/resumable transfer, media detector, ad/tracker filter, or download storage/export implementation.

## Risks to track during implementation

- WebView lifecycle, threading, renderer termination, privacy settings, and provider-dependent feature availability.
- Range servers may ignore or mishandle requests; segmented writes must be gated by observed 206/Content-Range and stable validators, with single-stream fallback.
- Android background limits differ by API level; transfer service/job strategy and notification behavior require target-SDK-specific verification.
- Authorized media detection is inherently limited for encrypted, DRM-protected, inaccessible, or page-script-generated streams; do not bypass access controls.
- Adblock native libraries and filter lists have update, licensing, ABI, APK-size, and security implications not yet audited.

The initial browser shell has known build defects documented above; the APK remains unverified. The requested download-manager functionality is not implemented.
