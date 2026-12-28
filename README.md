<div align="center">

  <h1>Nuvio Enhanced</h1>

  <p>
    Nuvio desktop with <b>Buffer settings</b> and <b>Parallel Connections</b>,
    installing side by side with the original Nuvio.
    <br />
    Built for slow and unstable internet, tuned for smooth 1080p playback.
  </p>

  [Download for Windows](https://github.com/iamnotbasant/NuvioDesktop/releases/latest) · [Original Nuvio](https://nuvio.tv)

</div>

## Get Nuvio Enhanced

Download the latest Windows MSI from
[GitHub Releases](https://github.com/iamnotbasant/NuvioDesktop/releases/latest).

- Installs side by side with the original Nuvio; your original install is untouched.
- Sign-in and sync work with your normal Nuvio account.
- The build is unsigned, so Windows SmartScreen may warn on first run:
  **More info → Run anyway**.
- In-app update checks look at this fork's releases only, never the official ones.

## What is different from original Nuvio

- **Custom Buffer** — forward/back buffer size and read-ahead seconds
  (Settings → Media → Buffer and cache). Buffer lives in RAM only; nothing
  is saved to disk.
- **Parallel Connections** — direct-file streams are fetched over several
  connections at once, so a server that throttles one connection no longer
  caps playback speed. A chunk that stalls is split and re-fetched in halves.
- **Slow Net Preset** — one tap for slow internet, tuned for 1080p:
  1 GB forward buffer, 120s read ahead, 8 parallel connections, 2 MB chunks.
- **Live speed pill** — hover the player to see download speed and buffered
  seconds in the top-right corner. Torrent/HLS streams show "Buffer only".
- **Source speed test** — the top 1080p sources are speed-tested when the
  stream list loads, and the fastest is preferred.
- **Auto-switch on long buffering** — if playback buffers for 25s+, the app
  quietly switches to the next 1080p source (quality never drops).
- **Activity log** — a detailed local diary (Settings → Media → Buffer and
  cache, also `Documents/Nuvio Enhanced/activity-log.txt`): screens opened,
  title/stream loading times, every source found with the ticked one marked,
  the source that actually played, download speed, buffering stalls, seeks.
  Links and tokens are never recorded; the log stays on your device.
- **Settings backup** — save buffer/parallel settings and your addon list to
  `Documents/Nuvio Enhanced/settings-backup.json`, restore after a reinstall.

## Build from source

```bash
git clone https://github.com/iamnotbasant/NuvioDesktop.git
cd NuvioDesktop
git checkout enhanced
```

### Run the app

```bash
./gradlew :composeApp:run
```

On Windows PowerShell:

```powershell
.\gradlew.bat :composeApp:run
```

### Package the Windows MSI

```powershell
.\gradlew.bat :composeApp:packageReleaseMsi --rerun-tasks
```

The shared app is built with Kotlin Multiplatform and Compose Multiplatform.
This fork is based on [NuvioMedia/NuvioDesktop](https://github.com/NuvioMedia/NuvioDesktop).

## License

[GNU General Public License v3.0](./LICENSE)
