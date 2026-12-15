# Voidly Smart VPN · 0.6.0 debug

Developer · hamidnz2

Use Servers → Add servers to scan a QR code or choose an image. Codes contain one plain WireGuard or AmneziaWG configuration, including its private key. Decoding takes place on the device. Never publish a QR code. Multi-select deletes only marked entries. Removing the last entry also deletes the corresponding subscription. Refreshing a retained subscription may restore profiles.

Home uses a fixed viewport with a two-column layout for wide windows. The server list and settings still scroll.

For standard WireGuard entries, select Copy for v2rayNG and import from clipboard in v2rayNG. The wireguard URI contains the private key and optional preshared key. Version 2.1.7 ignores the DNS parameter. Check routing, DNS and per-app settings in the receiving client. Use the original Voidly link or .conf for AWG.

Home displays recent tunnel throughput using byte deltas and elapsed time, plus session totals. A dash means there are not yet two usable samples. Servers groups entries by subscription ID, with editable local nicknames. Voidly-issued entries use the existing Voidly label format. Manual files using the same naming pattern may appear there too.

Use the server menu to share one normalized .conf through the Android chooser or copy a Voidly Smart link. Both formats contain the private key in recoverable form. The app marks the clip sensitive, but keyboards or clipboard history may retain it. The recipient imports the link via Paste from clipboard. The app registers no external link handler. The read grant checks a random URI and expires after two minutes, process exit or a new file share. Copies already received remain usable. For storage use encrypted export.

Get all Voidly profiles requests available locations sequentially while the app remains open. It skips recognized current profiles, may stop at service limits, and can be cancelled between requests.

The AWG backend and its Android VPN service share a private `:awg` process. The foreground coordinator binds to a non-exported AIDL service and checks the process ID. The worker checks the caller UID. A process boundary contains native crashes but shares the app UID and storage. Confirm actual connectivity with the instrumentation test before relying on this build. The previous build passed the WireGuard echo check and exited during AWG startup.

[نقشهٔ معماری و آزمون‌ها](docs/ARCHITECTURE_FA.md) · [راهنمای فارسی ادامه با مدل سبک‌تر](docs/HANDOFF_FA.md)

Native Kotlin and Compose client for Android 8+. Android handles the kill switch. Connect once, then open Android VPN settings from Settings → Kill Switch. Enable Always-on VPN and Block connections without VPN for Voidly Smart. Without blocking enabled, teardown and retries can route traffic outside the tunnel. With blocking enabled, apps outside the VPN may lose internet access. This development build has not been verified for leak protection during reboot, connection failure or network changes.

## Build and verification

Open the project root in Android Studio or use JDK 21, SDK platform 36, Build Tools 35.0.0, platform-tools and the included Gradle 8.11.1 wrapper. Use `gradlew.bat` on Windows.

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
./gradlew connectedDebugAndroidTest
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Each clean environment generates its own debug signer. Switching between differently signed builds may require uninstalling the old app and will remove local data. Export backups first.

Actions builds the APK, verifies its signature and alignment and uploads it with SHA-256 for 14 days. The hosted emulator step loads both native libraries and tests Keystore. The additional handshake test only runs with the ephemeral peer created by the CI scripts. It exchanges public keys with a temporary Linux WireGuard interface, then checks a fresh handshake, a random UDP echo and incoming bytes in Android Include mode. The AWG check uses a compatible junk-only profile. This is not validation of a remote provider or a server using all AWG extensions. No device, account or provider secrets are required. For actual outcomes see the individual test reports and Actions run.

## Connect

1. Choose **Servers → Add servers**. Import one or more files, paste a profile explicitly, or supply an HTTPS subscription. A GitHub file URL is converted to raw content. Only use sources you trust. A source may know the private key it distributes and can replace profiles on refresh. Avoid public repositories containing private keys.
2. Use one client interface and one peer per exit. Provide an IPv4 address, private key, peer public key, endpoint, full IPv4 route and usable DNS in the file or settings. Multiple profiles may be concatenated or separated with `---` and the feed can be Base64 encoded. Each request is limited to 1 MiB and 64 profiles. HTTP redirects, scripts, proxy sections, multi-peer configurations and partial IPv4 routes are rejected. DNS overrides take comma-separated IP literals. With IPv6 unavailable or disabled, the app removes IPv6 addresses, routes and DNS for the full-tunnel VPN.
3. Choose Auto to match the profile, WireGuard to disable AWG, or AmneziaWG to run ordinary WireGuard files with compatibility headers and a short junk train. Custom header and padding settings must match the server. No profile is rewritten in storage. The log shows the actual engine and handshake stages and allows saving or copying sanitized events. The fastest button uses measured host latency among eligible, responsive exits. It cannot verify the tunnel. AWG uses the third-party [Android tunnel fork](https://central.sonatype.com/artifact/com.zaneschepke/amneziawg-android/2.3.7). The client cannot install a server, change its parameters or turn a standard endpoint into an AWG endpoint.
4. Select **Settings → Separate apps**. Disabled covers all apps, Include covers only the selected apps, and Exclude covers all except the selection. Only launcher-visible apps are selectable. Missing selections fail closed at connection time. An empty Include selection is rejected. Imported routing lists are stripped. Changes take effect next connection.
5. Choose an exit, tap power and accept the Android VPN prompt. The app uses the tunnel libraries’ protected Android VpnService implementations and a foreground coordinator. Green requires a fresh native peer handshake. Received and sent values are peer counters. They do not prove internet access. Keepalive is capped at 25 seconds to prompt a handshake and rekey during idle periods.
6. Measure host reachability with the VPN off. The list sorts by measured response time. A host ignoring a probe is inconclusive. Handshake timeout is 20 seconds and a handshake older than three minutes triggers recovery. Optional failover uses favorites, health and latency. It may change providers. Reconnect is bounded to three rounds and requires an existing foreground session. Auto refresh uses WorkManager every six hours when idle and attempts to refresh a failing feed once per recovery cycle. Manual files need re-import. Removing a subscribed row removes that feed and its profiles.

## Locations and quick actions

Home and Servers offer a single action to fetch available Voidly regions. Requests run one at a time with a six-second pause. A saved unexpired region is skipped until its UTC expiration date unless flagged failed. Cancellation stops new requests and keeps completed imports. Rate limits and authentication failures stop the batch. The app preserves any current selection. Settings shows the installed version under About.

The country estimate for manual imports uses bundled IPv4 and IPv6 server-country tables from [sapics/ip-location-db](https://github.com/sapics/ip-location-db) under [PDDL](https://opendatacommons.org/licenses/pddl/1-0/). Rebuild them using python tools/country_index.py server-country-ipv4.csv server-country-ipv6.csv. Hostname and label hints are less reliable. Measuring latency also uses the IP already resolved by that operation. No endpoint is sent to a geolocation API. A VPN endpoint can differ from its internet exit.

## Voidly integration

For AWG profiles without any H fields the parser supplies the [documented standard header values](https://docs.amnezia.org/documentation/amnezia-wg/). [Partial compatibility settings can cause native startup failures](https://github.com/wgtunnel/android/issues/1117). If you provide custom headers, include all four non-overlapping values or ranges. A positive Jc needs positive Jmin and Jmax. AWG 3.1-only fields are unsupported.

Choose Add servers, check the available regions, then tap one city to request a single profile. The app checks [public availability](https://voidly.ai/vpn/agents) and follows the [web generator](https://voidly.ai/vpn) request format. It creates a new key pair on the device and posts only the public key alongside the region and setup preferences. It validates the returned WireGuard template and saves the completed profile encrypted. The website session route has no published third-party stability guarantee. Access or rate limits can block issuance. The app does not replay requests, use browser cookies or automate sign-in. Use the website if sign-in is required. Check the actual exit and expiry. [Renewal](https://voidly.ai/vpn/guide) requires a fresh config. No automatic renewal or bulk issuance is enabled.

## Privacy and release checks

The app never posts private keys. Keystore AES-GCM encrypts normalized profiles and subscription URLs with row-specific authenticated data. Room stores local labels, favorites and health outside the ciphertext. App selection and settings stay in private preferences. Activity history is limited to 100 in-memory status events. The app does not write peer details to logs. Native dependencies and the OS need independent review. Clipboard and original files are outside app control. Export creates an authenticated encrypted .vsmart backup using PBKDF2-HMAC-SHA256 with a random salt and 600,000 iterations. Use a strong, unique passphrase. Backups exclude device settings and feed URLs.

Before shipping, review the [original audit and release gates](ROADMAP.md). Test DNS and IPv6 behavior under both transports, package changes, permission revocation, roaming, idle, process death, subscription rotation, full AWG server interoperation and native dependency logging. Use an independently managed release signer. Never store signing keys, real profiles or credentials in the repository.
