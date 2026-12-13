# Veloce
![](branding/feature-graphic-1024x500.png)

An independent Android car-projection client for Android 12+, without Google Play
services or root. USB and wireless connections share a launcher, AndroidX car-app
host, media browser, phone controls, and playback-audio forwarding.

Veloce is experimental, not an official Android Auto client or a fully conformant
Car App Library host. Compatibility depends on the phone, head unit, and apps.

## Recommended optional adb setup

To allow the app to work with the least friction possible, you can execute these two ADB commands:
```sh
adb shell appops set ch.broillet.veloce PROJECT_MEDIA allow
adb shell pm grant ch.broillet.veloce android.permission.WRITE_SECURE_SETTINGS
```

The first preauthorizes the screen sharing necessary for non-bluetooth audio. The second
lets Veloce temporarily disable global screen-share notification protection during
capture and restore its previous value afterward.

## Build

Open the project in Android Studio with Android SDK Platform 37 installed.
Gradle uses JDK 25; application and protocol bytecode target Java 17.

```sh
./gradlew :app:assembleDebug
./gradlew :protocol:test :app:testDebugUnitTest :app:lintDebug
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`.
`:app:assembleRelease` builds an optimized APK, unsigned unless release signing
is configured.

### Signing your build

Run these :
```sh
keytool -genkeypair -keystore "<path-to-store-key>/veloce.jks" -storetype JKS -alias veloce -keyalg RSA -keysize 4096 -validity 10000
chmod 600 "<path-to-store-key>/veloce.jks"
```

Put these properties in **`~/.gradle/gradle.properties`** :

```properties
veloce.storeFile=<absolute-path-to-store-key>/veloce.jks
veloce.storePassword=YOUR_STORE_PASSWORD
veloce.keyAlias=veloce
veloce.keyPassword=YOUR_KEY_PASSWORD
```

## In the cockpit

- **Vehicle data** shows the speed, fuel or charge level, remaining range, and
  heading that the head unit actually sends. Missing readings show as unavailable.
  Use **Settings → Car display → Car GPS** to opt in to position data with precise
  location permission. Day and night mode can follow the car when it sends that signal.
- **Car display** also has resolution, density, touch, and fit overrides. Projection
  geometry changes take effect when you reconnect.
- **Phone** offers contacts, favorites, a keypad, and a call screen that can minimize
  into the launcher’s bottom pill. Grant phone permissions for carrier calling and
  notification access for compatible VoIP apps. Choosing Veloce as Android’s default
  phone app adds richer in-call controls and optional call history. See [Call support](docs/CALLS.md).
- **Saved places** accepts places from car apps that provide coordinates. Hosted
  navigation can send turns to a supported instrument cluster. Cluster maps are an
  opt-in feature that needs a compatible head unit and a navigation app that declares
  cluster support.
- On a tablet or an Android head unit, select Veloce as the Android home app to
  use the cockpit locally, including its **All apps** screen.

The host negotiates up to Car App API 8 and supports sectioned lists and grids and
templated media playback. Queue controls, media actions, and notification replies
appear when the source app exposes them. Veloce is an independent host; app sign-in,
app allowlists, and head-unit features still affect compatibility.

## Network use

Veloce downloads the default projection certificate from a pinned aasdk revision on
GitHub when requested, or fetches a personal identity from an HTTPS address you
choose. Artwork may load from URLs supplied by your media app. When lyrics are
open, track metadata is sent to BetterLyrics, LRCLIB, or KuGou to find a match.
If enabled, online place maps request visible tiles from
[OpenStreetMap](https://www.openstreetmap.org/copyright). If you choose a weather
city, [Open-Meteo](https://open-meteo.com/) receives the city search and the
selected city’s coordinates. Calendar events and connection logs stay on the phone.

## Project

- `app/`: Android UI, transports, projection, app hosting, media, and notifications.
- `protocol/`: Android-independent framing, TLS, and projection session engine.
- [Architecture and references](docs/ARCHITECTURE.md).
