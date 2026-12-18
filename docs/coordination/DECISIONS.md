# Decisions
- Local engine uses Flow<TraceMeasurement>, cumulative snapshots, not suspend-only result.
- DIRECT: selected VPN endpoint on explicitly bound physical network; VPN: 1.1.1.1 on explicitly bound VPN network only. No default-network fallback; fail closed on binding/network/session changes.
- Owner-approved amendment (2026-12-18): protect() is permitted only for the dedicated DIRECT traceroute socket, when the user explicitly selects DIRECT and Voidly's own VPN is active, solely to reach the selected endpoint. No protect() in DIRECT without VPN, VPN mode, or REMOTE. Check protect() and bind results before sending; abort and close resources on failure. Respect Android Always-on VPN and Lockdown; never bypass their restrictions. Do not change system routing, DNS, VPN configuration or other apps' traffic. UI must clearly disclose that DIRECT runs outside the tunnel.
- Cue: align canonical API and security tests with this amendment; verify on real devices, including network changes, cancellation, split tunneling and Lockdown. Build APK from latest head and record full SHA-256 and CI run ID. Muse: show explicit DIRECT outside-tunnel indication. Keep PRs draft; no merge without owner approval.
- Cancellation closes sockets/workers; UI owns cancellation display if flow cannot emit terminal state.
- No fabricated hops, RTT or coordinates. GeoIP approximate. Remote trace separate and consent-based.
- Cue owns canonical docs/TRACEROUTE_API.md on its branch; coordinate changes via issue before implementation. Preserve minSdk 24.
