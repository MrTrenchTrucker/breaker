# training image recipe (ADR-057, proposed): the Kotlin service plus the Python trainer.
#
# Build context is the repository root. The host builds the service's distribution first;
# nothing is compiled inside the image:
#   ./gradlew :server:modules:training:installDist
#   docker build -f server/modules/deploy/images/training/Dockerfile .
#
# Bases, both official images pinned by digest (read 2026-12-06 from
# registry-1.docker.io, the multi-arch index digest of each tag):
# - python:3.14-slim-trixie: the trainer's wheels are built for CPython 3.14
#   (server/modules/training/trainer/requirements.txt);
# - eclipse-temurin:25-jre, from which only the JRE folder is copied: the service targets
#   Java 25 (server/modules/training/build.gradle.kts). No official image carries both.
#
# The build needs the network once: pip fetches the pinned wheels (hashes required, no
# dependency resolution), and fetch_assets.py fetches the base model and the icefall recipe
# files, each checked by its size and SHA-256 pin in trainer/pins.toml. Any mismatch fails
# the build. The image then holds every file the trainer loads, so a server needs no
# download and no mounted model, and the trainer checks each file again before every run.
#
# No EXPOSE line: the port comes from BREAKER_TRAINING_PORT and the compose overlay.

FROM eclipse-temurin:25-jre@sha256:9d77fb5aea608a432ba5d27f56955e785b8f7f2f646672f702d1c662d4de556c AS jre

FROM python:3.14-slim-trixie@sha256:f57c4c23b985d95deea5bc5249e2f9c8a512b4cc9d5d3fd31900cbd2f5f0a604

# curl is for the compose health check; installed and cleaned in one layer.
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

# Fixed non-root account (uid/gid 10001, the same as the other Breaker images).
RUN groupadd --gid 10001 breaker \
    && useradd --uid 10001 --gid breaker --no-create-home --shell /usr/sbin/nologin breaker

COPY --from=jre /opt/java/openjdk /opt/java/openjdk
ENV JAVA_HOME=/opt/java/openjdk \
    PATH=/opt/java/openjdk/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin

# The trainer: code, pins and requirements. Root-owned and read-only to the service user,
# so a job can never change the trainer, its pins or its model.
COPY server/modules/training/trainer/ /opt/breaker/trainer/
RUN chmod 0755 /opt/breaker/trainer/breaker-trainer \
    && python3 -m venv /opt/breaker/trainer-venv \
    && /opt/breaker/trainer-venv/bin/pip install --no-cache-dir --disable-pip-version-check \
        --require-hashes --no-deps -r /opt/breaker/trainer/requirements.txt \
    && python3 -I /opt/breaker/trainer/fetch_assets.py \
        /opt/breaker/trainer-assets/recipe /opt/breaker/trainer-assets/base \
    && chmod -R a+rX,go-w /opt/breaker/trainer /opt/breaker/trainer-venv /opt/breaker/trainer-assets

# Data directory (database and job folders), owned before the named volume mounts.
RUN mkdir -p /var/lib/breaker/training \
    && chown breaker:breaker /var/lib/breaker/training

# Only the Gradle installDist tree of the service reaches /opt/breaker/training. The launcher
# is made executable here, so the image does not depend on the build host keeping file modes
# (a context on a network share may not).
COPY server/modules/training/build/install/training/ /opt/breaker/training/
RUN chmod 0755 /opt/breaker/training/bin/training

# The trainer's settings. The service passes only BREAKER_TRAINER_* (and a few basics) to
# the trainer, never its own settings or the service key.
ENV BREAKER_TRAINING_TRAINER=/opt/breaker/trainer/breaker-trainer \
    BREAKER_TRAINER_PYTHON=/opt/breaker/trainer-venv/bin/python \
    BREAKER_TRAINER_BASE_DIR=/opt/breaker/trainer-assets/base \
    BREAKER_TRAINER_RECIPE_DIR=/opt/breaker/trainer-assets/recipe \
    HOME=/var/lib/breaker/training

# USER after every root-requiring instruction.
USER breaker
# Exec form: PID 1 is the installDist launcher, which execs the JVM.
ENTRYPOINT ["/opt/breaker/training/bin/training"]
