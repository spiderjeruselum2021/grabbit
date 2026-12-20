# Grabbit

A small Seal-style video/audio downloader for Android, powered by yt-dlp
(via youtubedl-android) and FFmpeg. Works with YouTube, X/Twitter, Instagram,
Facebook and the other sites yt-dlp supports.

- Share a link from any app → Grabbit, or paste it in
- Video (Best / 1080p / 720p / 480p, saved as MP4) or Audio (MP3)
- Saves to Movies/Grabbit, Music/Grabbit, Pictures/Grabbit
- "Update yt-dlp" button for when sites change
- Optional cookies.txt import for sites that need you logged in (Instagram, private posts)

## Build
Every push runs GitHub Actions and publishes `Grabbit.apk` under Releases.
Signed with a personal key in `app/grabbit.keystore`, so later builds install as updates.
Keep this repo private.

For personal use. Respect copyright and each platform's terms.
