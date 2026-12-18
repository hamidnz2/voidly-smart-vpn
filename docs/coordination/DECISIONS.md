# Decisions
- Local engine uses Flow<TraceMeasurement>, cumulative snapshots, not suspend-only result.
- DIRECT: selected VPN endpoint on physical network; VPN: 1.1.1.1 on VPN network only. No protect(), no default-network fallback; fail closed on binding/network changes.
- Cancellation closes sockets/workers; UI owns cancellation display if flow cannot emit terminal state.
- No fabricated hops, RTT or coordinates. GeoIP approximate. Remote trace separate and consent-based.
- Cue owns canonical docs/TRACEROUTE_API.md on its branch; coordinate changes via issue before implementation. Preserve minSdk 24.
