# Website interception via a local DNS-only VPN

Users also want pauses for websites, not just apps. UsageStats cannot see URLs, and AccessibilityService is prohibited (ADR 0001). Eruditio therefore offers an opt-in `VpnService` that is local-only: it claims one fake DNS address, routes only that address, forwards each DNS question unchanged to the network's own resolver and returns the answer untouched. When a name falls under a user-chosen domain, the pause screen appears, with the same always-available Continue; nothing is ever blocked, stored or sent off-device (ADR 0003).

Status: accepted

## Consequences

- Needs the system VPN consent dialog and shows the VPN key icon while on.
- Browsers or apps using DNS-over-HTTPS / Private DNS bypass it and are not seen; documented in Settings.
- A site's own app (for example the Reddit app) also resolves its domain, so it may pause once per minute per domain alongside app interception.
- Only one VPN can be active on Android; turning this on displaces a user's other VPN.
