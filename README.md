# watch

Personal apps and custom watch faces for a Pixel Watch 3, built and flashed
with a completely hermetic Bazel setup on Linux and macOS—no Android Studio,
no emulators, and no host JDK, Android SDK, or `adb` installation required.

## Prerequisites

### Host (Linux or macOS)

No host installation is required beyond `bash` and `curl`. The checked-in
`./bazelisk` wrapper automatically downloads and SHA-256-verifies Bazelisk into
`.bazelisk/`, which in turn fetches the Bazel version pinned in `.bazelversion`.

Everything else—JDK 17 (`remotejdk_17`), Android SDK API 35, `build-tools`,
`platform-tools` (`adb`), and build helpers—is fetched hermetically by Bazel
for your host OS (`linux` or `darwin`) via
[`hermetic_android_toolchains`](https://github.com/keith/hermetic_android_toolchains)
and [`rules_android`](https://github.com/bazelbuild/rules_android).

> **SDK license:** `.bazelrc` sets
> `ACCEPTED_ANDROID_SDK_LICENSE_VERSION=35` so Bazel can fetch the hermetic
> Android SDK non-interactively. Review the Android SDK terms before building.

### Watch (Pixel Watch 3)

1. Enable Developer Options: on the watch, go to
   **Settings > System > About > Versions** and tap **Build number** 7 times.
2. Enable **Settings > Developer options > ADB debugging**.
3. Connect the watch to your computer:
   - **Wired USB (recommended):** Snap the watch onto the stock Pixel Watch 3
     magnetic charging puck and plug its USB-C end directly into your computer
     (the Pixel Watch 3 puck carries USB data). Accept the **Allow USB
     debugging?** prompt on the watch.
   - **Wi-Fi (optional):** Enable **Settings > Developer options > Debug over
     Wi-Fi**, pair once, and connect using Bazel's hermetic `adb`:

     ```bash
     ./bazelisk run //:adb -- pair <ip>:<pairing-port>
     ./bazelisk run //:adb -- connect <ip>:<port>
     ```

> **Note:** Apps installed via `adb install` are exempt from Android Developer
> Verification, so debug-signed APKs sideload directly without a Play Console
> account.

---

## Quickstart: Build and flash

Verify that your watch is visible over ADB:

```bash
./bazelisk run //:adb -- devices
```

### `Hello, world!` (`//apps/hello_world`)

```bash
./bazelisk build //apps/hello_world:app   # Build only
./bazelisk run //apps/hello_world:flash   # Build, install, and launch
```

### English → Brazilian Portuguese speech translator (`//apps/translate`)

Opens straight into listening mode; tap **Stop** to send the recorded English
audio to Gemini (`gemini-3.5-flash-lite` for verbatim translation +
`gemini-3.8-flash-lite-tts` with `pt-BR` voice for speech synthesis), display
the Brazilian Portuguese phrase, and play it back on the watch speaker.

1. Add your Gemini API key to a gitignored `.bazelrc.user` at the repo root
   (**never commit this file**):

   ```bash
   printf 'build --//apps/translate:gemini_api_key=%s\n' "$GEMINI_API_KEY" > .bazelrc.user
   chmod 600 .bazelrc.user
   ```

2. Build, install, and launch on the watch:

   ```bash
   ./bazelisk run //apps/translate:flash
   ```

   Approve the microphone prompt on the watch on first launch (or pre-grant via
   `./bazelisk run //:adb -- shell pm grant dev.kayce.watch.translate android.permission.RECORD_AUDIO`).

3. **Pin to your watch face (optional):** Long-press your watch face →
   **Customize** → tap a complication slot → **App shortcut** → **Translate**.

### Useful options and day-to-day commands

```bash
# Target a specific device when multiple ADB devices are attached
./bazelisk run //apps/hello_world:flash -- -s <serial>

# Install without launching the activity
./bazelisk run //apps/hello_world:flash -- --no-launch

# Preview the exact adb commands without executing them
./bazelisk run //apps/hello_world:flash -- --dry-run

# Stream watch logs via hermetic adb
./bazelisk run //:adb -- logcat

# Check the watch's Android API level
./bazelisk run //:adb -- shell getprop ro.build.version.sdk
```

> **Note:** The first build downloads and caches the hermetic toolchains (~1–2
> minutes). Incremental rebuilds take a few seconds.

---

## Repo layout

```text
.
├── .bazelrc                     # Hermetic JDK 17, prebuilt protoc, SDK license
├── .bazelversion                # Pinned Bazel version for Bazelisk
├── BUILD.bazel                  # Top-level //:adb alias
├── MODULE.bazel                 # rules_android + hermetic_android_toolchains
├── MODULE.bazel.lock            # Portable Bzlmod lockfile (Linux & macOS)
├── bazelisk                     # Self-bootstrapping Bazelisk wrapper (Linux & macOS)
├── apps/
│   ├── hello_world/
│   │   ├── AndroidManifest.xml  # Standalone Wear OS manifest (minSdk 34, targetSdk 35)
│   │   ├── BUILD.bazel          # android_library, android_binary, wear_flash
│   │   └── MainActivity.java    # Centered "Hello, world!" Activity
│   └── translate/
│       ├── AndroidManifest.xml  # Standalone Wear OS manifest + RECORD_AUDIO/INTERNET
│       ├── BUILD.bazel          # gemini_api_key flag, TranslateConfig, app, flash
│       ├── GeminiTranslator.java # Gemini REST audio translate + pt-BR TTS client
│       ├── MainActivity.java    # Auto-listen, Stop, display + play pt-BR audio
│       └── WavUtil.java         # 16-bit mono PCM -> RIFF/WAVE encoder
└── tools/
    ├── BUILD.bazel              # //tools:adb wrapper target
    ├── adb.sh                   # Invokes @androidsdk//:platform-tools/adb via runfiles
    ├── build_config.bzl         # Untracked build-flag -> Java config generator
    ├── flash.bzl                # wear_flash() macro for installing/launching APKs
    └── flash.sh                 # Runs hermetic adb install + am start
```

### Adding another app

1. Create a new directory under `apps/<your_app>/` with an
   `AndroidManifest.xml` (including `<uses-feature android:name="android.hardware.type.watch" />`
   and `<meta-data android:name="com.google.android.wearable.standalone" android:value="true" />`),
   source files, and a `BUILD.bazel` using `android_binary` + `wear_flash`.
2. Build and flash with `./bazelisk run //apps/<your_app>:flash`.

### Notes for future expansion

- **No WebView or PWAs:** Wear OS strips out `android.webkit.WebView` and does
  not support PWAs, so UI apps must be native Android APKs.
- **Kotlin / Jetpack Compose for Wear OS:** Add `rules_kotlin` and
  `rules_jvm_external` (for `androidx.wear.compose:*` Maven artifacts) to
  `MODULE.bazel` when you outgrow plain Android framework views.
- **Native code (JNI / NDK):** Although the Pixel Watch 3 has a 64-bit SoC,
  Wear OS runs a 32-bit (`armeabi-v7a`) userspace. Pure Java/Kotlin apps are
  unaffected; if you later add native code via `android.ndk(...)` in
  `MODULE.bazel`, set `common --android_platforms=@rules_android//:armeabi-v7a`
  in `.bazelrc`.

---

## Custom watch faces: Watch Face Format (WFF)

If you want custom watch faces rather than interactive apps, Wear OS uses the
declarative **Watch Face Format (WFF)**—pure XML plus image/font assets, with
**zero Java or Kotlin code**. The Wear OS system runtime
(`com.google.wear.watchface.runtime`) handles rendering, ambient mode, and
power management natively.

### Format versions

Declare the lowest WFF version that supports the features you need:

| WFF Version | Platform baseline | Notable capabilities |
| :--- | :--- | :--- |
| `1` | Wear OS 4 | Core XML layouts, clocks, complications, color styles |
| `2` | Wear OS 5 | Weather forecasts, expanded data sources & visualizations |
| `3` | Wear OS 5.1 | Auto-sizing text, extra blend modes, additional health data |
| `4` | Wear OS 6 | Ambient transitions, user photos, Watch Face Push API |

### Resource layout

A WFF package is a resource-only APK (`android:hasCode="false"`) containing:

```text
my-watchface/
├── AndroidManifest.xml
└── res/
    ├── drawable/          # Preview image and visual assets
    ├── font/              # Optional custom fonts
    ├── raw/watchface.xml  # Declarative watch face definition
    ├── values/strings.xml
    └── xml/watch_face_info.xml
```

1. **`AndroidManifest.xml`** — Marks the APK as code-free and declares the WFF
   version (no `WatchFaceService` needed):

   ```xml
   <manifest xmlns:android="http://schemas.android.com/apk/res/android"
       package="dev.kayce.watch.myface">
       <uses-sdk android:minSdkVersion="34" android:targetSdkVersion="35" />
       <uses-feature android:name="android.hardware.type.watch" />

       <application
           android:label="@string/watch_face_name"
           android:hasCode="false">
           <property
               android:name="com.google.wear.watchface.format.version"
               android:value="2" />
           <meta-data
               android:name="com.google.android.wearable.standalone"
               android:value="true" />
       </application>
   </manifest>
   ```

2. **`res/xml/watch_face_info.xml`** — Picker preview and editing metadata:

   ```xml
   <?xml version="1.0" encoding="utf-8"?>
   <WatchFaceInfo>
       <Preview value="@drawable/preview" />
       <Editable value="true" />
       <MultipleInstancesAllowed value="true" />
   </WatchFaceInfo>
   ```

3. **`res/raw/watchface.xml`** — The declarative watch face scene:

   ```xml
   <?xml version="1.0" encoding="utf-8"?>
   <WatchFace width="450" height="450">
       <Scene backgroundColor="#ff000000">
           <DigitalClock x="75" y="175" width="300" height="100">
               <TimeText x="0" y="0" width="300" height="100" format="hh:mm" align="CENTER">
                   <Font family="SYNC_TO_DEVICE" size="64" color="#ffffffff" />
               </TimeText>
           </DigitalClock>
       </Scene>
   </WatchFace>
   ```

### Installing, activating, and validating WFF watch faces

Once packaged into an APK (via Bazel's `android_binary` with `resource_files`
or a Gradle WFF template), install and activate it through the hermetic `adb`:

```bash
# Install the watch face APK
./bazelisk run //:adb -- install -r path/to/watchface.apk

# Switch straight to the watch face (or long-press on the watch -> Add new)
./bazelisk run //:adb -- shell am broadcast \
  -a com.google.android.wearable.app.DEBUG_SURFACE \
  --es operation set-watchface \
  --es watchFaceId dev.kayce.watch.myface

# Check for XML or runtime errors
./bazelisk run //:adb -- logcat | grep -i -E "watchface|WatchFace"
```

Google also publishes standalone CLI validators in
[`google/watchface`](https://github.com/google/watchface):

- **`wff-validator`** — validates `watchface.xml` against the WFF XSD schema.
- **`memory-footprint`** (`memory-footprint.jar`) — verifies active/ambient
  RAM budgets against Wear OS limits (e.g., 10 MB ambient / 100 MB active):

  ```bash
  java -jar memory-footprint.jar \
    --schema-version 2 \
    --ambient-limit-mb 10 \
    --active-limit-mb 100 \
    --watch-face path/to/watchface.apk
  ```

### WFF references

- [Watch Face Format XML reference](https://developer.android.com/training/wearables/wff)
- [Wear OS Samples (`WatchFaceFormat`)](https://github.com/android/wear-os-samples)
- [`google/watchface` CLI tools](https://github.com/google/watchface)
