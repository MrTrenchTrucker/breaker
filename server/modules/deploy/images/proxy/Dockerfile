# proxy image recipe: the stack's one published port (ADR-055).
#
# Build context is the repository root; nothing is compiled. nginx forwards each
# path to sync-api, whisper-server, web-fe or (when the training switch is on)
# training on the compose network. Plain HTTP: TLS is the admin's choice in
# front of it (ADR-034).
#   docker build -f server/modules/deploy/images/proxy/Dockerfile .
#
# Base: debian:trixie-slim, pinned by digest (read 2026-12-14 from registry-1.docker.io,
# the multi-arch index digest of the tag on that day, so the pin changes no bytes).
# Same base as web-fe (ADR-055).
#
# No EXPOSE line: the compose file publishes the one port, read from
# BREAKER_PROXY_PORT at run time.

FROM debian:trixie-slim@sha256:8aa5a7bf5a1955bddbe7d74fcdd0b91ab30e74362a8b73af672b0481b35b44a0

# nginx-light from Debian's own archive, gettext-base for envsubst at container
# start, and curl for the compose health check; installed and cleaned in one
# layer.
RUN apt-get update \
    && apt-get install -y --no-install-recommends nginx-light gettext-base curl \
    && rm -rf /var/lib/apt/lists/*

# Fixed non-root account and the writable runtime directories nginx needs when
# its master process runs unprivileged (request bodies and proxied replies are
# buffered under /var/lib/nginx).
RUN groupadd --gid 10001 breaker \
    && useradd --uid 10001 --gid breaker --no-create-home --shell /usr/sbin/nologin breaker \
    && mkdir -p /var/lib/nginx/body /var/lib/nginx/proxy /var/lib/nginx/fastcgi \
        /var/lib/nginx/uwsgi /var/lib/nginx/scgi \
    && chown -R breaker:breaker /var/lib/nginx

# Recipe assets: the config template, the two training snippets (the entrypoint
# picks one) and the entrypoint that renders them.
COPY server/modules/deploy/images/proxy/nginx.conf.template /etc/nginx/breaker/nginx.conf.template
COPY server/modules/deploy/images/proxy/training-on.conf.template /etc/nginx/breaker/training-on.conf.template
COPY server/modules/deploy/images/proxy/training-off.conf /etc/nginx/breaker/training-off.conf
COPY server/modules/deploy/images/proxy/docker-entrypoint.sh /usr/local/bin/docker-entrypoint.sh
# The host checkout may carry a restrictive umask's 0600 modes; make the copied
# files readable (and the entrypoint executable) for the non-root account.
RUN chmod -R a+rX /etc/nginx/breaker \
    && chmod a+rx /usr/local/bin/docker-entrypoint.sh

# USER after every root-requiring instruction, so nothing after it runs as root.
USER breaker
# The entrypoint checks the upstreams, renders the config and execs nginx in the
# foreground, so PID 1 is nginx and receives SIGTERM.
ENTRYPOINT ["/usr/local/bin/docker-entrypoint.sh"]
CMD ["nginx", "-c", "/var/lib/nginx/nginx.conf", "-g", "daemon off;"]
