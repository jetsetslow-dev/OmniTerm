FROM alpine:3.25.1@sha256:deacde40308b959536d03736c06b3d40e090189155a25fe244ec5c606cf9dc2e AS docker-host

# restic and Borg give the Backup Age check real repositories to read (see start.sh).
# ansible-core + sshpass run Fleet/Infrastructure playbooks for real in the automation
# suites (password targets need sshpass); Terraform is not an Alpine package, so the
# pinned, checksum-verified release zip is installed below.
ARG TARGETARCH
RUN apk add --no-cache openssh-server shadow sudo tmux screen curl docker-cli docker-cli-compose restic borgbackup ansible-core sshpass \
    && mkdir -p /fixtures /run/sshd \
    && TF_ARCH=$(case "${TARGETARCH:-$(uname -m)}" in amd64|x86_64) echo amd64 ;; arm64|aarch64) echo arm64 ;; *) echo "unsupported arch" >&2; exit 1 ;; esac) \
    && TF_SHA=$(case "$TF_ARCH" in amd64) echo 186e0145f5e5f2eb97cbd785bc78f21bae4ef15119349f6ad4fa535b83b10df8 ;; arm64) echo f85868798834558239f6148834884008f2722548f84034c9b0f62934b2d73ebb ;; esac) \
    && curl -fsSL -o /tmp/terraform.zip "https://releases.hashicorp.com/terraform/1.9.8/terraform_1.9.8_linux_${TF_ARCH}.zip" \
    && echo "$TF_SHA  /tmp/terraform.zip" | sha256sum -c - \
    && unzip -o /tmp/terraform.zip terraform -d /usr/local/bin \
    && rm /tmp/terraform.zip \
    && terraform version | head -1

COPY start.sh /usr/local/bin/omniterm-runtime-host
RUN chmod 0755 /usr/local/bin/omniterm-runtime-host

EXPOSE 2222
ENTRYPOINT ["/usr/local/bin/omniterm-runtime-host"]
ENV OMNITERM_TEST_RUNTIME=docker

FROM alpine:3.25.1@sha256:deacde40308b959536d03736c06b3d40e090189155a25fe244ec5c606cf9dc2e AS podman-host

# nftables: Podman sets up its networks with nft, and the package does not bring it along.
RUN mkdir -p /lib/modules \
    && apk add --no-cache openssh-server shadow sudo tmux curl \
      fuse-overlayfs nftables podman podman-compose shadow-subids \
    && mkdir -p /fixtures /run/sshd \
    && sed -i 's/^#cgroups = "enabled"/cgroups = "disabled"/' \
      /etc/containers/containers.conf
COPY start.sh /usr/local/bin/omniterm-runtime-host
COPY podman-root /usr/local/bin/podman
RUN chmod 0755 /usr/local/bin/omniterm-runtime-host /usr/local/bin/podman

EXPOSE 2222
ENTRYPOINT ["/usr/local/bin/omniterm-runtime-host"]
ENV OMNITERM_TEST_RUNTIME=podman
