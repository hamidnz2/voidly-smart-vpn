# Voidly Smart VPN engineering roadmap

## Baseline audit • 13 December 2026

The downloaded ZIP contained five files. The separate README matches the archived copy. The Gradle settings declare standard repositories, but the project has no wrapper, AndroidX properties, dependency verification, CI or tests. The manifest declares a launcher and the internet permission. VPN registration depends on a transitive manifest. No foreground session, notification controls, RTL declaration or backup rules beyond allowBackup were present.

The single activity owns the GoBackend, an uncancelled coroutine scope and a map of cleartext profiles keyed by filenames. Rotation can lose control of a tunnel. Duplicate names overwrite, streams have no size limit, parsing occurs on the UI thread, permission results can race selection changes, and a backend UP result does not verify a peer. Routes are injected by case-sensitive replacement. There is no package validation or clear handling of a removed app. The three mode names and selections are persisted. The dark-only screen has a spinning arc and an error message. There is no server health model, refresh, automatic recovery, encrypted persistence, AWG engine, statistics, export, settings for DNS and IP families, favorites, localization or test harness.

## Delivery sequence

1. Reproduce the build with pinned tools, inspect the library APIs and confirm the provider contract.
2. Bound and validate imports, store profiles under Android Keystore encryption, test routing, DNS, IPv6 and refresh logic.
3. Own session lifetime in a foreground service. Verify native peer handshakes, handle revocation and cancellation, and test retry decisions.
4. Connect Compose screens to persisted settings, live counters, diagnostics and the six connection states. Supply English and Persian resources.
5. Run JVM tests, lint, packaging, signing and cloud CI. Exercise device-only paths separately.
6. Gate production release on live WG and AWG handshakes with authorized peers, routing and leak tests, device background testing, third-party review and release signing.
