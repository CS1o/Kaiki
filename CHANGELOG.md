# Changelog

The app is called Kaiki since 1.7. The versions before that were private test versions.

## 2.0.1 (2026-12-31)

- The HaGeZi blocklists load again. GitHub suspended the account of their author on December 31, 2026, so a new installation of an earlier version gets no HaGeZi lists
- The lists now come from HaGeZi's own mirror. If it is down, Kaiki tries GitLab, Codeberg and GitHub in turn

## 2.0 (2026-12-28)

- Data usage per app: a new part of the log shows how much each app received and sent. Sort by total, received or sent, filter by Wi-Fi or mobile data, for the last 24 hours, a day, a week or a month
- The page of an app shows its data usage as well
- AmneziaWG: import profiles that disguise the VPN on networks that block WireGuard. Versions 1.0 to 3.1 of the protocol work
- Android TV: a wide layout, full control with the remote and a banner on the home screen. Tablets in landscape get the wide layout, too
- On a TV, VPN profiles can be entered as text, for example with the remote app on your phone

## 1.9 (2026-12-28)

- 14 more languages: Spanish, French, Italian, Portuguese, Dutch, Polish, Turkish, Russian, Arabic, Hindi, Indonesian, Japanese, Korean and Simplified Chinese
- Arabic is laid out from right to left
- The overview now also fits on small phones without scrolling

## 1.8 (2026-12-27)

- Settings moved into the bottom bar
- The overview fits on one screen without scrolling
- The Back button always leads to the overview first instead of closing the app

## 1.7 (2026-12-26)

First public version.

- DNS ad blocking with encrypted DNS over TLS or HTTPS, a fallback server and HaGeZi blocklists
- Per-app firewall: allow, block, or limit an app to the domains you pick
- Your own VPN for selected apps, with servers that speak the WireGuard protocol
- Follows the system language, in English and German
