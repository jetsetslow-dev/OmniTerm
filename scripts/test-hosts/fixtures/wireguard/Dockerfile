# WireGuard peer for the per-host VPN tunnel suite (E2eVpnTunnelTest). Userspace wireguard-go with
# the real wg tools, so the host needs no kernel module, only /dev/net/tun.
FROM alpine:3.25.1@sha256:deacde40308b959536d03736c06b3d40e090189155a25fe244ec5c606cf9dc2e
RUN apk add --no-cache wireguard-tools wireguard-go iproute2 socat dnsmasq
COPY entrypoint.sh /entrypoint.sh
ENTRYPOINT ["/bin/sh", "/entrypoint.sh"]
