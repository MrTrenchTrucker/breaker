# training image recipe (ADR-057, proposed): the Kotlin service only.
#
# The trainer runs in its own image (images/trainer-runner). This image holds no Python,
# no trainer and no model. The service reaches the trainer only through two spool volumes
# that compose mounts here; the service joins spool group 10003 through compose group_add.
#
# Build context is the repository root. The host builds the service's distribution first;
# nothing is compiled inside the image:
#   ./gradlew :server:modules:training:installDist
#   docker build -f server/modules/deploy/images/training/Dockerfile .
#
# Two stages. The stage named native takes the SQLite JDBC native library out of the service's
# jars at build. It checks that exactly one jar holds a native library (by the extension of its
# entries), that this jar is a sqlite-jdbc jar, and that exactly one sqlite-jdbc jar is present.
# It extracts the x86_64 library entry, checks the file is an ELF binary, and checks that the
# extracted bytes equal the entry read again. Only that one file is kept. The final stage copies
# that file to /opt/breaker/training/native. Why: the SQLite driver would unpack the library into
# /tmp at run time, and the container mounts /tmp noexec. The unzip tool is installed in the
# native stage only, so the final image has no unpacking tool.
#
# Base: eclipse-temurin:25-jre, pinned by digest (read 2026-12-06 from registry-1.docker.io,
# the multi-arch index digest of the tag). The service targets Java 25
# (server/modules/training/build.gradle.kts), and the image sets JAVA_HOME and PATH itself.
#
# No EXPOSE line: the port comes from BREAKER_TRAINING_PORT and the compose overlay.

FROM eclipse-temurin:25-jre@sha256:9d77fb5aea608a432ba5d27f56955e785b8f7f2f646672f702d1c662d4de556c AS native

RUN apt-get update \
    && apt-get install -y --no-install-recommends unzip \
    && rm -rf /var/lib/apt/lists/*

# The service's jars only (the installDist lib folder), for the native stage to read.
COPY server/modules/training/build/install/training/lib/ /stage/lib/

RUN set -eu; \
    native_count=0; native_jar=""; native_names=""; \
    for j in /stage/lib/*.jar; do \
        names="$(unzip -Z1 "$j")"; \
        if printf '%s\n' "$names" | grep -Eq '\.(so|dylib|dll|jnilib)(\.[0-9]+)*$'; then \
            native_count=$((native_count + 1)); native_jar="$j"; native_names="$native_names $(basename "$j")"; \
        fi; \
    done; \
    if [ "$native_count" -ne 1 ]; then \
        echo "training image: expected exactly one jar with a native library, found $native_count:$native_names" >&2; \
        exit 1; \
    fi; \
    case "$(basename "$native_jar")" in sqlite-jdbc-*) ;; *) echo "training image: the native library is not in a sqlite-jdbc jar" >&2; exit 1;; esac; \
    sqlite_count=0; \
    for j in /stage/lib/sqlite-jdbc-*.jar; do \
        if [ -f "$j" ]; then sqlite_count=$((sqlite_count + 1)); fi; \
    done; \
    if [ "$sqlite_count" -ne 1 ]; then \
        echo "training image: expected exactly one sqlite-jdbc jar, found $sqlite_count" >&2; \
        exit 1; \
    fi; \
    entry="org/sqlite/native/Linux/x86_64/libsqlitejdbc.so"; \
    mkdir -p /stage/native; \
    unzip -p "$native_jar" "$entry" > /stage/native/libsqlitejdbc.so || { echo "training image: the library entry is missing from the sqlite-jdbc jar" >&2; exit 1; }; \
    if [ ! -s /stage/native/libsqlitejdbc.so ]; then echo "training image: the extracted library is empty" >&2; exit 1; fi; \
    magic="$(od -An -tx1 -N4 /stage/native/libsqlitejdbc.so | tr -d ' \n')"; \
    if [ "$magic" != "7f454c46" ]; then echo "training image: the extracted library is not an ELF file" >&2; exit 1; fi; \
    extracted_sha="$(sha256sum /stage/native/libsqlitejdbc.so | cut -d' ' -f1)"; \
    entry_sha="$(unzip -p "$native_jar" "$entry" | sha256sum | cut -d' ' -f1)"; \
    if [ -z "$extracted_sha" ] || [ -z "$entry_sha" ] || [ "$extracted_sha" != "$entry_sha" ]; then \
        echo "training image: the extracted library does not match its jar entry" >&2; \
        exit 1; \
    fi; \
    chmod 0755 /stage/native; chmod 0644 /stage/native/libsqlitejdbc.so; chown root:root /stage/native /stage/native/libsqlitejdbc.so

FROM eclipse-temurin:25-jre@sha256:9d77fb5aea608a432ba5d27f56955e785b8f7f2f646672f702d1c662d4de556c

# curl is for the compose health check; installed and cleaned in one layer.
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

# Fixed non-root account (uid/gid 10001, the same as the other Breaker images), and the spool
# group (gid 10003), which the trainer-runner image also uses.
RUN groupadd --gid 10001 breaker \
    && useradd --uid 10001 --gid breaker --no-create-home --shell /usr/sbin/nologin breaker \
    && groupadd --gid 10003 spool

# Data directory (database), owned before the named volume mounts.
RUN mkdir -p /var/lib/breaker/training \
    && chown breaker:breaker /var/lib/breaker/training

# Spool mount points. Compose mounts the two named volumes here; the service writes job folders
# to `in` and reads results from `out`. Mode 2770 with group 10003: the service reaches them
# through its group_add entry, and nobody else on the image has access.
RUN mkdir -p /var/lib/breaker/spool/in /var/lib/breaker/spool/out \
    && chown breaker:10003 /var/lib/breaker/spool/in /var/lib/breaker/spool/out \
    && chmod 2770 /var/lib/breaker/spool/in /var/lib/breaker/spool/out

# Only the Gradle installDist tree of the service reaches /opt/breaker/training. The launcher
# is made executable here, so the image does not depend on the build host keeping file modes
# (a context on a network share may not).
COPY server/modules/training/build/install/training/ /opt/breaker/training/
RUN chmod 0755 /opt/breaker/training/bin/training

# The one native library, from the native stage. Nothing else from that stage reaches the image.
COPY --from=native --chown=root:root /stage/native/libsqlitejdbc.so /opt/breaker/training/native/libsqlitejdbc.so
RUN chmod 0755 /opt/breaker/training/native \
    && chmod 0644 /opt/breaker/training/native/libsqlitejdbc.so \
    && chown -R root:root /opt/breaker/training/native

ENV HOME=/var/lib/breaker/training

# USER after every root-requiring instruction.
USER breaker
# Exec form: PID 1 is the installDist launcher, which execs the JVM.
ENTRYPOINT ["/opt/breaker/training/bin/training"]
