# Native mobile clients

EX Pilot Mobile `0.1.0-preview.1` provides independent Android and iOS application projects.
Android uses Kotlin and the system WebView; iOS uses SwiftUI and WKWebView. The native application
owns saved connections, connection switching, loading/retry controls, system navigation and native
confirmation dialogs. The authenticated task experience is the same mobile Web client served by
the selected EX Pilot HTTPS listener. No Java service, model credential or local coding Worker is
bundled into a phone application.

## Connect and work

1. Configure the host's separate HTTPS human-access listener as described in
   [remote access](remote-access.md). Use an address reachable from the phone and a certificate
   trusted by that platform. A listener bound only to host loopback is not reachable from a phone.
2. In the app, enter a connection name and the listener's HTTPS origin, for example
   `https://pilot.example.com:7443`. This is an example, not a deployed public service.
3. Connect, then enter the named-device invitation created by the workspace operator. Invitations,
   roles, project scope, expiry, revocation and task-creation authority remain enforced by the host.
   The mobile app does not grant an existing viewer or operator additional permissions.
4. Use the task, conversation, result and activity views supplied by the connected server. Device
   grants that explicitly allow task creation can use that server capability. Unsupported or
   unauthorized actions remain unavailable; task completion is separate from connection status.

Saved connections contain a name and an HTTPS origin. They do not contain a provider key, pairing
code, CSRF token or browser credential. A username/password, query, fragment or unrelated path is
rejected in a connection address. Root `/` and `/index.html` are normalized to the same entry point.
An additional non-sensitive origin marker attributes the OS-managed cookie jar. After an app restart,
opening that same origin preserves its cookie and lets the server revalidate the session; reopening
does not send a task or replay an approval. A different or unknown origin requires clearing first.

The connected screen keeps a compact native header above the mobile workspace. Native Back first
uses Web navigation history; with no page history it returns to saved connections. Returning to the
currently open connection preserves its live WebView. Reload requires an explicit action and warns
that unsent page text can be lost. Background/foreground transitions do not automatically reload a
page, resubmit a task, repeat an approval or cancel server work. The Web client handles its normal
visibility/connection recovery and revalidates current server authority.

Switching to a different connection, forgetting the active connection or using **Disconnect on this
device** stops the old view, cancels pending native JavaScript confirmations, clears browser data
and cookies, then creates the new view. The origin marker is durably invalidated before clearing,
and the next origin is recorded before its first page load. A clearing interruption cannot resurrect
the old ownership. Generation and view-identity checks reject late callbacks from the old connection.
Native Back/connection navigation and backgrounding also cancel unresolved JavaScript confirmations.
This clears the **local** browser session; it does not claim to revoke a
server device grant. Use the Web client's sign-out or the operator's device-revocation controls for
the corresponding server action. Server tasks keep running when the app is closed or disconnected.

## Transport and navigation

- HTTPS is required. Android trusts system certificate authorities and denies cleartext and mixed
  content; iOS retains App Transport Security and normal platform trust. Neither app accepts an
  invalid certificate, installs a trust-all handler or exposes a certificate-bypass option.
- The app compares the parsed HTTPS scheme, full host and effective port for each navigation.
  Prefix lookalikes, userinfo, different ports, HTTP downgrade and non-Web schemes are rejected.
- An explicitly tapped external HTTPS link can be opened after confirmation in the system browser.
  That browser has its own authentication state; native cookies are not exported into the link.
- JavaScript is enabled for the scoped Web client, with no privileged native JavaScript bridge.
  Native alert/confirm dialogs retain their originating page identity. Losing that page cancels an
  unresolved confirmation instead of approving it. File/content URL access is disabled on Android.
- The server's CSP, exact-origin checks, Secure/HttpOnly/SameSite cookies, CSRF validation, durable
  task identity and scoped authorization continue to apply. The local management and Worker APIs
  are not exposed by the app.

## Platform requirements and delivery

| Target | Required runtime/toolchain | Development output |
| --- | --- | --- |
| Android | Android 8/API 26 or newer, system WebView 111 or newer; compile/target SDK 36, Build Tools 35.0.0, JDK 17, Gradle 8.13, AGP 8.13.2, Kotlin 2.3.10, AndroidX Activity 1.13.0 | Installable development/debug APK, signed by a CI development certificate |
| iOS | iOS 16.4 or newer; current runner Xcode/SDK version is recorded by CI | Simulator `.app` ZIP and unsigned device `.xcarchive` ZIP |

The Android package is a preview, not a production signing identity or Play Store release. CI checks
the actual APK manifest, embedded source revision and APK signature before publishing its artifact.
The iOS device archive is built with `CODE_SIGNING_ALLOWED=NO`; it is **not an installable signed IPA,
TestFlight build or App Store submission**. An Apple signing team and the appropriate provisioning
are required for physical-device distribution. Simulator success is not physical-device acceptance.

Mobile versioning is independent of the host's current `0.17.0` development version. Package manifests
record the exact Git revision; original package bytes and SHA-256 sidecars are retained. This preview
does not add mobile push notifications, background coding execution, OS share extensions, arbitrary
local device file access, a public hosted account service or an app-store publication.

## Build locally

Run from the repository root. The asset preparation step verifies the approved EX brand source
checksums. Android copies the approved artwork; the iOS app-icon catalog uses a native macOS size
export of the existing opaque brand image. These generated files are ignored by Git.

Android, with the pinned Gradle and Android SDK installed:

```sh
python3 scripts/mobile-assets.py
EX_PILOT_BUILD_REVISION="$(git rev-parse HEAD)" gradle --no-daemon -p apps/mobile/android testDebugUnitTest lintDebug assembleDebug
```

The APK is written to `apps/mobile/android/app/build/outputs/apk/debug/app-debug.apk`.
Changing the Android signing key cannot update an installation signed with another key; keep an
appropriate stable private signing identity for a later distributable release.

iOS, on a Mac with Xcode and an installed iOS Simulator runtime:

```sh
python3 scripts/mobile-assets.py --ios
swift test --package-path apps/mobile/ios/ConnectionPolicy
xcodebuild -project apps/mobile/ios/EXPilotMobile.xcodeproj -scheme EXPilotMobile -configuration Debug -sdk iphonesimulator -destination 'generic/platform=iOS Simulator' -derivedDataPath target/mobile-ios/simulator CODE_SIGNING_ALLOWED=NO EX_PILOT_BUILD_REVISION="$(git rev-parse HEAD)" build
```

Open `apps/mobile/ios/EXPilotMobile.xcodeproj` in Xcode for development. Select your own signing team
when building for a physical device; do not commit signing credentials or provisioning profiles.

## Acceptance records

[Native mobile clients](../.github/workflows/mobile.yml) builds both platforms at an exact source
revision. Its jobs execute the following gates rather than treating source presence as acceptance:

- Native URL-policy tests exercise credential rejection, downgrade, malformed origins, IPv6,
  effective ports, prefix lookalikes and navigation/external-link boundaries.
- Cookie-origin lifecycle tests cover same-origin reuse after recreation, cross-origin refusal,
  clearing interrupted before the next load, corrupt markers and persistence failure.
- Android compiles the actual APK, runs lint and policy tests, checks its embedded source and
  signing, then installs it in an emulator. The native UI smoke enters an HTTP address, verifies
  rejection before a WebView opens and captures the real connection/error screens.
- iOS runs the Swift policy tests, compiles both Simulator and device targets, installs/launches
  the actual app in a newly created iPhone simulator and captures English/Chinese connection pages.
  Apple Vision reads the original PNGs: the large brand title, localized page title and connection
  action must be visible, with the observed system startup banner absent, in two consecutive frames
  within 120 seconds per language. Early frames, recognition results and timeout details remain in
  the evidence artifact. Final screenshots preserve the captured bytes without image modification.
  The owned simulator is shut down and deleted afterwards.
- Evidence is uploaded separately from successful development packages. A failed gate does not
  produce a successful package artifact. Archive manifests distinguish Simulator and unsigned
  device builds and do not claim production signing.
- Both download artifacts contain the repository's original `LICENSE` and `NOTICE`. Android also
  preserves embedded license/notice files from the actual resolved runtime AAR/JAR archives,
  including nested AAR jars, with archive and retained-file hashes in `third-party-notices/manifest.json`.

Read the actual workflow result and artifact manifest for completed verification. These native
smokes do not pair with a live provider or establish a phone-to-server authenticated task flow.
The real HTTPS Web/browser task flow, native container compilation, emulator/simulator behavior,
WAN availability, physical-device interaction and app-store signing each retain their own evidence.

## 官方工具资料 / official references

- [Android Gradle Plugin 8.13 compatibility](https://developer.android.com/build/releases/agp-8-13-0-release-notes)
- [Kotlin Gradle and AGP compatibility](https://kotlinlang.org/docs/gradle-configure-project.html)
- [Android WebView URI validation](https://developer.android.com/privacy-and-security/risks/unsafe-uri-loading)
- [Android WebViewClient TLS handling](https://developer.android.com/reference/android/webkit/WebViewClient)
- [AndroidX Activity releases](https://developer.android.com/jetpack/androidx/releases/activity)
- [Android compatible predictive back navigation](https://developer.android.com/guide/navigation/custom-back/predictive-back-gesture)
- [Apple WKWebView navigation](https://developer.apple.com/documentation/webkit/wknavigationdelegate)
- [Apple WKWebsiteDataStore](https://developer.apple.com/documentation/webkit/wkwebsitedatastore)
- [Apple Vision text recognition](https://developer.apple.com/documentation/vision/vnrecognizetextrequest)
