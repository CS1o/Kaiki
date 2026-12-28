# How Kaiki works

Technical notes on the design. For what the app can do, see the [README](../README.md).

## Test run

`Testlauf` (next to the run button in Android Studio) drives the app in the emulator and saves screenshots and a log under
`app/build/outputs/connected_android_test_additional_output`. It tests the release build. It refuses to run while a real
phone is connected, because it removes the app and its rules at the end. The run configuration names `emulator-5554`, so
other devices such as a TV on the Wi-Fi are left alone.

## Structure

| Folder | Contents |
|---|---|
| `net/` | The network core, with no reference to Android: WireGuard, DNS, blocklists, rules, relay |
| `vpn/` | The VPN service, network detection, notifications, tiles |
| `data/` | Rules, settings, log, list downloads, backup |
| `screen/`, `ui/` | Screens and building blocks |

## Two operating modes

**Saver mode** (the normal case): only DNS queries and the home network pass through the tunnel. All other traffic goes out
directly and costs nothing extra.

**Full mode**: all traffic passes through the app. It is needed for strict blocking, for “Internet only through …” and for
“Block connections without DNS lookup”. In automatic mode the app switches by itself.

## Why LocalSend works

Android drops incoming packets from the Wi-Fi as soon as a VPN takes over the default route. Kaiki therefore never sets a
default route. It sets individual ranges and leaves out private networks and multicast. Apps that look for nearby devices
(LocalSend, KDE Connect, Warpinator, Android Auto and others) are also set to “Direct” out of the box and bypass the VPN
entirely. The only exception is Android itself blocking this when “Block connections without VPN” is on. The app warns
about that.

## Limits

In full mode, ping (ICMP) does not get through to the internet. TCP and UDP do. When “Always-on VPN” is turned off in
Android, Android stops the protection and takes away the VPN permission. The app reports this.

## VPN connections

Any number of WireGuard profiles with their own names, at most one of them on (`data/Vpns.kt`). The home network range, names,
remembered Wi-Fi networks and apps belong to the connection. When the active one is deleted, no other one steps in.

“Internet only through …” is the kill switch per app. If this connection is off or down, or another one is on, the app stays
offline (`AppRule.only`). On a remembered home Wi-Fi the VPN rests. There the app goes online directly, as long as “Online
directly at home” is on for the connection. All this applies while protection is running. When it is paused or off, only
Android itself can block (“Block connections without VPN”), but then LocalSend and all apps set to “Direct” have no network
either.

## Protection against leaks

- When Android swaps a tunnel device, there is no route through it for up to 400 ms and traffic goes out directly. As soon as
  there are apps with “Internet only through …”, the service therefore keeps the same device when the VPN changes and only
  swaps the core behind it (`Waechter.apply`, `steady`).
- When an app is blocked, Android closes its open connections. That is what `cuts` counts. It briefly affects all apps, and
  they reconnect.
- Well-known public DNS servers (`Servers.PUBLIC4`, `PUBLIC6`) pass through the app in saver mode too, if “Prevent
  bypassing” is on. Queries to port 53 are answered by the app's own DNS. Everything else to these addresses is blocked,
  including ping.
- The app only asks unencrypted for names of devices on the Wi-Fi, the sign-in page of a hotel Wi-Fi and the address of a DNS
  server you entered yourself. If a home Wi-Fi is remembered, it does not reveal home names to other networks.
- Blocklists and the home address are looked up over encrypted DNS (`Core.lookup`, `net/Https.kt`).
- Traffic that cannot be matched to an app is blocked as soon as there are restricted apps.

By design: DNS queries always go straight to the DNS server, even those of apps with “Internet only through …”. The server
therefore sees the connection's address. When protection is paused or off, everything goes out directly. A work profile or a
second user needs its own VPN app.

## AmneziaWG

`net/Amnezia.kt` changes how the packets look, the encryption stays that of WireGuard. It covers the parameters of versions
1.0 to 3.1: junk packets before a handshake (`Jc`, `Jmin`, `Jmax`), random bytes before each message (`S1` to `S4`), own type
numbers (`H1` to `H4`), imitated packets of other services (`I1` to `I5`), masked headers (`HeaderProtectionKey`), random
trailers and extra padding. A profile without these lines is a plain WireGuard profile and takes the usual path. The code was
checked against the reference server amneziawg-go in all variants.

## Data usage

`data/Usage.kt` reads the counters that Android keeps anyway (`NetworkStatsManager`). They cover all traffic of an app, also what
does not pass through Kaiki, and cost no extra battery. Android keeps them for about 90 days and only gives out numbers per app
for Wi-Fi and mobile data, not for Ethernet. Reading them needs “Usage access”, which the user turns on in Android.

## Wide screens and the remote

From 720 dp in landscape the bar moves to the left and the overview gets two columns (`Context.isWide`). `ui/Focus.kt` draws the
frame around the selected element and keeps the selection when a page is rebuilt. Lists hold the focus themselves and move a
selected row. On a TV the pages leave a margin for overscan.

## Languages

English is in `res/values`, the others in `res/values-xx`. A new language also needs an entry in `Languages.TAGS`,
`res/xml/locales.xml` and its own code in the string `lang`. If the app does not know the system language, everything is in
English, including dates and plurals (`Languages.fit`). The test run opens the main pages in every language and lists texts
that do not fit.

## Home network

Broadcasts do not pass through WireGuard. Apps that search for their server (Jellyfin, Syncthing) therefore need the fixed
address on the road, such as `http://192.168.178.20:8096` or `tcp://192.168.178.20:22000`.

At home the app recognizes your Wi-Fi by the router and rests the tunnel, without location permission.

## DNS servers and fallback

Every server in the list supports DoT (DNS over TLS, port 853) and DoH (DNS over HTTPS, port 443). “Automatic” uses DoT and
switches to DoH if port 853 is blocked. DoH runs over a small HTTP/2 client of its own (`net/Lines.kt`), because Android
without third-party libraries only speaks HTTP/1.1, which Quad9 no longer accepts.

If a DNS server has no fixed address, the app asks the network's DNS for it once.

The fallback server is asked when the chosen one fails or stays silent for two seconds. After three failures the app goes
straight to the fallback for a minute. New servers go into `net/Servers.kt`. Details on seat, Eyes, CLOUD Act and logs are
in `net/Makers.kt`, as of December 2026, based on the providers' privacy policies. They should be checked now and then. The
list is sorted by what a server blocks. The speed test (`net/Speed.kt`) measures the response time on an open connection,
without the setup, and takes the median of several queries.

## Updating blocklists

At midnight or every 12, 8 or 4 hours, counted from midnight. An alarm starts the check, and only what has changed is
downloaded. If the phone was off or had no suitable network, the check is made up for later.

## Connections made by the app itself

The DNS servers (Quad9 over TLS by default) and the fallback, the sources of the active blocklists, and your own VPN server.
Nothing else.
