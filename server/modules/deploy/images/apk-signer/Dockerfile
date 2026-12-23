# apk-signer image recipe: the tools that make a server's keystore and align and
# sign its app. No service runs in it.
#
#   docker build -t breaker-apk-signer:1 \
#       -f server/modules/deploy/images/apk-signer/Dockerfile .
#
# Build context is the repository root; nothing is copied from it (the sibling
# Dockerfile.dockerignore denies everything).
#
# Base: debian:trixie-slim, the digest pin web-fe and proxy use. The tools are
# Debian's own packages, so no Android SDK is needed: /usr/bin/apksigner, zipalign,
# and keytool from the headless Java runtime.
#
# No ENTRYPOINT: each script names the tool it runs, the caller's UID:GID, its
# mounts and no network. The image holds no key.

FROM debian:trixie-slim@sha256:8aa5a7bf5a1955bddbe7d74fcdd0b91ab30e74362a8b73af672b0481b35b44a0

# The man page folder is absent in the slim base, and the Java package's setup
# links into it.
RUN mkdir -p /usr/share/man/man1 \
    && apt-get update \
    && apt-get install -y --no-install-recommends apksigner zipalign default-jre-headless

# The build stops here when a tool is not where the scripts look for it.
RUN test -x /usr/bin/apksigner && command -v zipalign && command -v keytool

# Non-root account for a run that names no user.
RUN groupadd --gid 10001 breaker \
    && useradd --uid 10001 --gid breaker --no-create-home --shell /usr/sbin/nologin breaker

USER breaker
