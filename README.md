# Marquee for Google TV and Android TV

Ten-foot Google TV and Android TV application for browsing and playing a Marquee and Tape Machine media library over a local network, Tailscale, or an HTTPS tunnel.

## Stack and contracts

- Kotlin, Jetpack Compose for TV, Media3 (ExoPlayer), and SQLite.
- Shares Marquee's browse, profile, Kids certification, watch-state, and player key rules (`marquee` and `marquee-roku`), including interactive branching playback for *Black Mirror: Bandersnatch*.
- Connects automatically to LAN DLNA media servers or to configured local, Tailscale (`100.x` / MagicDNS), and remote HTTPS Marquee / `tape-machined` servers.

## Where the library comes from

- **At home, nothing to set up.** The TV looks for a media server with SSDP (a DLNA MediaServer, such as the minidlna that Tape Machine runs) and reads its folders the way the Roku channel does: `MOVIES/<Genre>/<Title (Year)>/` and `TV/<Show>/Season N/`, with `poster.jpg`, `fanart.jpg`, `<episode>.jpg` and `<video>.srt` beside the files.
- **Away from home, or a server the TV can't find by itself:** Settings → *Add a server*. Type one of these:
  - a Tailscale address, `http://100.x.y.z:8420`, or a MagicDNS name (the official Tailscale app runs on the TV itself);
  - an HTTPS tunnel, `https://marquee.example.com`;
  - a DLNA server's address on the LAN, `http://192.168.1.20:8200`.
- **Pairing.** A Marquee media server or Tape Machine (`/api/v1`) needs this TV paired once: Settings → *Pair with a code*, then enter the 6-digit code with the remote. marquee-server shows the code on its console; on Tape Machine, make a code in its app. A device token can be typed instead (*Enter a device token*).
- Settings also has the saved servers (pick one to switch), *Test connection* (reachability, time, server kind and version, pairing, library size, HLS support), *Forget this server*, subtitles when a title opens (as last set, on or off), audio (original passthrough to the TV or receiver, or stereo), and *Refresh catalog cache*.

The library is cached in SQLite. When the server can't be reached, the cached library stays on screen with a notice, and progress keeps being saved on the TV. Watch state is per profile. It is sent to an `/api/v1` server, and the server's newer records come back, merged by `updated_at`.

Device tokens are kept only in the app's private storage and never leave the TV in a backup. They go only in the `Authorization` header to the server they belong to, and never in a URL or a log line. A redirect to another host drops the header.

## Using it

- **Who's watching?** Each profile keeps its own progress and rows. A Kids profile sees only titles for children on every path: rows, hero, search, Play Something, autoplay, a direct lookup and Settings.
- **Home:** the hero carousel (Left and Right turn it; OK plays; Menu opens details), Continue Watching, Recently Watched and the curated rows. The utility row (Search, Play Something, Home, Movies, TV Shows, Settings, Profile) is row zero on every browse screen. Play Something picks a movie, and does nothing when nothing can play.
- **The player:** Left goes back 10 s and Right on 30 s; holding either for more than half a second scrubs; Rewind and Fast-forward latch a scrub that OK lands. Up or Menu opens audio and subtitles. Back closes a menu, then the controls, then leaves. An episode gets a Next Episode control and the next-episode card before its end. After three episodes in a row with no key pressed for 90 minutes, *Still watching?* asks. A file the TV can't decode, or whose audio or video it has no decoder for, is played through the server's conversion (HLS) when the server offers one. A conversion plays while the server writes it: from the film's start, or from the resume point on Marquee's server (Tape Machine's starts at the beginning, and the player waits at the resume point until the conversion gets there). Until the conversion is done the player knows the film's length only if the library does (an earlier play, or Marquee's server for a file played on the desktop; Tape Machine reports none). Without it the place is still kept as a resume point from 120 s in, never as watched, the controls show no time left, and the next-episode card does not come; the length goes into the record once the conversion is done.
- ***Black Mirror: Bandersnatch*** (the 5:12:14 all-segments master) plays as the interactive film: the choices show over the film, Left and Right pick, and each profile keeps its own story. Its details page offers *Continue the story* and *Start over*. The 93-minute cut plays as a normal film.

## Building

```sh
sh tools/gate.sh          # the gate: tests, lint, the debug APK and a check of it
```

`tools/toolchain.sh` installs JDK 21 and the Android command-line SDK (platform 37.2, build-tools 36.0.0) once, outside the repository: to `/cache` when that folder exists, else `~/.cache/marquee-android-tv`. To work by hand:

```sh
(. tools/toolchain.sh; set +eu; ./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug)
adb install app/build/outputs/apk/debug/app-debug.apk
```

The app targets API 35 and runs on Android TV 8.0 (API 26) and later. It compiles against API 37.2 because current AndroidX (Compose 1.13, Media3 1.11) requires it.

## Layout

- `core/`: plain Kotlin on the JVM, with no Android in it. Holds the Marquee rules (Kids policy, watch rules, rows, hero, search, similarity, the player's rules), the interactive film's story engine and its map, SSDP/DLNA discovery and the folder scan, the `/api/v1` client, and the catalog sync. Tested by `./gradlew :core:test` against real local DLNA/SOAP, SSDP and `/api/v1` servers in both dialects (`core/src/testFixtures`).
- `app/`: the Android app.
  - `data/`: SQLite, discovery with the multicast lock, pictures.
  - `state/AppState.kt`: the library, profiles, watch sync, pairing and settings.
  - `player/`: Media3 behind a small `Playback` interface, and `PlayerController` applying the rules.
  - `ui/`: the Compose for TV screens.
  - Tested under Robolectric: the app state over the same fake servers, the player rules over a fake film and clock, and the screens with D-pad keys.
- `.github/workflows/ci.yml` runs `sh tools/gate.sh`.
