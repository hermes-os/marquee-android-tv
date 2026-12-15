# Marquee for Google TV and Android TV

Ten-foot Google TV and Android TV application for browsing and playing a Marquee and Tape Machine media library over a local network, Tailscale, or an HTTPS tunnel.

## Stack and contracts

- Kotlin, Jetpack Compose for TV, Media3 (ExoPlayer), and SQLite.
- Shares Marquee's browse, profile, Kids certification, watch-state, and player key rules (`marquee` and `marquee-roku`), including interactive branching playback for *Black Mirror: Bandersnatch*.
- Connects automatically to LAN DLNA media servers or to configured local, Tailscale (`100.x` / MagicDNS), and remote HTTPS Marquee / `tape-machined` servers.
