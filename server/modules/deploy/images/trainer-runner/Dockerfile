# trainer runner recipe: the trainer and its supervisor, with no service code and no JRE.
#
# Build context is the repository root:
#   docker build -f server/modules/deploy/images/trainer-runner/Dockerfile .
#
# Base: the official Python image pinned by digest (the same digest the training image used
# for the trainer; the wheels are built for CPython 3.14, server/modules/training/trainer/requirements.txt).
#
# The runner never holds the service's data or key. It reads job folders from the input spool
# (mounted read-only) and writes results to the output spool. The supervisor is PID 1 of the
# container (exec-form ENTRYPOINT, no shell), so it can end every process of a job.
#
# The build needs the network once: pip fetches the pinned wheels (hashes required, no
# dependency resolution), and fetch_assets.py fetches the base model and the icefall recipe
# files, each checked by its size and SHA-256 pin in trainer/pins.toml. Any mismatch fails
# the build.
#
# No EXPOSE line: the runner listens on nothing.

FROM python:3.14-slim-trixie@sha256:f57c4c23b985d95deea5bc5249e2f9c8a512b4cc9d5d3fd31900cbd2f5f0a604

# Fixed accounts. Group 10003 is the spool group: the supervisor (root, compose user 0:10003)
# and the service (compose group_add entry) reach both spool volumes through it. Group and user
# 10004 are the trainer, which the supervisor starts as 10004:10004 with no spool access.
RUN groupadd --gid 10003 spool \
    && groupadd --gid 10004 trainer \
    && useradd --uid 10004 --gid 10004 --no-create-home --shell /usr/sbin/nologin trainer

# Spool mount points. A named volume takes the owner and mode of the image directory it first
# mounts over, so they are set here: both are root:spool with mode 2770. The supervisor writes
# results to `out` as root; the trainer (uid 10004) is not in group 10003 and reaches neither spool.
RUN mkdir -p /spool/in /spool/out \
    && chown root:spool /spool/in \
    && chmod 2770 /spool/in \
    && chown root:spool /spool/out \
    && chmod 2770 /spool/out

# The trainer: code, pins and requirements. Root-owned and read-only to the trainer user,
# so a job can never change the trainer, its pins or its model.
COPY server/modules/training/trainer/ /opt/breaker/trainer/
RUN chmod 0755 /opt/breaker/trainer/breaker-trainer \
    && python3 -m venv /opt/breaker/trainer-venv \
    && /opt/breaker/trainer-venv/bin/pip install --no-cache-dir --disable-pip-version-check \
        --require-hashes --no-deps -r /opt/breaker/trainer/requirements.txt \
    && python3 -I /opt/breaker/trainer/fetch_assets.py \
        /opt/breaker/trainer-assets/recipe /opt/breaker/trainer-assets/base \
    && chmod -R a+rX,go-w /opt/breaker/trainer /opt/breaker/trainer-venv /opt/breaker/trainer-assets

# The supervisor. Same rule: read-only to the trainer user.
COPY server/modules/training/runner/runner.py /opt/breaker/runner/runner.py
RUN chmod -R a+rX,go-w /opt/breaker/runner

# The trainer's settings and the spool paths. HOME points at the runner's tmpfs /tmp, because
# the runner's root filesystem is read-only; the trainer receives only the variables listed in
# the runner (PATH, HOME, LANG, LC_ALL, TZ, TMPDIR and BREAKER_TRAINER_*).
ENV BREAKER_RUNNER_TRAINER=/opt/breaker/trainer/breaker-trainer \
    BREAKER_RUNNER_IN=/spool/in \
    BREAKER_RUNNER_OUT=/spool/out \
    BREAKER_TRAINER_PYTHON=/opt/breaker/trainer-venv/bin/python \
    BREAKER_TRAINER_BASE_DIR=/opt/breaker/trainer-assets/base \
    BREAKER_TRAINER_RECIPE_DIR=/opt/breaker/trainer-assets/recipe \
    HOME=/tmp

# No USER line: the supervisor runs as root with three capabilities (SETUID, SETGID, KILL), and
# the compose file sets its user and group (0:10003). It starts the trainer as uid 10004.
# Exec form: PID 1 is the supervisor itself, with no shell in between.
ENTRYPOINT ["/opt/breaker/trainer-venv/bin/python", "-I", "/opt/breaker/runner/runner.py"]
