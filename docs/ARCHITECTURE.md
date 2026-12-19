# FLUX engineering baseline

## Repository assessment

The starting repository contained only a three-line README and no Android project, tests, Gradle wrapper, CI, or application source. The base commit is `c3b2b99`. The current execution environment has neither `java` nor a system `gradle` executable, so Android compilation and APK installation cannot be verified locally. An initial Kotlin/WebView shell and CI build job have since been added; they do not constitute the requested complete application.

## Initial architecture decision

Start with a small Kotlin application using Jetpack Compose/Material 3 for native UI and Android System WebView for browsing, with AndroidX WebKit used behind capability checks. This is the least-complex viable foundation for the requested personal app: it avoids adopting a legacy browser's architecture and avoids bundling a second browser engine. WebView has an important lifecycle/memory cost and is not a complete browser by itself; navigation, downloads, lifecycle, and privacy remain application responsibilities.

Keep download handling independent from browser UI. The app foreground download service uses Android's DownloadManager for a compatible single-request path and selects the custom segmented engine only after strict range-response and representation-validator checks. WebView cookies and same-host referrers may be forwarded for segmented transfers only to the original origin; cross-origin redirects receive no session headers. Unsupported or unsafe responses fall back to DownloadManager. Stage segmented output privately and publish only after successful completion. Store transfer metadata in Room only when a resumable engine is introduced. Do not add native adblock code until a reproducible filter integration and its licensing, ABI, build, and APK-size costs are verified. Media discovery must be limited to observable, authorized, non-DRM resources and must never claim to extract protected streams.

### Evidence consulted

- Android WebView guidance: https://developer.android.com/develop/ui/views/layout/webapps/webview
- AndroidX WebKit reference and WebViewAssetLoader guidance: https://developer.android.com/reference/kotlin/androidx/webkit/WebViewAssetLoader
- Android user-initiated data transfer jobs (API 34+): https://developer.android.com/about/versions/14/changes/user-initiated-data-transfers

These sources establish relevant platform constraints, not a complete dependency/version audit. Exact stable dependency versions, licensing, and toolchain compatibility must be verified against official release metadata immediately before adding dependencies. In particular, WebViewAssetLoader's interception callback is off the UI thread, while WebView instance methods belong on the UI thread. Android 14+ user-initiated data transfer jobs are a platform option, not a universal replacement for a lower-API fallback.

## Micro-task sequence and gates

1. **Foundation (current):** record repository/toolchain baseline, architecture direction, known blockers, and validation limits.
2. Establish a minimal Android Gradle project and wrapper; verify dependency/toolchain versions and build in a JDK-enabled environment.
3. Add an application shell and browser navigation with lifecycle-safe WebView ownership.
4. Implement/test a correct single-stream download and safe destination handling.
5. The current download-engine groundwork includes a tested byte-range planner, strict HTTP range probe, and staged parallel writer. JVM tests exercise both fake connections and a real loopback HTTP server, including changed If-Range validators. Next connect the writer to a user-visible queue with storage/export recovery; persistence and pause/resume follow after safe publication is in place.
6. Add observable media candidate detection and downloadable-media UX, with explicit DRM/auth limitations.
7. Add privacy controls/ad blocking only after selecting and validating a maintainable, legally compatible implementation.
8. Add background execution appropriate to API level, notifications, and storage/export recovery.
9. Integration QA, APK build, device installation check, documentation, and release artifact verification.

Each stage must have narrow acceptance criteria, a targeted build/test, a diff review, and an explicit UNVERIFIED marker where device/tool availability prevents validation. Do not claim performance gains without repeatable measurements and integrity checks.
