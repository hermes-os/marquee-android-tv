# Known issues

- **Not yet run on a TV.** The gate tests everything below the screen on the JVM and the screens under Robolectric, but has no Android TV device or emulator (the workbench has no KVM). These parts are unproven until the APK runs on a Google TV or Android TV:
  - Media3 decoding of the library's files, including audio passthrough and the stereo setting
  - SSDP discovery through the Wi-Fi multicast lock
  - the Leanback launcher banner
  - the remote's media keys
  - that the platform's `HttpURLConnection` drops `Authorization` on a cross-host redirect inside Media3. No `/api/v1` server redirects today.
- **The cloud library is not offered on the TV.** Tape Machine's `/api/v1/cloud/*` routes (search, requests, jobs) have no screen in this app yet.
- **The story map is bundled.** The interactive film's map is the one shipped in the app, not `GET /api/v1/story/{id}` from the server, so a server-side map change needs an app update.
- **Conversions on Tape Machine cannot begin part-way.** Marquee's server takes `?start=` on the HLS playlist, so a resume or a seek back before where a conversion began starts a new one there. Tape Machine's conversion always begins at the film's start, so a resume point, or a seek, past what it has converted waits on "Converting on the server..." until ffmpeg gets there (a copied H.264 video converts many times faster than real time; a re-encode may not). Fix on the server: Tape Machine taking `start` too. A forward seek past the converted part waits the same way on both servers.
- **A conversion with no length from the server keeps no progress until it is done.** While the server is still writing a conversion, the player knows only the part written so far. It uses the length the catalog gave for the file (`duration_ms`), or one learned in an earlier play; with neither it writes no watch state (so it never marks the film watched or clears its resume point by mistake) until the conversion ends and the player has the whole length.
- **Watch sync pairs profiles by name.** A TV profile syncs with the server profile of the same name. When the server has no profile of that name, the profile does not sync, and nothing says so.
- **Marquee's server sends no `identity`.** Its catalog does not carry a title's library folders the way Tape Machine's does, so the app rebuilds ids from the title and year (`Title (Year)`). A movie whose file name differs from its folder gets another id than on the home DLNA server, and its watch state does not carry between the two. Fix on the server side: `identity` in `/api/v1/catalog`.
- **The first start reads the cache on the main thread.** `AppState.start` reads SQLite and builds the library before the first frame. It is local disk only, but a large library delays the first screen.
