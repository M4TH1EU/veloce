# Veloce feature backlog

Behavior reference: [Gearslip releases through v0.5.4-alpha](https://github.com/twinksoftware/Gearslip/releases). These are optional additions; use Android/AndroidX APIs and public projection schemas, and keep Veloce’s own UI and implementation.

## Small, useful additions

- Personal projection identity import and management: password-protected `.p12`, active identity details, replace/remove; later, PEM/DER certificate and key import, optional HTTPS sources and explicit refetch.
- Connection preferences: independent cable/wireless enable switches and priority, per-car companion approval/reapproval, route diagnostics and pairing help, per-car audio mode with a disconnected global reset. Preserve a simple default.
- Real-car display controls: Auto/low-load quality, resolution and density overrides (Gearslip offers 60–480 DPI), compact sizes, separate hosted map sizing, Crop/Squash and touch overrides when negotiation is inaccurate. Add model profiles only for repeatable cases.
- Now Playing: real Up Next and jump-to-item, initial queue refresh, library item actions such as Play next, app-exposed like/shuffle/repeat and podcast chapter state, optional autoplay after the route is ready, and compact controls/timing for short screens. Optional movable/resizable side player.
- App catalog: discover active sessions alongside browser services, manual registration as music or messaging, compatibility reasons, launcher reordering and per-app icon accents. Keep working re-signed or allowlisted apps visible.
- Hosted maps: next maneuver, host-drawn arrows/lanes, open/closed and distance tags, route selection feedback, compact menus, saved places (Home/Work/custom), opt-in directional chime/edge glow, and dedicated rotary zoom/pan. Consider Waze-style route countdown separately.
- Full Car App API 8 hosting, including sectioned lists/grids and templated media playback. Advertise API 8 once those entry points work; the AndroidX dependency can be updated independently.
- Phone app polish: short setup sections with permission-specific actions, local help and recommended apps, dismissible release-notes link, more localization, passenger typing / phone IME, back navigation within preview, and limited in-car settings. Keep Veloce’s appearance; additional wallpapers, button themes, and mobile network type text are optional.
- Notification filtering for messages, missed calls, alarms and reminders, and a visible banner countdown. Add quick replies, mark-as-read and read-aloud only when useful.
- Per-install storage controls for lyrics, logs, and any future speech data. A small compatibility matrix can be maintained from voluntary bug reports.

## Independent feature decisions

- Calls: incoming/in-call overlay, Bluetooth calling, hardware answer/hang-up, mute, native phone status, keypad, contacts, recents, missed calls, and favourites. Support calls when another app holds the screening role.
- Voice: car microphone with phone fallback, on-device recognizer, downloadable offline models, optional self-hosted speech, commands and voice replies. Consider external app commands separately.
- Guidance: map-app voice routing and ducking, optional guidance-over-media workaround, TTS language and retry, and optional Shizuku audio support. Keep the normal Android playback-capture path.
- Phone navigation notification forwarding from Google Maps/Waze, native cluster turns, and cluster maps for supported apps.
- Car night mode and vehicle data (speed, fuel/range, compass, permission-gated GPS), hardware feed, or a standalone vehicle-data dashboard.
- Host-rendered place map for apps that only supply places, with its own tiles and cache.
- Parked browser: bookmarks, chosen search engine, history/resume, keyboard, fullscreen/video, and optional ad/privacy filtering. Protect diagnostic privacy if added.
- Weather and calendar, animated weather, photo backgrounds, and richer car appearance controls.
- Screen/app mirroring with touch relay; Android HOME launcher mode for head units/tablets and an All Apps screen.
- A Veloce app SDK, app discovery badges/deep links, and signer-controlled integrations.
- In-app release channels and updates with checksum/signer verification and opt-in delay; external release links can serve the current flow.
- Opt-in compatibility reporting service, and Android 12/13 support if keeping the older platform paths is worthwhile.
