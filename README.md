# VxPlayer

A personal Android video player: VLC's engine (libVLC — plays practically every codec/container VLC does: MKV, HEVC/H.265, AV1, VP9, DTS, AC3/EAC3, TrueHD, FLAC, ASS/SSA subtitles…) with a simple MX Player-style interface.

## Features
- Folder → video library with thumbnails, durations, sizes and a resume-progress bar
- Resumes where you left off; auto-plays the next video in the folder
- Gestures: swipe left side = brightness, right side = volume (up to 200% boost), horizontal = seek, double-tap left/right = ±10 s, double-tap centre = play/pause, pinch = crop/fit
- HW/SW decoder toggle (tap the badge), audio track & subtitle track selection, external subtitle file, subtitle sync
- Aspect/scale modes, screen lock, rotation, playback speed, repeat, picture-in-picture
- Opens videos from other apps ("Open with") and network streams (http/https/rtsp/HLS)

## Build
Every push builds a signed APK through GitHub Actions; download it from **Releases** (or the run's artifacts).

libVLC is LGPL-2.1 © VideoLAN.
