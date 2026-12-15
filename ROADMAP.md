# Marquee for Google TV and Android TV: roadmap

Owner decisions (Decided) and Foreman's proposals (Suggested). A suggestion moves to Decided only on Hermes's word. A build job removes the part it built.

## Platform adaptation and server settings

### Decided (Hermes, 2026-12-14)
- Adapt Marquee for Google TV and Android TV alongside `marquee-roku`.
- Include configuration settings, including settings for streaming from Tailscale or other non-local media servers as well as local LAN servers.

### Suggested (Foreman)
- Build as a native Kotlin + Jetpack Compose for TV + Media3 (ExoPlayer) app targeting Android TV / Google TV (`minSdk 26`, `targetSdk 35`) with full D-pad focus discipline and `Modifier.safeDrawingPadding()`.
- Match the shipped Marquee desktop (`hermes/marquee`) and Roku (`hermes/marquee-roku`) rules: pinned row-zero utility bar (Search, Play Something, Home, Movies, TV Shows, Settings, Profile), per-profile watch state (90% or last 5 min watched; resume after 120 s on titles >= 5 min), strict Kids profile certification filter on every route, Left -10 s / Right +30 s / hold-to-scrub, audio and subtitle track menu, Next Episode + Still Watching, and *Black Mirror: Bandersnatch* interactive branching playback (`bandersnatch.json`).
- Server sources & Settings screen: support zero-config LAN SSDP/DLNA discovery by default, plus custom server entries for on-device Tailscale (`http://100.x.y.z:<port>` or MagicDNS when the official Tailscale Android TV app runs on the TV) and remote HTTPS tunnels (`tape-machined` / Marquee Media API `/api/v1/...`), 6-digit pairing code login so nobody types long tokens with a TV remote, saved server switching, connection test diagnostics, audio passthrough toggle, and cache refresh without losing watch state.
- Risk: typing URLs and tokens on a D-pad remote is slow and error-prone, and remote tunnels can drop mid-browse. Answer: pair against `tape-machined` with a 6-digit code, keep SSDP automatic on the home LAN, and cache catalog + watch state in SQLite so an offline server shows a clear status banner instead of an empty library.
