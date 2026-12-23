# nexus-hawk

An Android camera monitoring service for a Google Nexus 5. It records segmented
video, detects motion, stores event snapshots, and serves a LAN dashboard.

The native Android app uses Material Design 1. The browser dashboard uses
Material Design 3 and is bundled in the APK.

## Requirements

- JDK 17
- Android SDK Platform 37 and build tools
- Node.js 20.19 or newer for WebUI development

## Build and deploy

```powershell
.\scripts\build.ps1
.\scripts\deploy.ps1 -Device "<device-ip>:5555"
```

The app runs a boot-persistent Camera2/MediaCodec pipeline, records five-minute
H.264 MP4 segments, detects motion, stores events, and serves live video and
device controls on the local network.

`web-src/` contains the editable WebUI. Run `npm ci` and `npm run dev` there for
development, or `npm run build` to update the WebUI bundled into the APK.

Original project code is licensed under [MITNC-1.0 (MIT + NO CLAUDE)](LICENSE). Third-party components retain their respective licenses; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
