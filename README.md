# Stash Screensaver for Android TV

A dynamic, scattered-collage screensaver for Android TV that fetches images directly from your
[Stash](https://github.com/stashapp/stash) server via GraphQL.

> [!NOTE]
> Stash typically serves adult media. This project is only a screensaver client for it and
> contains no media of its own.

## Features

**Layout & look**
- **Scattered collage** — tilted frames with palette-matched borders and drop shadows, laid out
  with a global pre-plan so the first collage fades in already non-overlapping.
- **Two layout modes** — keep a fixed number of images on screen, or turn on **Fill the screen
  automatically** to pack images at a baseline size until a target coverage is reached, so the
  image count is emergent and adapts to each picture's shape.
- **Configurable coverage and scale variance** — how much of the screen the collage aims to
  cover, and how much each image's size jitters around the baseline.
- **Ken Burns drift** — optional slow zoom on each image while it is displayed.
- **Mixed aspect ratios** — portrait, landscape, and square are placed from each image's real
  resolution, and panoramas are rescaled to fit rather than cropped off-screen.

**High-quality 4K support**
- **Decodes for a 4K panel by default** — Android TV boxes commonly report a 1080p logical
  display while scanning out at 4K, so images are decoded at 4K-equivalent size out of the box
  and stay sharp on devices like the Nvidia Shield.
- **Hardware-accelerated anti-aliasing** — a transparent margin around each framed bitmap keeps
  rotated edges smooth instead of stair-stepped.
- **Target resolution modes** — Force 4K (default), Force 1080p, High Quality (logical size ×
  display density, DPI aware), or Auto (the system-reported size).

**Content selection**
- **Weighted pool** — bias the pool toward specific **Tags, Performers, or Studios** with percent
  weights (e.g. Tag *Blonde* 50%, Performer *X* 75%). Each row runs its own random sub-query;
  results are unioned, deduplicated, and topped up with a general query.
- **Filtering** — orientation (portrait / landscape / both, with a portrait-vs-landscape split),
  resolution greater than HD, included/excluded tag IDs, and studio IDs with optional child-studio
  depth. Tag and studio filters match on the image's gallery.
- **Gallery-level metadata** — most Stash libraries attach tags and performers to the gallery
  rather than each image; a setting controls whether a weighted Performer row filters at gallery
  or image level.

**Behavior**
- **Organic timing** — every image cycles on its own randomized timer. Each slot carries a
  persistent tempo (0.6–1.5× the base delay) on top of per-cycle jitter, so transitions never
  fall into lockstep, and each slot enters at a random offset rather than in an index cascade.
- **Prefetching** — each slot warms its next image's bytes during the dwell, so a swap never
  waits on the network.
- **No duplicates on screen** — the shared pool tracks which images are currently displayed, so
  the same picture never appears in two places at once.
- **Endless** — a silent background refill keeps a fresh, non-repeating stream flowing, with
  backoff so a server that is down is not hammered.
- **Survives an unreachable server** — the splash retries with backoff (5s, 15s, then every 60s)
  and reports why, instead of giving up on the first failure.

**Server**
- Custom address and port, with pasted `http://`, trailing slashes, and a stray `:port` stripped
  automatically, and bare IPv6 literals bracketed.
- Optional **API key**, sent as the `ApiKey` header on both GraphQL queries and image downloads.
- **Test Connection** issues the same authenticated GraphQL POST the screensaver uses, so a wrong
  API key is reported as a failure rather than being masked by Stash's login page returning 200.

**Activation (Google TV)**
- **Set as Screensaver Now** — Google TV's screensaver picker only lists Google's own sources, so
  no third-party screensaver ever appears there. This button selects Stash Screensaver directly by
  writing the `screensaver_components` secure setting, after a one-time permission grant over adb.
- **Re-apply after every reboot** — optional. Google TV can take the screensaver slot back after
  a system update, or whenever someone picks a source in its own settings; this puts it back on
  each boot.

## How it works

1. **On activation**, a themed splash appears while the app connects to your Stash server.
2. **GraphQL query** — retrieves a batch of images matching your filters. When the orientation is
   "Both", the batch is split into two parallel queries by the portrait percentage, because
   Stash's orientation filter takes a single value.
3. **Global planning** — a non-overlapping layout is computed for the whole first set before
   anything fades in.
4. **Independent cycles** — each image fades out and repositions to a fresh, well-scoring spot
   when its own timer expires, then fades the next image in.
5. **Silent refill** — as the batch runs low, more images are fetched in the background.

## Requirements

- Android TV 5.0+ (API 21), Android TV 11+ (API 30) recommended. The APK also installs on phones
  and tablets, which is handy for configuration.
- A Stash server reachable on the local network.
- To build: Android SDK platform 36 and JDK 21. Gradle downloads JDK 21 into `~/.gradle/jdks`
  automatically if none is installed (a JRE alone is not enough to compile). Android Studio needs
  to be a release that supports Android Gradle plugin 8.13 (Narwhal 3 Feature Drop, 2025.1.3, or
  newer).

## Build & install

```bash
./gradlew assembleDebug
adb connect <your-tv-ip>
adb install -r app/build/outputs/apk/debug/StashScreensaver.apk
```

Or open the project in Android Studio and use **Build → Build APK(s)**.

## Setup on the TV

1. **Launch "Stash Screensaver"** from the TV's app list. The launcher screen has three buttons:
   **Screensaver Settings**, **Test Stash Connection**, and **TV Screen Saver Settings** (the
   system picker).
2. **Screensaver Settings** — set your server address, port, and API key, then use **Test Stash
   Connection** to confirm it. The same screen is also reachable from the system screen saver
   settings, but the in-app button avoids hunting for the gear icon with a remote.
3. **Enable the screensaver**
   - **Regular Android TV:** `Settings → Device Preferences → Screen saver`, then select
     **Stash Screensaver**.
   - **Google TV** (its picker never lists third-party screensavers): from a computer, grant the
     app permission to change the setting once:

     ```bash
     adb shell pm grant com.stash.screensaver android.permission.WRITE_SECURE_SETTINGS
     ```

     Then press **Set as Screensaver Now** in the **Activation** section of Screensaver Settings,
     and optionally tick **Re-apply after every reboot**. Without the grant, the section shows
     this command instead. The grant survives reboots but not a reinstall, so run the command again
     after reinstalling the app.

If the screensaver never starts at all, check that nothing on the device keeps resetting the idle
timer. Some launchers have their own idle override that does this.

## Settings

| Group | Options |
|---|---|
| **Server** | Address, port, optional API key, Test Connection |
| **Activation** | Current screensaver status, Set as Screensaver Now, Re-apply after every reboot |
| **Images** | Batch size, orientation, portrait share of the pool, target resolution |
| **Layout** | Auto-fill the screen, images on screen at once, target coverage, scale variance |
| **Timing** | Refresh delay, delay variance, Ken Burns drift |
| **Filters** | Included/excluded tag IDs, included studio IDs, child studios, gallery metadata |
| **Weighted Pool** | Any number of Tag / Performer / Studio rows with target percent weights |
| **Appearance** | Background color (including custom hex), splash image (female / male) |

Weighted-pool proportions are approximate by design: weights are independent, may total more than
100%, and criteria may overlap.

## Project structure

| File | Role |
|---|---|
| `AppConfig.kt` | Every setting, with its default, loaded from and saved to SharedPreferences |
| `StashClient.kt` | GraphQL query construction, API key auth, connection test, response mapping |
| `PoolComposer.kt` | Weighted pool: per-criterion sub-queries, union, dedup, top-up |
| `ImagePool.kt` | Shuffle queue, background refill with backoff, on-screen deduplication |
| `LayoutPlanner.kt` | Scatter layout: fixed-count and fill-to-coverage planning, repositioning |
| `ScreensaverService.kt` | The dream: slot lifecycle, loading, framing, fades, Ken Burns, prefetch |
| `SettingsActivity.kt` | The configuration form, including the weighted-pool rows and Activation |
| `MainActivity.kt` | Launcher entry point: test the connection, open settings or the system picker |
| `ScreensaverInstaller.kt` | Selects this app as the system screensaver via the `screensaver_components` secure setting |
| `BootReceiver.kt` | Re-applies the screensaver selection on boot, when that option is on |
| `ImageData.kt` | The image record mapped from a Stash query result |
| `res/xml/network_security_config.xml` | Permits cleartext HTTP to a self-hosted Stash server |

## Notes & caveats

- **Cleartext HTTP is permitted by design** — a self-hosted Stash box on the LAN normally speaks
  plain HTTP. Use an API key if your server requires authentication.
- **The splash background is fetched from Unsplash**, so the splash shows its image only when the
  device has internet access. The collage itself only talks to your Stash server.
- **`WRITE_SECURE_SETTINGS` is declared but never requested.** It is a privileged permission that
  only an adb grant can give. Everything that uses it falls back cleanly without the grant.
- **Glide and OkHttp are pinned to 4.x.** Both have 5.x releases with breaking API changes that
  buy this app nothing.
- **androidx.core 1.17 and appcompat 1.7 are the ceiling** for Android Gradle plugin 8.13 with
  `compileSdk 36`; newer releases require AGP 9.1 and `compileSdk 37`.

## Credits

Built for [Stash](https://github.com/stashapp/stash). There is also a
[Windows/WPF port](https://github.com/Darklyter/StashScreensaverWindows) of this screensaver.
Provided as-is; no license is currently specified.
