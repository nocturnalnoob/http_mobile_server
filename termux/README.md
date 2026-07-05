# Termux Companion Server

Single-file Node server used alongside (or instead of) the Android app when
you need **audio conversion** — Samsung TVs cannot decode DTS/TrueHD/FLAC/Opus,
and this server converts those tracks to AAC 5.1 on the fly with ffmpeg
(video is copied, not re-encoded, so any phone handles it).

## Run in Termux

```bash
pkg install nodejs ffmpeg
termux-setup-storage        # once, to grant storage access
node server.js 8080         # serves all of internal storage (/sdcard)
node server.js 8080 /sdcard/Movies   # or just one folder
```

## Two ways to use it with the StreamDeck TV app

1. **Standalone** - connect the TV app straight to this server (phone IP, port
   8080). File browsing, audio fix, and OpenSubtitles all work from one process.
2. **Alongside the Android app** - keep using the APK as the media server and
   run this on another port (e.g. `node server.js 8890`), then set
   `Settings -> Helper server` to `<phone-ip>:8890` in the TV app. The TV
   routes only audio conversion through it.

Endpoints: /ping, /api/list, /raw (Range), /fix (audio->AAC), /os/search, /os/download.
