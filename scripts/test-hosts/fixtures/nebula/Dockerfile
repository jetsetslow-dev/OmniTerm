# Repository-built, checksum-verified Go module and userspace networking; no host TUN or privileges.
FROM alpine:3.25.1@sha256:deacde40308b959536d03736c06b3d40e090189155a25fe244ec5c606cf9dc2e
COPY .build/nebulalab /usr/local/bin/nebulalab
ENTRYPOINT ["/usr/local/bin/nebulalab"]
