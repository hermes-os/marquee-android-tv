# Known issues

- **Not yet run on a TV.** The gate tests everything below the screen on the JVM and the screens under Robolectric, but has no Android TV device or emulator (the workbench has no KVM). These parts are unproven until the APK runs on a Google TV or Android TV:
  - Media3 decoding of the library's files, including audio passthrough and the stereo setting
  - SSDP discovery through the Wi-Fi multicast lock
  - the Leanback launcher banner
  - the remote's media keys
  - that the platform's `HttpURLConnection` drops `Authorization` on a cross-host redirect inside Media3. No `/api/v1` server redirects today.
- **The cloud library is not offered on the TV.** Tape Machine's `/api/v1/cloud/*` routes (search, requests, jobs) have no screen in this app yet.
- **The story map is bundled.** The interactive film's map is the one shipped in the app, not `GET /api/v1/story/{id}` from the server, so a server-side map change needs an app update.
