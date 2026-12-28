<img src="assets/icon.svg" width="72" height="72" alt="">

# ニコニコチャンネル+ (nicochannel-droid)

An unofficial, local-first Nicochannel+ client for Android phones and tablets, built with Jetpack Compose, Material 3, Media3, and Room.

- Browse channels, videos, and live streams.
- Watch HLS streams with Niconico-style scrolling comments (danmaku), a mini-player, picture-in-picture, background audio, and keyboard shortcuts.
- Switch between adaptive phone and tablet layouts.
- Download on-demand HLS videos with optional danmaku for offline playback. Downloads default to 720p on Wi-Fi and are removed when you change accounts.
- Browse cached content offline, queue changes across restarts, and control data use on Wi-Fi, mobile networks, and roaming.

## Install

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/shedaniel/nicochannel-droid"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" height="54" alt="Get it on Obtainium"></a>

With [Obtainium](https://github.com/ImranR98/Obtainium) installed, tap the badge on your device, or add `https://github.com/shedaniel/nicochannel-droid` as a GitHub source yourself. Releases are signed with the same key every time. Its SHA-256 certificate fingerprint is:

```
D5:E3:5C:6F:EA:68:7C:A2:AD:7E:3D:6E:87:20:3A:8D:6D:6F:36:8D:42:7B:9F:D2:76:DC:1C:68:7C:91:1E:17
```

You can also download the APK from [Releases](https://github.com/shedaniel/nicochannel-droid/releases) directly.

On Android 12+, enable `nicochannel.jp` under *App info → Open by default* to open videos, live streams, articles, and channels directly in the app. Unsupported links, including subscription pages, open in your browser.

## Publishing

Push a `v*` tag such as `v0.1.0` to trigger the [release workflow](.github/workflows/release.yml). It signs the APK using the `NICOCHANNEL_KEYSTORE_BASE64`, `NICOCHANNEL_KEYSTORE_PASSWORD`, `NICOCHANNEL_KEY_ALIAS`, and `NICOCHANNEL_KEY_PASSWORD` GitHub Actions secrets and publishes it to GitHub Releases.
