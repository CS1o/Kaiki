<p align="center">
  <img src="docs/images/logo.png" width="140" alt="Kaiki logo: a black sun during a total eclipse with a violet corona">
</p>

<h1 align="center">Kaiki</h1>

<p align="center"><b>皆既</b> · <i>totality, the total phase of an eclipse</i></p>

<p align="center">DNS ad blocking, a per-app firewall and your own VPN in one Android app.<br>Go dark. No ads, no tracking, no account.</p>

<p align="center">
  <a href="https://github.com/CS1o/Kaiki/releases/latest"><img src="docs/images/badge_github.png" height="48" alt="Get it on GitHub"></a>
  &nbsp;
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22io.github.cs1o.kaiki%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FCS1o%2FKaiki%22%2C%22author%22%3A%22CS1o%22%2C%22name%22%3A%22Kaiki%22%7D"><img src="docs/images/badge_obtainium.png" height="48" alt="Get it on Obtainium"></a>
</p>

---

> **Made with AI.** The code, the texts and the logo were made by an AI (Claude by Anthropic). The idea, the features, the decisions and the in-depth testing on real devices come from people.

<p align="center">
  <img src="docs/images/screenshots.png" width="900" alt="Five screenshots: the overview with the animated eclipse, the rules of an app, the data usage per app, a VPN connection and the DNS servers">
</p>

Android allows only one VPN at a time. An ad blocker, a firewall and a tunnel to your home network therefore usually get in each other's way. Kaiki does all three jobs in a single app, on your phone or TV, without a server of its own.

## Features

**Block ads and trackers**
- Encrypted DNS over TLS or HTTPS. Quad9 by default, many other servers to choose from, or enter your own
- For each server: where the provider is based, what it filters, what it logs, plus a speed test
- A second server takes over if the first one fails
- HaGeZi blocklists and a few classics, stored on the device and updated on your schedule
- The HaGeZi lists have several sources. If one is down, the next one steps in

**Decide what each app may do**
- Allow, block, or limit an app to the domains you pick
- See which domains an app asked for and allow or block each one with a tap
- Isolate newly installed apps until you decide
- See which apps have no network permission at all

**See who uses your data**
- Received and sent data per app, sorted by what uses the most
- For Wi-Fi, mobile data or both, over a day, a week or a month

**Your own VPN for selected apps**
- For servers that speak the WireGuard protocol. Several connections with their own names, one active at a time, import by QR code, file or text
- AmneziaWG profiles work, too. They disguise the VPN on networks that block WireGuard
- Reach your home network on the road, while everything else goes online directly
- Kill switch per app: "Internet only through …"
- Pauses by itself on your home Wi-Fi, without location permission

**Easy on the battery**
- Normally only DNS and your home network pass through the app. All other traffic takes the direct route
- LocalSend and other apps that look for nearby devices keep working

**Android TV**
- The same app with a wide layout, made for the remote

<p align="center">
  <img src="docs/images/tv.png" width="900" alt="The overview in the wide layout for Android TV and tablets">
</p>

**Languages**

English, Deutsch, Español, Français, Italiano, Português, Nederlands, Polski, Türkçe, Русский, العربية, हिन्दी, Bahasa Indonesia, 日本語, 한국어, 简体中文

Kaiki follows your system language and uses English if it doesn't know it. The translations were made by the AI and have not been checked by native speakers. If something reads wrong, please open an issue.

## Privacy

On its own, Kaiki only connects to the DNS servers you choose, the sources of the blocklists you turn on, and your own VPN server. The app lists all of them under Settings. Nothing is ever sent to the developer. Apart from the Kotlin standard library there is no third-party code in the app.

| Permission | Used for |
| --- | --- |
| VPN | Android asks you when you first turn on protection. DNS and, if needed, other traffic then passes through the app on your device |
| Internet, network state | DNS queries, blocklists, your VPN, and noticing when the network changes |
| Query all apps | Showing your apps so you can set rules for them |
| Foreground service, run at startup | Protection keeps running and comes back after a restart |
| Wake lock | Finishing a blocklist update while the screen is off |
| Notifications (optional) | Status of the protection, blocked connections, new apps |
| Usage access (optional) | Data usage per app. Android counts it anyway, Kaiki only displays it |

Everything marked optional can stay off.

## Good to know

- DNS queries always go straight to the DNS server, even for apps limited to a VPN. The server therefore sees your connection's address
- While protection is paused or off, all traffic goes out directly. Only Android's own "Block connections without VPN" can prevent that, but then LocalSend has no network either
- A work profile or a second user needs its own VPN app
- In full mode, ping does not get through to the internet. TCP and UDP do
- Ads that come from the same servers as the content, as on YouTube, cannot be blocked by DNS

## Install

You need Android 12 or newer.

1. Download the APK from the [latest release](https://github.com/CS1o/Kaiki/releases/latest) and open it.
2. Open Kaiki and tap "Turn on". Android asks once whether the app may set up a VPN.

For updates, add `https://github.com/CS1o/Kaiki` to [Obtainium](https://github.com/ImranR98/Obtainium).

If you want to see the data usage, Android may block that access for apps that do not come from a store. In that case open the app info of Kaiki, tap the three dots and allow restricted settings.

## Build

Open the folder in Android Studio and press Run, or:

```
./gradlew assembleRelease
```

The APK ends up in `app/build/outputs/apk/release`, signed with the debug key of your computer. The repository contains no signing key.

[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) explains the design and how the test run works. Comments in the code are in German.

## License

Copyright (C) 2026 CS1o

Kaiki is source-available under the [PolyForm Noncommercial License 1.0.0](LICENSE.md).

- **Allowed:** using it, reading and changing the code, and sharing it, as long as no commercial purpose is involved
- **Not allowed:** selling it, or using the code in a paid or otherwise commercial product or service
- Anyone who passes it on must include the license and the notice at the top of it

This is a summary. The license text is what counts.

## Credits

- **Kotlin standard library**, © JetBrains s.r.o. and contributors, Apache License 2.0. It is the only library in the app
- **[TweetNaCl](https://tweetnacl.cr.yp.to/)**, public domain. The X25519 key exchange follows its approach
- **WireGuard protocol**, implemented from its public description. Kaiki is not part of the WireGuard project and not endorsed by it. "WireGuard" and the "WireGuard" logo are registered trademarks of Jason A. Donenfeld, [wireguard.com](https://www.wireguard.com/)
- **AmneziaWG protocol**, implemented from its [public description](https://github.com/amnezia-vpn/amneziawg-go). Kaiki is not affiliated with Amnezia
- **Blocklists** are not part of this project. The app loads them from their authors: [HaGeZi](https://gitlab.com/hagezi/mirror) (GPL-3.0), [AdGuard DNS filter](https://github.com/AdguardTeam/AdGuardSDNSFilter) (GPL-3.0), [StevenBlack](https://github.com/StevenBlack/hosts) (MIT), [Peter Lowe](https://pgl.yoyo.org/adservers/) (own terms)
- **DNS services** belong to their providers, and their terms apply. The details shown about them come without guarantee
- **Inspiration:** [Rethink](https://github.com/celzero/rethink-app), [TrackerControl](https://github.com/TrackerControl/tracker-control-android) and [WG Tunnel](https://github.com/wgtunnel/android) showed what is possible on Android. Kaiki is written from scratch, contains no code from them and is not affiliated with them
