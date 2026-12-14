# NetBird support: assessment

Can OmniTerm carry connections through a NetBird network the way it
already does through WireGuard, Tailscale/Headscale, Nebula and
Cloudflare Access — in-process, userspace, handing the app one end of
a socket pair (`DialFd` in `tunnel/omnitunnel`)? Short answer:
**not by embedding NetBird's client**, and a from-scratch client is
not a responsible unit of work for this repository today. This note
records the evidence and what would change the answer.

## How the existing carriers fit

Every tunnel kind in `tunnel/omnitunnel` implements one small
interface: dial `host:port` inside the tunnel before a deadline, and
report state, addresses, bytes and problems. Tailscale is the closest
analogue to NetBird: `tailscale.go` embeds the `tsnet` library
(server-side Tailscale node), signs in with an auth key or browser
flow against a control URL, keeps node state in an app-owned
`StateStore`, and dials through tsnet's netstack. Headscale is the
same carrier pointed at a self-hosted control server. Nothing listens
on a port, no OS tun device is created, and the phone's system VPN
slot is never used.

## What NetBird's client actually is

NetBird (github.com/netbirdio/netbird) is BSD-3-Clause for the client
(the `management/`, `signal/`, `relay/` server trees are AGPLv3).
Its Go module is `github.com/netbirdio/netbird`, and the whole
client engine — peer connections, route manager, DNS, firewall,
profile/config management — lives under `client/internal/`. Go's
`internal/` rule makes those packages importable only from within
the NetBird module, so `tunnel/` cannot depend on the engine the way
it depends on `tailscale.com/tsnet`. (Verified against `main` on
2026-12-12: `client/internal/engine.go`, `dns/`, `peer/`,
`routemanager/`, `profilemanager/`.)

What NetBird does publish for mobile are gomobile wrapper packages,
`client/android` and `client/ios/NetBirdSDK`. They are not dial
libraries: they are the mobile faces of their own VPN app. They
drive the internal engine through a `TunAdapter` — an OS tunnel
device (Android `VpnService`, iOS packet tunnel) — and own profile
management, login, DNS routing and route selection around it.
Embedding them would mean:

- claiming the system VPN slot, contradicting OmniTerm's design
  decision that tunnels live in-process and only while the app runs
  (see the VPN row in `docs/IOS_PORT_GAPS.md`);
- shipping two gomobile libraries in one app (ours and theirs each
  embed a Go runtime), which does not work — the sources would have
  to be merged into a single bind, i.e. vendoring/forking their
  client tree (BSD-3 permits it) and rebasing it forever;
- pulling in the full client (routemanager, dns, peer, firewall,
  anonymize, profilemanager, their WireGuard fork) on top of the
  already-large tailscale+netstack binary, with iOS memory limits
  still unmeasured for what we have (docs/IOS_PORT_GAPS.md).

## The other route: implement the NetBird protocol subset ourselves

A carrier could in principle speak NetBird's management protocol
(setup-key registration, peer sync over gRPC, WireGuard peer
configuration) and feed peers into the same wireguard-go netstack
the WireGuard carrier uses. That is reimplementing a third-party
client's control plane: registration and key exchange, the sync
stream's encrypted peer updates, routes and DNS distribution, and —
the hard part — the signal server's peer-to-peer endpoint exchange
and relay fallback that make NetBird work across NATs. Without the
signal/relay side, peers would only reach each other on friendly
networks. A faithful subset is a multi-week, protocol-tracking
commitment, and it cannot be verified without a self-hosted
management+signal+relay fixture stack. It should not be faked with
a stub that accepts settings and cannot dial.

## Recommendation

Defer NetBird. Revisit when one of these becomes true:

1. NetBird publishes a supported library API for userspace dialing
   (the way `tsnet` is a library), or
2. the maintainer decides a vendored fork of their client is worth
   the permanent rebase cost, or
3. a narrower supported path appears (e.g. an official WireGuard
   config export that stays valid as peers change — today a static
   config goes stale as the management server rekeys/redistributes
   peers).

If it is ever built, it slots into the existing shape: a new carrier
file plus `StartNetBird`/`CheckNetBird` in `tunnel/omnitunnel`, a
`TunnelKinds` entry and settings form on the Kotlin side, settings
JSON along the lines of `tailscaleConf` (management URL, setup key,
hostname, state store), credentials carried by the existing tunnels
backup section (no new backup schema needed beyond the kind's
settings), and a self-hosted NetBird fixture in `scripts/test-hosts`
for the device sweep. Until then, users reach NetBird networks
through a WireGuard configuration for the specific peer, with the
staleness caveat above.
