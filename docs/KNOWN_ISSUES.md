# Known issues and verification gaps

Updated: 2026-12-19

## Blockers

- **Debug APK build has not yet passed CI.** The initial Kotlin/WebView shell and Gradle workflow are present. The supplied Actions log identifies inconsistent Java/Kotlin JVM targets (`compileDebugJavaWithJavac` at 1.8 versus `compileDebugKotlin` at 17). Java compile source/target compatibility has now been set to 17 to match Kotlin; the fix is pending CI verification. No APK has yet been produced. Local builds and device validation are unavailable because this workspace has no Java or Gradle installation.

## Defect record: Java/Kotlin target mismatch

- **Symptom:** `:app:compileDebugKotlin` failed because Java compilation targeted JVM 1.8 while Kotlin targeted JVM 17.
- **Component:** `app/build.gradle.kts` Android compile configuration.
- **Root cause:** Kotlin `jvmTarget` was configured to 17, but Java `sourceCompatibility` and `targetCompatibility` were left at their Android plugin defaults (1.8).
- **Correction:** Set both Java compatibility values to `JavaVersion.VERSION_17` to match Kotlin.
- **Regression check:** `:app:assembleDebug` in the Android GitHub Actions workflow must complete and upload the APK; status pending.
- **Prevention:** Keep Java and Kotlin bytecode targets synchronized when editing compiler configuration.
- **Core requested product features are absent.** There is no download engine, persisted transfer queue, segmented/resumable transfer, media detector, ad/tracker filter, or download storage/export implementation.

## Risks to track during implementation

- WebView lifecycle, threading, renderer termination, privacy settings, and provider-dependent feature availability.
- Range servers may ignore or mishandle requests; segmented writes must be gated by observed 206/Content-Range and stable validators, with single-stream fallback.
- Android background limits differ by API level; transfer service/job strategy and notification behavior require target-SDK-specific verification.
- Authorized media detection is inherently limited for encrypted, DRM-protected, inaccessible, or page-script-generated streams; do not bypass access controls.
- Adblock native libraries and filter lists have update, licensing, ABI, APK-size, and security implications not yet audited.

No application-level defect has yet been discovered because there is no implementation to test. This is not a claim that the requested application is complete.
