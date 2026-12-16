# Changelog

## Unreleased

- First version of Marquee for Google TV and Android TV. Ten-foot screens in the desktop's palette:
  - Who's watching?
  - Home, with the hero carousel, Continue Watching, Recently Watched and the curated rows
  - Movies and TV Shows
  - details pages for movies, shows and episodes, with More Like This
  - Search with the remote
  - Settings
  - the pinned utility row on every browse screen
- The library comes from the home network's DLNA server, found by itself, or from a Marquee media server or Tape Machine (`/api/v1`) over the LAN, Tailscale (`100.x.y.z`, MagicDNS) or an HTTPS tunnel. Pairing is by a 6-digit code. Saved servers can be switched, and the connection can be tested.
- The library is cached on the TV, and an unreachable server never empties it. Watch state is kept per profile and synced with an `/api/v1` server.
- Kids profiles see only titles for children on every path.
- The player (Media3) follows the desktop's rules:
  - Left 10 s back, Right 30 s on, hold to scrub
  - an audio and subtitle menu
  - the next-episode card and Still watching?
  - conversion on the server for a file the TV can't decode, including a file whose audio or video it has no decoder for at all
  - a conversion the server is still writing plays from the film's start, or from the resume point on Marquee's server, and its unfinished length never marks a film watched or clears its resume point
  - a conversion of a film the server gives no length for (Tape Machine never does; Marquee's server only after a desktop play) keeps its resume point from 120 s in, and the real length replaces the unknown one once the conversion is done
  - *Black Mirror: Bandersnatch* as an interactive film, with each profile's own story
- Device tokens stay in the app's private storage. They are excluded from backups and sent only to their own server, in a header.
- The gate (`sh tools/gate.sh`) and CI run it on every push. The gate covers:
  - JVM tests against real local DLNA, SSDP and `/api/v1` servers
  - Robolectric tests of the app state, the player and the D-pad screens
  - lint
  - a check of the debug APK
