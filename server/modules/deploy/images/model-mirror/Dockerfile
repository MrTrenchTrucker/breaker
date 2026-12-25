# model-mirror image recipe.
#
# Build context is the repository root. The host builds the distribution first
# and the image carries the result; nothing is compiled inside the image:
#   ./gradlew :server:modules:model-mirror:installDist
#   docker build -f server/modules/deploy/images/model-mirror/Dockerfile .
#
# Base: the same pinned eclipse-temurin:25-jre digest as sync-api. A JRE, not a
# JDK, because the job runs and never compiles; 25 is the Java version the
# module targets (server/modules/model-mirror/build.gradle.kts).
#
# No EXPOSE line and no curl: nothing connects to this container, so it has no
# port and no health check.

FROM eclipse-temurin:25-jre@sha256:daac5882d913911e9e6a8636545b89fa774963a97a2f18f57825d288246ff15a

# Fixed non-root account, the uid that owns the volume with the model copies.
RUN groupadd --gid 10001 breaker \
    && useradd --uid 10001 --gid breaker --no-create-home --shell /usr/sbin/nologin breaker

# The mount point, owned before the named volume mounts: Docker copies an image
# directory's ownership into an empty named volume on first mount. Without this
# the volume would belong to root and the job could not write one byte.
RUN mkdir -p /var/lib/breaker/models \
    && chown 10001:10001 /var/lib/breaker/models

# Only the Gradle installDist tree (bin/ and lib/) reaches the image; the
# sibling Dockerfile.dockerignore denies everything else.
COPY server/modules/model-mirror/build/install/model-mirror/ /opt/breaker/model-mirror/

RUN chown -R breaker:breaker /opt/breaker/model-mirror

# USER after every root-requiring instruction, so nothing after it runs as root.
USER breaker
# Exec form: PID 1 is the installDist launcher, which execs the JVM, so SIGTERM
# lands on the job instead of a shell.
ENTRYPOINT ["/opt/breaker/model-mirror/bin/model-mirror"]
