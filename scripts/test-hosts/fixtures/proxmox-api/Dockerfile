# A stand-in for the Proxmox VE API (a contract fake, not Proxmox): the documented shapes of the
# calls OmniTerm makes, over HTTPS with a self-signed certificate, on the same pinned Alpine as the
# other fixtures. It proves OmniTerm's client, not Proxmox itself.
FROM alpine:3.25.1@sha256:deacde40308b959536d03736c06b3d40e090189155a25fe244ec5c606cf9dc2e
RUN apk add --no-cache python3 openssl
COPY fake_pve.py /usr/local/lib/omniterm/fake_pve.py
COPY start.sh /usr/local/bin/omniterm-proxmox-api
RUN chmod 0755 /usr/local/bin/omniterm-proxmox-api
EXPOSE 8006
CMD ["/usr/local/bin/omniterm-proxmox-api"]
