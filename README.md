<img src="docs/images/logo.png" width="112" alt="">

# Kaiki

**DNS ad blocking, a per-app firewall and your own VPN in one Android app. Go dark.**

> [!IMPORTANT]
> **Kaiki was built with AI.** The code, the texts and the logo were created with Claude, an AI model by Anthropic.
> **People** came up with the idea, chose and designed the features, made the decisions and did the in-depth testing on
> real devices.

Android allows only one VPN at a time. An ad blocker, a firewall and a tunnel to your home network therefore usually
get in each other's way. Kaiki does all three jobs in a single app, on your phone, without a server of its own.

*Kaiki* (皆既) is the Japanese word for the total phase of an eclipse.

<p><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="19%" alt="Overview with the animated eclipse"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="19%" alt="Rules for one app"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="19%" alt="A VPN connection"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="19%" alt="DNS servers"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" width="19%" alt="Blocklists"></p>

## Features

**Block ads and trackers**
- Encrypted DNS over TLS or HTTPS. Quad9 by default, many other servers to choose from, or enter your own
- For each server: where the provider is based, what it filters, what it logs, plus a speed test
- A second server takes over if the first one fails
- HaGeZi blocklists and a few classics, stored on the phone and updated on your schedule

**Decide what each app may do**
- Allow, block, or limit an app to the domains you pick
- See which domains an app asked for and allow or block each one with a tap
- Block newly installed apps until you decide
- See which apps have no network permission at all

**Your own VPN for selected apps**
- For servers that speak the WireGuard protocol. Several connections with their own names, one active at a time, import by
  QR code or file
- Reach your home network on the road, while everything else goes online directly
- Kill switch per app: “Internet only through …”
- Pauses by itself on your home Wi-Fi, without location permission

**Easy on the battery**
- Normally only DNS and your home network pass through the app. All other traffic takes the direct route
- LocalSend and other apps that look for nearby devices keep working

**Languages**

English, Deutsch, Español, Français, Italiano, Português, Nederlands, Polski, Türkçe, Русский, العربية, हिन्दी, Bahasa Indonesia, 日本語, 한국어, 简体中文

Kaiki follows your system language and uses English if it doesn't know it. The translations were made by the AI and have not been checked by native speakers. If something reads wrong, please open an issue.

## Privacy

No ads, no tracking, no account. On its own, Kaiki only connects to the DNS servers you choose, the sources of the
blocklists you turn on, and your own VPN server. The app lists all of them under Settings. Nothing is ever sent to the
developer.

## Good to know

- DNS queries always go straight to the DNS server, even for apps limited to a VPN. The server therefore sees your
  connection's address
- While protection is paused or off, all traffic goes out directly. Only Android's own “Block connections without VPN”
  can prevent that, but then LocalSend has no network either
- A work profile or a second user needs its own VPN app
- In full mode, ping does not get through to the internet. TCP and UDP do

## Install

Requires Android 12 or later. Add `https://github.com/CS1o/Kaiki` to
[Obtainium](https://github.com/ImranR98/Obtainium), or download the APK from the
[releases page](https://github.com/CS1o/Kaiki/releases).

## Build

Open the folder in Android Studio and run it. The design is described in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).
Comments in the code are in German.

## License

© 2026 CS1o. Kaiki is source-available under the [PolyForm Noncommercial License 1.0.0](LICENSE.md).

- **Allowed:** using it, reading and changing the code, and sharing it, as long as no commercial purpose is involved
- **Not allowed:** selling it, or using the code in a paid or otherwise commercial product or service
- Anyone who passes it on must include the license and the notice at the top of it

This is a summary. The license text is what counts.

## Credits

- **Kotlin standard library**, © JetBrains s.r.o. and contributors, Apache License 2.0. It is the only library in the app
- **[TweetNaCl](https://tweetnacl.cr.yp.to/)**, public domain. The X25519 key exchange follows its approach
- **WireGuard protocol**, implemented from its public description. Kaiki is not part of the WireGuard project and not
  endorsed by it. "WireGuard" and the "WireGuard" logo are registered trademarks of Jason A. Donenfeld,
  [wireguard.com](https://www.wireguard.com/)
- **Blocklists** are not part of this project. The app loads them from their authors:
  [HaGeZi](https://github.com/hagezi/dns-blocklists) (GPL-3.0),
  [AdGuard DNS filter](https://github.com/AdguardTeam/AdGuardSDNSFilter) (GPL-3.0),
  [StevenBlack](https://github.com/StevenBlack/hosts) (MIT), [Peter Lowe](https://pgl.yoyo.org/adservers/) (own terms)
- **DNS services** belong to their providers, and their terms apply. The details shown about them come without guarantee
- **Inspiration:** [Rethink](https://github.com/celzero/rethink-app),
  [TrackerControl](https://github.com/TrackerControl/tracker-control-android) and
  [WG Tunnel](https://github.com/wgtunnel/android) showed what is possible on Android. Kaiki is written from scratch,
  contains no code from them and is not affiliated with them
