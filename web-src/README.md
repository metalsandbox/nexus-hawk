# Nexus Hawk — Material Web (M3) Frontend

This frontend replaces the original Material Design 1 (MD1) web interface with Google's official **[Material Web (Material Design 3)](https://material-web.dev/)** components library (`@material/web`).

## Features
- **Material 3 Design System**: Responsive navigation, project-local current-M3 action buttons, and Material Web form, dialog, and icon components.
- **Dark & Light Mode**: Seamless theme toggle with local persistence and system preference detection.
- **Date Filtering**: Accessible Material 3 single-date picker with calendar, year, and keyboard-input modes.
- **100% Offline Self-Contained**: Roboto fonts, Material Symbols, and all Lit/Web Components are bundled into `app/src/main/assets/web/` without any external CDN dependencies.
- **WebRTC Live Surveillance**: Embedded H.264 live stream viewer and motion mask backdrop.
- **Continuous Recordings & Seekable Playback**: Responsive thumbnail grid and full-screen player dialog with HTTP 206 byte-range seeking.
- **Interactive Motion Masking**: Normalized canvas editor with real-time drag-and-resize support.
- **Demo Mode**: Append `?demo=1` to the URL to simulate all metrics, events, and streams directly in a desktop browser without requiring a connected Nexus 5.

## Build & Development

From the `web-src` directory:

```bash
# Start local development server with HMR
npm run dev

# Build production bundle into app/src/main/assets/web
npm run build
```
