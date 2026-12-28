# A read-only SNMP agent for OmniTerm's SNMP device suite: net-snmp on the same pinned Alpine as the
# runtime hosts. The community and the v3 password come from the environment at start (see start.sh).
# iproute2 makes the veth pair that gives the fixture an interface with no link.
FROM alpine:3.25.1@sha256:deacde40308b959536d03736c06b3d40e090189155a25fe244ec5c606cf9dc2e
RUN apk add --no-cache net-snmp iproute2
COPY start.sh /usr/local/bin/omniterm-snmp-device
RUN chmod 0755 /usr/local/bin/omniterm-snmp-device
EXPOSE 1161/udp
CMD ["/usr/local/bin/omniterm-snmp-device"]
