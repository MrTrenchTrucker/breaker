"""Pins for the deploy compose file and its env example.

Every test READS the files; nothing is built or run. The compose file is parsed
with tools/yaml_subset.py, so it stays inside that reader's subset: whole-line
comments only, no document marker, no multi-line scalars, no anchors. Each guard
below has a control test that mutates the REAL file with one edit, checks the
text really changed, and requires the guard's own message. The guards cover:
the fixed project name, exactly the seven services, the build blocks and image
lines, the restart policy, the profile gate (training and trainer-runner behind
their profiles, the other five never), the required-variable form, one
fixed-subnet network with one fixed address per service but trainer-runner and
model-mirror, which have none, every host variable equal to its own address
variable and never a wildcard, ONE published port (the proxy's, starting with
the bind variable; ADR-055), the proxy's upstreams (each service's own public
address and port, never the sync-api internal port), sync-api trusting the
proxy's address for X-Forwarded-For, the secret-name form, the forbidden keys,
the hardening keys, the health checks, the named data volumes, the single
read-only service-key bind mount, and the env example names and placeholders.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_compose.py'
"""
import os
import re
import sys
import unittest

ROOT = os.path.normpath(os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    '..', '..', '..', '..',
))
TOOLS = os.path.join(ROOT, 'tools')
if TOOLS not in sys.path:
    sys.path.insert(0, TOOLS)

import yaml_subset  # noqa: E402

COMPOSE_REL = 'server/modules/deploy/docker-compose.yml'
ENV_EXAMPLE_REL = 'server/modules/deploy/.env.example'

# spec: the trainer runner joins the fixed service set (ruling, round 2); it sits in the training profile only
# spec: changed: the proxy joins the set (ADR-055); training stays in this file behind its profile (one definition, one switch)
SERVICES = ('sync-api', 'whisper-server', 'web-fe', 'proxy', 'training', 'trainer-runner', 'model-mirror')
DEFAULT_SERVICES = ('sync-api', 'whisper-server', 'web-fe', 'proxy', 'model-mirror')
# spec: the trainer runner's own pins (ruling, round 2): the one defaulted variable and its key, and the spool mounts
RUNNER = 'trainer-runner'
# spec: the default is the measured worst-case peak x1.5, rounded up to the next 100 MiB: 1600m
MEM_LIMIT_VALUE = '${TRAINER_RUNNER_MEM_LIMIT:-1600m}'
# spec: memswap_limit carries the same defaulted expression as mem_limit, at its own key (memory plus swap equal to memory)
RUNNER_DEFAULTED_KEYS = ('mem_limit', 'memswap_limit')
TRAINING_SPOOL_MOUNTS = ['breaker_trainer_in:/var/lib/breaker/spool/in',
                         'breaker_trainer_out:/var/lib/breaker/spool/out']
# spec: training also mounts its own data volume at its database path (training service moved to its own profile)
TRAINING_MOUNTS = TRAINING_SPOOL_MOUNTS + ['breaker_training_data:/var/lib/breaker/training',
                                          '${BREAKER_SYNC_API_SERVICE_KEY_HOST:?BREAKER_SYNC_API_SERVICE_KEY_HOST is required}'
                                          ':/run/breaker/keys/sync-api-service-key:ro']
RUNNER_SPOOL_MOUNTS = ['breaker_trainer_in:/spool/in:ro', 'breaker_trainer_out:/spool/out']
JVM_SERVICES = ('sync-api', 'whisper-server')
NETWORK_NAME = 'breaker'
PROJECT_NAME = 'breaker'

ADDRESS_VAR = {
    'sync-api': 'BREAKER_SYNC_API_ADDRESS',
    'whisper-server': 'BREAKER_WHISPER_ADDRESS',
    'web-fe': 'BREAKER_WEB_FE_ADDRESS',
    'proxy': 'BREAKER_PROXY_ADDRESS',
    'training': 'BREAKER_TRAINING_ADDRESS',
}
HOST_VAR = {
    'sync-api': 'BREAKER_SYNC_API_HOST',
    'whisper-server': 'BREAKER_WHISPER_HOST',
}
PORT_VAR = {
    'sync-api': 'BREAKER_SYNC_API_PORT',
    'whisper-server': 'BREAKER_WHISPER_PORT',
    'web-fe': 'BREAKER_WEB_FE_PORT',
    'proxy': 'BREAKER_PROXY_PORT',
    'training': 'BREAKER_TRAINING_PORT',
}
# The proxy's upstream for each service it forwards to: that service's own
# address and PUBLIC port variable (ADR-055). The sync-api internal port carries
# the service-key token check and is never an upstream.
PROXY_UPSTREAM_VAR = {
    'BREAKER_PROXY_SYNC_API_UPSTREAM': 'sync-api',
    'BREAKER_PROXY_WHISPER_UPSTREAM': 'whisper-server',
    'BREAKER_PROXY_WEB_FE_UPSTREAM': 'web-fe',
    # spec: changed: the training route's upstream is training's own address and port (one variable source)
    'BREAKER_PROXY_TRAINING_UPSTREAM': 'training',
}
# spec: changed: the proxy reads the stack's one training switch; its default fails safe to off. This is the
# second defaulted variable the compose file admits (the first is the runner's mem_limit), at this one key only.
PROXY_TRAINING_SWITCH_VAR = 'BREAKER_PROXY_TRAINING'
PROXY_TRAINING_SWITCH_VALUE = '${BREAKER_TRAINING:-off}'
PROXIED_SERVICES = ('sync-api', 'whisper-server', 'web-fe')
TRUSTED_PROXIES_VAR = 'BREAKER_TRUSTED_PROXIES'
DB_VAR = {
    'sync-api': 'BREAKER_SYNC_API_DB',
    'whisper-server': 'BREAKER_WHISPER_DB',
}
DATA_DIR = {
    'sync-api': '/var/lib/breaker/sync-api',
    'whisper-server': '/var/lib/breaker/whisper-server',
}
VOLUME_NAME = {
    'sync-api': 'breaker_sync_api_data',
    'whisper-server': 'breaker_whisper_data',
}
IMAGE_TAG_VAR = 'BREAKER_IMAGE_TAG'
BIND_ADDR_VAR = 'BREAKER_BIND_ADDR'
SUBNET_VAR = 'BREAKER_NETWORK_SUBNET'
KEY_FILE_VAR = 'BREAKER_SYNC_API_SERVICE_KEY_FILE'
KEY_FILE_PATH = '/run/breaker/keys/sync-api-service-key'
KEY_HOST_VAR = 'BREAKER_SYNC_API_SERVICE_KEY_HOST'
# spec: changed: training reads the same key file, read-only, at the same path (one definition, its wiring folded in)
TRAINING_KEY_FILE_VAR = 'BREAKER_TRAINING_SYNC_API_SERVICE_KEY_FILE'
KEY_MOUNT_SERVICES = ('sync-api', 'training')
# whisper-server's optional settings: written bare (a null value), so compose
# passes each one only when the env file sets it.
WHISPER_OPTIONAL_VARS = (
    'BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN',
    'BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN',
    'BREAKER_WHISPER_RESULT_TTL_S',
    'BREAKER_WHISPER_WORD_TIMESTAMPS',
    'BREAKER_WHISPER_WORKERS',
    'BREAKER_WHISPER_MAX_BODY_BYTES',
    'BREAKER_WHISPER_MAX_QUEUED_JOBS',
    'BREAKER_WHISPER_MAX_QUEUED_JOBS_PER_ACCOUNT',
    'BREAKER_WHISPER_FORWARD_TIMEOUT_S',
    'BREAKER_WHISPER_FORWARDER_MODEL',
)

SECRET_NAME_RE = re.compile(r'(?i)(KEY|TOKEN|PASSWORD|SECRET)')
INTERPOLATED_RE = re.compile(r'\$\{([A-Z][A-Z0-9_]*)(:[^}]*)?\}')
IPV4_RE = re.compile(r'\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b')
WILDCARD_RE = re.compile(r'(?i)(?:^|[^\w.])(?:0\.0\.0\.0|::(?:1)?|\[::(?:1)?\]|\*)(?:[^\w.]|$)')


def required(name):
    """The one accepted required-variable spelling: ${NAME:?message}."""
    return '${%s:?%s is required}' % (name, name)


# -- file helpers (no guards) -------------------------------------------------

def read_text(rel):
    with open(os.path.join(ROOT, rel), encoding='utf-8') as handle:
        return handle.read()


def load_compose():
    return yaml_subset.load(os.path.join(ROOT, COMPOSE_REL))


def parse_compose_text(text):
    return yaml_subset.loads(text, COMPOSE_REL)


def env_example_values(text):
    values = {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith('#') or '=' not in line:
            continue
        name, value = line.split('=')
        values[name.strip()] = value.strip()
    return values


def walk_strings(node):
    if isinstance(node, str):
        yield node
    elif isinstance(node, dict):
        for key, value in node.items():
            yield str(key)
            for item in walk_strings(value):
                yield item
    elif isinstance(node, list):
        for item in node:
            for text in walk_strings(item):
                yield text


def is_wildcard(value):
    return bool(value) and bool(WILDCARD_RE.search(value))


def _spec(doc, service):
    """A service mapping, or an empty one: a guard must report a problem, never
    raise, when a control has renamed or dropped the service."""
    services = doc.get('services') or {}
    spec = services.get(service)
    return spec if isinstance(spec, dict) else {}


def split_volume(entry):
    """Split a volume entry on ':' while ignoring colons inside ${...}."""
    masked = re.sub(r'\$\{[^}]*\}',
                    lambda match: match.group(0).replace(':', '\x00'), entry)
    return [part.replace('\x00', ':') for part in masked.split(':')]


# -- guards: each returns its own message, or None ----------------------------

def _services_problem(doc):
    """G1: exactly the seven services, no more and no fewer."""
    # spec: four services became five with the trainer runner (ruling, round 2); five became six with the proxy (ADR-055); six became seven with the model mirror (ADR-068)
    if set(doc.get('services') or {}) != set(SERVICES):
        return ("the compose file must hold exactly the seven services: %s"
                % ', '.join(SERVICES))
    return None


def _project_name_problem(doc):
    """G2: the fixed compose v2 project name, and no obsolete version key."""
    if doc.get('name') != PROJECT_NAME:
        return ("the top-level name must be '%s' (a fixed project name keeps the "
                "volume and container names across releases)" % PROJECT_NAME)
    if 'version' in doc:
        return "a top-level version key is obsolete in compose v2"
    return None


def _build_problem(doc):
    """G3: the five default services build from the repo root; training and the runner do not."""
    for service in DEFAULT_SERVICES:
        build = _spec(doc, service).get('build')
        if not isinstance(build, dict):
            return ("%s: a default service must carry a build block" % service)
        if build.get('context') != '../../..':
            return ("%s: the build context must be '../../..' (the repository root "
                    "of the checkout)" % service)
        expected = 'server/modules/deploy/images/%s/Dockerfile' % service
        if build.get('dockerfile') != expected:
            return "%s: the build dockerfile must be %s" % (service, expected)
    if 'build' in _spec(doc, 'training'):
        return "training: the profile service must not carry a build block"
    return None


def _image_problem(doc):
    """G4: every service pins breaker/<service> with the required tag variable."""
    for service in SERVICES:
        image = _spec(doc, service).get('image')
        if not image:
            return "%s: no image line" % service
        expected = 'breaker/%s:%s' % (service, required(IMAGE_TAG_VAR))
        if image != expected:
            return "%s: the image must be %s" % (service, expected)
    return None


def _latest_problem(doc):
    """G5: no image tag is the moving tag latest."""
    for service in SERVICES:
        image = _spec(doc, service).get('image')
        if isinstance(image, str) and 'latest' in image:
            return "%s: the image tag must never be latest (rollback is the "\
                   "previous release tag)" % service
    return None


def _restart_problem(doc):
    """G6: every service restarts unless stopped."""
    for service in SERVICES:
        if _spec(doc, service).get('restart') != 'unless-stopped':
            return ("%s: restart must be unless-stopped (a dead worker ends the "
                    "process with exit 0, so on-failure would never restart it)"
                    % service)
    return None


def _profiles_problem(doc):
    """G7: training and the runner are gated behind their profiles; the default five are not."""
    # spec: training service moved to profile training-service (neither a plain up nor --profile training selects it)
    if _spec(doc, 'training').get('profiles') != ['training-service']:
        return "training: profiles must be [training-service]"
    # spec: the trainer runner is gated behind the training profile too (ruling, round 2)
    if _spec(doc, RUNNER).get('profiles') != ['training']:
        return "trainer-runner: profiles must be [training]"
    for service in DEFAULT_SERVICES:
        if 'profiles' in _spec(doc, service):
            return "%s: a default service must not carry profiles" % service
    return None


def _without_admitted_defaults(doc):
    """A copy without the two admitted defaults (the runner's mem limits, the proxy's training switch),
    each of which is checked on its own."""
    doc = _without_runner_mem_limit(doc)
    services = doc.get('services') or {}
    proxy = services.get('proxy')
    if not isinstance(proxy, dict) or not isinstance(proxy.get('environment'), dict):
        return doc
    env = dict((key, value) for key, value in proxy['environment'].items()
               if key != PROXY_TRAINING_SWITCH_VAR)
    return dict(doc, services=dict(services, proxy=dict(proxy, environment=env)))


def _without_runner_mem_limit(doc):
    """A copy of the document without the runner's mem_limit, which is checked on its own."""
    services = doc.get('services') or {}
    runner = services.get(RUNNER)
    if not isinstance(runner, dict) or 'mem_limit' not in runner:
        return doc
    trimmed = dict((key, value) for key, value in runner.items() if key not in RUNNER_DEFAULTED_KEYS)
    return dict(doc, services=dict(services, **{RUNNER: trimmed}))


def _required_variable_problem(doc):
    """G8: every interpolated variable uses the required ${NAME:?message} form."""
    # spec: the one defaulted variable admitted is the runner's mem_limit, at that key only (ruling, round 2)
    runner = _spec(doc, RUNNER)
    if 'mem_limit' in runner and runner.get('mem_limit') != MEM_LIMIT_VALUE:
        return ("trainer-runner: mem_limit must be exactly %s (the one defaulted "
                "variable the compose file admits)" % MEM_LIMIT_VALUE)
    # spec: memswap_limit admits the same defaulted variable, at its own key only (memory plus swap equal to memory)
    if 'memswap_limit' in runner and runner.get('memswap_limit') != MEM_LIMIT_VALUE:
        return ("trainer-runner: memswap_limit must be exactly %s (the same defaulted "
                "variable as mem_limit)" % MEM_LIMIT_VALUE)
    # spec: changed: the proxy's training switch is the second admitted default, at its one key only
    proxy_env = _spec(doc, 'proxy').get('environment') or {}
    if (PROXY_TRAINING_SWITCH_VAR in proxy_env
            and proxy_env[PROXY_TRAINING_SWITCH_VAR] != PROXY_TRAINING_SWITCH_VALUE):
        return ("proxy: %s must be exactly %s (the second defaulted variable the compose "
                "file admits)" % (PROXY_TRAINING_SWITCH_VAR, PROXY_TRAINING_SWITCH_VALUE))
    for text in walk_strings(_without_admitted_defaults(doc)):
        for match in INTERPOLATED_RE.finditer(text):
            tail = match.group(2)
            if tail is None or not tail.startswith(':?'):
                return ("every interpolated variable must use the required form "
                        "${NAME:?message} with no default (got %s)" % match.group(0))
    return None


def _network_problem(doc):
    """G9: one network, a fixed subnet variable, a fixed address variable each."""
    nets = doc.get('networks')
    if not isinstance(nets, dict) or set(nets) != {NETWORK_NAME}:
        return "exactly one network named '%s' is required" % NETWORK_NAME
    config = (nets[NETWORK_NAME].get('ipam') or {}).get('config')
    if not isinstance(config, list) or not config:
        return "the '%s' network must carry an ipam config with a subnet" % NETWORK_NAME
    if config[0].get('subnet') != required(SUBNET_VAR):
        return ("the subnet must be the required variable %s" % required(SUBNET_VAR))
    seen = []
    # spec: the trainer runner has no network (network_mode none), so it names no networks and gets no address (ruling, round 2)
    if 'networks' in _spec(doc, RUNNER):
        return "trainer-runner: the service must not name any network (network_mode none)"
    # spec: nothing connects to the model mirror, so it has no address; test_model_mirror_compose.py pins its network
    addressed = [service for service in SERVICES if service not in (RUNNER, 'model-mirror')]
    for service in addressed:
        snets = _spec(doc, service).get('networks')
        if not isinstance(snets, dict) or set(snets) != {NETWORK_NAME}:
            return ("%s: the service must sit on the '%s' network only"
                    % (service, NETWORK_NAME))
        seen.append(snets[NETWORK_NAME].get('ipv4_address'))
    if len(set(seen)) != len(seen):
        return "each service needs its own address variable"
    for service, address in zip(addressed, seen):
        if address != required(ADDRESS_VAR[service]):
            return ("%s: ipv4_address must be the required variable %s"
                    % (service, required(ADDRESS_VAR[service])))
    return None


def _host_problem(doc):
    """G10: every host variable is its own address variable, never a wildcard.
    Only the two JVM services carry a host variable; the web-fe image listens on
    the port alone (its nginx template has no host), so it has none to pin."""
    for service in JVM_SERVICES:
        env = _spec(doc, service).get('environment') or {}
        host = env.get(HOST_VAR[service])
        if is_wildcard(host):
            return "%s: %s must never be a wildcard address" % (service, HOST_VAR[service])
        if host != required(ADDRESS_VAR[service]):
            return ("%s: %s must be the required address variable %s"
                    % (service, HOST_VAR[service], required(ADDRESS_VAR[service])))
    env = _spec(doc, 'sync-api').get('environment') or {}
    if env.get('BREAKER_SYNC_API_INTERNAL_HOST') != required(ADDRESS_VAR['sync-api']):
        return ("sync-api: BREAKER_SYNC_API_INTERNAL_HOST must be its own stack "
                "address variable %s" % required(ADDRESS_VAR['sync-api']))
    return None


def _ports_problem(doc):
    """G11: exactly one port is published, the proxy's: one entry that starts
    with the bind variable and maps the proxy port variable to itself (ADR-055).
    The services behind the proxy publish nothing; the phone has one address."""
    # spec: changed: training and the trainer runner publish nothing either (ruling, round 2; one definition, one switch)
    if _spec(doc, 'training').get('ports'):
        return "training: no ports are published"
    if 'ports' in _spec(doc, RUNNER):
        return "trainer-runner: no ports are published"
    for service in PROXIED_SERVICES:
        if _spec(doc, service).get('ports'):
            return ("%s: publishes no port (only the proxy publishes one; the "
                    "service is reached through it)" % service)
    ports = _spec(doc, 'proxy').get('ports')
    if not isinstance(ports, list) or len(ports) != 1:
        return "proxy: the proxy must publish exactly one port"
    entry = ports[0]
    expected = '%s:%s:%s' % (required(BIND_ADDR_VAR), required(PORT_VAR['proxy']),
                             required(PORT_VAR['proxy']))
    if not isinstance(entry, str):
        return "proxy: a published port must be a string"
    if entry.startswith('0.0.0.0:'):
        return "proxy: a published port must never bind 0.0.0.0"
    if entry.startswith(':'):
        return "proxy: a published port must never have an empty bind address"
    if entry != expected:
        return "proxy: the published port must be %s" % expected
    return None


def _proxy_upstream_problem(doc):
    """G21: the proxy forwards to each service's own address and PUBLIC port,
    never to the sync-api internal port (the token check), listens on its own
    port variable, and starts after the three services."""
    env = _spec(doc, 'proxy').get('environment')
    if not isinstance(env, dict):
        return "proxy: an environment mapping is required"
    expected = {PORT_VAR['proxy']: required(PORT_VAR['proxy'])}
    for name, service in PROXY_UPSTREAM_VAR.items():
        expected[name] = '%s:%s' % (required(ADDRESS_VAR[service]),
                                    required(PORT_VAR[service]))
    expected[PROXY_TRAINING_SWITCH_VAR] = PROXY_TRAINING_SWITCH_VALUE
    for name, value in sorted(env.items()):
        if isinstance(value, str) and 'INTERNAL' in value:
            return ("proxy: %s must never name the sync-api internal port (the "
                    "token check is never forwarded)" % name)
    if env != expected:
        return ("proxy: the environment must be exactly %s"
                % ', '.join('%s=%s' % item for item in sorted(expected.items())))
    if sorted(_spec(doc, 'proxy').get('depends_on') or []) != sorted(PROXIED_SERVICES):
        return "proxy: depends_on must list %s" % ', '.join(PROXIED_SERVICES)
    return None


def _trusted_proxies_problem(doc):
    """G22: sync-api trusts the proxy's own address for X-Forwarded-For, so its
    rate limits key on each client, not on the proxy (ADR-041, ADR-055)."""
    env = _spec(doc, 'sync-api').get('environment') or {}
    if env.get(TRUSTED_PROXIES_VAR) != required(ADDRESS_VAR['proxy']):
        return ("sync-api: %s must be the proxy's address variable %s"
                % (TRUSTED_PROXIES_VAR, required(ADDRESS_VAR['proxy'])))
    return None


# sync-api's two bare names: "not given" has to reach it as missing.
SYNC_API_BARE_VARS = ('BREAKER_TRAINING', 'BREAKER_SYNC_API_TRAINING_DATA')


def _optional_settings_problem(doc):
    """G23: whisper-server's optional settings are listed with no value, so an
    unset one stays unset in the container and keeps its default. A value, even
    an empty default such as ${NAME:-}, would reach whisper-server as a present
    value, and it refuses a blank one. sync-api carries exactly the two names of
    SYNC_API_BARE_VARS bare. No other entry in any service is bare."""
    env = _spec(doc, 'whisper-server').get('environment') or {}
    for name in WHISPER_OPTIONAL_VARS:
        if name not in env:
            return "whisper-server: the optional setting %s must be listed" % name
        if env[name] is not None:
            return ("whisper-server: %s must be written bare, with no value (got %r); "
                    "compose then passes it only when the env file sets it"
                    % (name, env[name]))
    sync_env = _spec(doc, 'sync-api').get('environment') or {}
    for name in SYNC_API_BARE_VARS:
        if name not in sync_env or sync_env[name] is not None:
            return "sync-api: %s must be listed bare, with no value" % name
    bare = {'whisper-server': WHISPER_OPTIONAL_VARS, 'sync-api': SYNC_API_BARE_VARS}
    for service in SERVICES:
        for name, value in (_spec(doc, service).get('environment') or {}).items():
            if value is None and name not in bare.get(service, ()):
                return ("%s: %s has no value; only the named optional settings "
                        "are written bare" % (service, name))
    return None


def _git_tag_problem(doc):
    """G24: sync-api reports the release tag every image is built from."""
    env = _spec(doc, 'sync-api').get('environment') or {}
    if env.get('BREAKER_SYNC_API_GIT_TAG') != required('BREAKER_IMAGE_TAG'):
        return ("sync-api: BREAKER_SYNC_API_GIT_TAG must be the image tag %s"
                % required('BREAKER_IMAGE_TAG'))
    return None


def _secret_form_problem(doc):
    """G12: a secret-looking name enters a service only as ${NAME:?message}. The
    one exception is the name that locates the mounted key FILE, which holds an
    absolute container path (a location, not the key)."""
    for service in SERVICES:
        env = _spec(doc, service).get('environment') or {}
        for name, value in env.items():
            if not SECRET_NAME_RE.search(name):
                continue
            if value == required(name):
                continue
            if (name in (KEY_FILE_VAR, TRAINING_KEY_FILE_VAR) and isinstance(value, str)
                    and value.startswith('/')):
                continue
            return ("%s: %s must enter the service as %s (the one exception is %s, "
                    "which names the mounted key file and holds an absolute path)"
                    % (service, name, required(name), KEY_FILE_VAR))
    return None


def _forbidden_keys_problem(doc):
    """G13: no privileged, no network_mode except the literal none, no pid/ipc host
    sharing, no docker socket."""
    for service in SERVICES:
        spec = _spec(doc, service)
        if 'privileged' in spec:
            return "%s: the key 'privileged' is not allowed" % service
        # spec: network_mode is admitted only as the literal none, and the trainer runner must carry it (ruling, round 2)
        mode = spec.get('network_mode')
        if 'network_mode' in spec and mode != 'none':
            return "%s: network_mode is allowed only as the literal none" % service
        if service == RUNNER and mode != 'none':
            return "trainer-runner: network_mode must be the literal none"
        if 'pid' in spec or 'ipc' in spec:
            return "%s: pid/ipc host sharing is not allowed" % service
        for entry in spec.get('volumes') or []:
            if isinstance(entry, str) and '/var/run/docker.sock' in entry:
                return "%s: the docker socket must not be mounted" % service
    return None


def _hardening_problem(doc):
    """G14: every service drops the capabilities and refuses new ones."""
    for service in SERVICES:
        spec = _spec(doc, service)
        if spec.get('security_opt') != ['no-new-privileges:true']:
            return "%s: security_opt must be [no-new-privileges:true]" % service
        if spec.get('cap_drop') != ['ALL']:
            return "%s: cap_drop must be [ALL]" % service
    # spec: the trainer runner is pinned here too (ruling, round 2): it drops every capability, refuses
    # new privileges, has a read-only root, a /tmp tmpfs that is noexec, nosuid, nodev and sized, and a pids limit
    runner = _spec(doc, RUNNER)
    if runner.get('cap_drop') != ['ALL']:
        return "trainer-runner: cap_drop must be [ALL]"
    if runner.get('security_opt') != ['no-new-privileges:true']:
        return "trainer-runner: security_opt must be [no-new-privileges:true]"
    if runner.get('read_only') != 'true':
        return "trainer-runner: read_only must be true"
    tmpfs = runner.get('tmpfs')
    if not (isinstance(tmpfs, list) and len(tmpfs) == 1 and isinstance(tmpfs[0], str)
            and tmpfs[0].startswith('/tmp:')):
        return "trainer-runner: tmpfs must be the single entry /tmp:size=...,noexec,nosuid,nodev"
    flags = tmpfs[0][len('/tmp:'):].split(',')
    for flag in ('noexec', 'nosuid', 'nodev'):
        if flag not in flags:
            return "trainer-runner: the /tmp tmpfs must carry %s" % flag
    if not any(flag.startswith('size=') for flag in flags):
        return "trainer-runner: the /tmp tmpfs must carry a size"
    if 'pids_limit' not in runner:
        return "trainer-runner: pids_limit must be set"
    # spec: changed: the proxy, the one published port, has a read-only root, its run dir as a noexec, nosuid,
    # nodev, sized tmpfs owned by uid 10001, memory plus swap equal to memory, and a pids limit (proxy item 4)
    proxy = _spec(doc, 'proxy')
    if proxy.get('read_only') != 'true':
        return "proxy: read_only must be true"
    ptmpfs = proxy.get('tmpfs')
    if not (isinstance(ptmpfs, list) and len(ptmpfs) == 1 and isinstance(ptmpfs[0], str)
            and ptmpfs[0].startswith('/var/lib/nginx:')):
        return "proxy: tmpfs must be the single entry /var/lib/nginx:size=...,noexec,nosuid,nodev,uid=10001,gid=10001"
    pflags = ptmpfs[0][len('/var/lib/nginx:'):].split(',')
    for flag in ('noexec', 'nosuid', 'nodev', 'uid=10001', 'gid=10001'):
        if flag not in pflags:
            return "proxy: the /var/lib/nginx tmpfs must carry %s" % flag
    if not any(flag.startswith('size=') for flag in pflags):
        return "proxy: the /var/lib/nginx tmpfs must carry a size"
    if not proxy.get('mem_limit') or proxy.get('memswap_limit') != proxy.get('mem_limit'):
        return "proxy: mem_limit must be set and memswap_limit must equal it"
    if 'pids_limit' not in proxy:
        return "proxy: pids_limit must be set"
    for service in SERVICES:
        # spec: training carries its own read-only root (training service moved to its own profile); the rule holds for the rest
        # spec: the model mirror has a read-only root too, pinned in test_model_mirror_compose.py
        if service not in (RUNNER, 'training', 'proxy', 'model-mirror') and 'read_only' in _spec(doc, service):
            return "%s: read_only is not part of this slice" % service
    return None


def _healthcheck_problem(doc):
    """G15: the two JVM services and the proxy probe their own /health with curl;
    web-fe carries no health check (its image has no curl; the proxy's
    /health/web-fe reaches it)."""
    # spec: changed: training probes its own /health with curl too (curl is in its image; it writes nothing)
    for service in JVM_SERVICES + ('proxy', 'training'):
        spec = _spec(doc, service)
        check = spec.get('healthcheck')
        if not isinstance(check, dict):
            return "%s: the service must carry a healthcheck" % service
        test = check.get('test')
        if not isinstance(test, list) or 'curl' not in test or '-fsS' not in test:
            return "%s: the healthcheck must run curl -fsS" % service
        expected = 'http://%s:%s/health' % (required(ADDRESS_VAR[service]),
                                            required(PORT_VAR[service]))
        if expected not in test:
            return ("%s: the healthcheck must probe %s with its own address and "
                    "port variable" % (service, expected))
    for service in ('web-fe',):
        if 'healthcheck' in _spec(doc, service):
            return ("%s: no healthcheck (the image carries no curl)" % service)
    return None


RELEASES_SYNC_ENTRY = 'breaker_releases:/var/lib/breaker/releases:ro'
RELEASES_WEB_ENTRY = 'breaker_releases:/srv/breaker/releases:ro'


def _volumes_problem(doc):
    """G16: one named volume per data service at the path the image creates; the
    DB path sits inside it; web-fe carries only the release volume, read-only;
    sync-api also mounts the release volume read-only; training mounts the two spool volumes
    and its own data volume, the trainer runner mounts exactly the two spool volumes
    (ruling, round 2; training data volume: spec change, training service moved to its own profile),
    and the proxy carries no volume."""
    declared = set(doc.get('volumes') or {})
    for service in JVM_SERVICES:
        spec = _spec(doc, service)
        entries = spec.get('volumes') or []
        path = DATA_DIR[service]
        mounted = any(isinstance(entry, str) and split_volume(entry)[0] == VOLUME_NAME[service]
                      and split_volume(entry)[1] == path for entry in entries)
        if not mounted:
            return ("%s: the named volume %s must mount at %s"
                    % (service, VOLUME_NAME[service], path))
        if VOLUME_NAME[service] not in declared:
            return ("%s: the named volume %s must be declared at the top level"
                    % (service, VOLUME_NAME[service]))
        env = spec.get('environment') or {}
        db = env.get(DB_VAR[service])
        if not (isinstance(db, str) and db.startswith(path + '/')):
            return "%s: the DB path must sit inside %s" % (service, path)
    sync_entries = _spec(doc, 'sync-api').get('volumes') or []
    if sync_entries.count(RELEASES_SYNC_ENTRY) != 1:
        return ("sync-api: the release volume breaker_releases mounts once at "
                "/var/lib/breaker/releases, read-only")
    if _spec(doc, 'web-fe').get('volumes') != [RELEASES_WEB_ENTRY]:
        return ("web-fe: the only volume is breaker_releases at "
                "/srv/breaker/releases, read-only")
    # spec: training mounts exactly its two spool volumes and its data volume, and nothing else (training service moved to its own profile)
    if _spec(doc, 'training').get('volumes') != TRAINING_MOUNTS:
        return "training: the mounts must be exactly the two spool volumes, in and out, and the data volume"
    if _spec(doc, RUNNER).get('volumes') != RUNNER_SPOOL_MOUNTS:
        return "trainer-runner: the mounts must be exactly the two spool volumes, in read-only"
    if _spec(doc, 'proxy').get('volumes'):
        return "proxy: no volume is needed"
    return None


def _bind_mount_problem(doc):
    """G17: exactly one host bind mount, read-only, sourcing the required host
    variable and targeting the path the key-file variable names."""
    declared = set(doc.get('volumes') or {})
    binds = []
    for service in SERVICES:
        for entry in _spec(doc, service).get('volumes') or []:
            if not isinstance(entry, str):
                continue
            parts = split_volume(entry)
            if (len(parts) in (2, 3) and parts[0] in declared
                    and (len(parts) == 2 or parts[2] in ('ro', 'rw'))):
                continue
            binds.append((service, entry))
    if sorted(service for service, _ in binds) != sorted(KEY_MOUNT_SERVICES):
        return ("the only host bind mounts are the service key file, once each in "
                "sync-api and training; found %s"
                % (', '.join(service for service, _ in binds) or 'none'))
    file_var = {'sync-api': KEY_FILE_VAR, 'training': TRAINING_KEY_FILE_VAR}
    for service, entry in binds:
        parts = split_volume(entry)
        if len(parts) != 3 or parts[2] != 'ro':
            return "%s: the service key bind mount must be read-only (:ro)" % service
        if parts[0] != required(KEY_HOST_VAR):
            return ("%s: the bind mount source must be the required variable %s"
                    % (service, required(KEY_HOST_VAR)))
        env = _spec(doc, service).get('environment') or {}
        if parts[1] != env.get(file_var[service]):
            return ("%s: the bind mount target must be the path %s names"
                    % (service, file_var[service]))
    return None


def _env_example_problem(text, compose_text):
    """G18: the env example names both ways, holds no secret value and uses
    private-space addresses as stated placeholders."""
    values = env_example_values(text)
    referenced = set(match.group(1) for match in INTERPOLATED_RE.finditer(compose_text))
    for name in sorted(referenced):
        if name not in values:
            return ("the env example has no line for %s, which the compose file "
                    "interpolates" % name)
    for name in sorted(values):
        if name not in referenced:
            return ("the env example names %s, which the compose file never "
                    "interpolates" % name)
    for line in text.splitlines():
        stripped = line.strip()
        if stripped and not stripped.startswith('#') and ('<' in stripped or '>' in stripped):
            return "the env example must not carry <...> tokens: %s" % stripped
    for name in sorted(values):
        if SECRET_NAME_RE.search(name):
            value = values[name]
            if value and not value.startswith('${'):
                return ("the secret-looking name %s must hold an empty value or a "
                        "${VAR} reference" % name)
    for value in values.values():
        for address in IPV4_RE.findall(value):
            if not address.startswith('10.20.30.'):
                return ("the address %s is not a 10.20.30.x private-space "
                        "placeholder" % address)
    stated = [line for line in text.splitlines()
              if line.strip().startswith('#') and '10.20.30' in line
              and 'placeholder' in line.lower()]
    if not stated:
        return ("the env example must say in a comment that the 10.20.30.x "
                "addresses are placeholders")
    return None


def _key_comment_block(text):
    """The contiguous comment lines directly above the key host variable."""
    lines = text.splitlines()
    for index, line in enumerate(lines):
        if line.startswith(KEY_HOST_VAR):
            block = []
            for previous in reversed(lines[:index]):
                if previous.strip().startswith('#'):
                    block.append(previous)
                else:
                    break
            return '\n'.join(reversed(block))
    return ''


def _key_file_rules_problem(text):
    """G19: the env example states the service key file's runtime rules: the
    43-character alphabet, the owner-only mode, and that the file must exist
    before the stack comes up."""
    block = _key_comment_block(text)
    if '43' not in block or 'URL-safe alphabet' not in block:
        return ("the env example must state that the service key file is "
                "exactly 43 characters of the URL-safe alphabet")
    if '0600' not in block:
        return ("the env example must state that the service key file is "
                "owner-only (mode 0600)")
    if 'must exist before' not in block:
        return ("the env example must state that the service key file must "
                "exist before up")
    return None


def _key_mount_pointer_problem(text):
    """G20: the compose file carries a comment above the service key bind mount
    that points at the env example rules."""
    lines = text.splitlines()
    for index, line in enumerate(lines):
        if KEY_HOST_VAR in line and ':ro' in line:
            previous = lines[index - 1].strip() if index else ''
            if previous.startswith('#') and '.env.example' in previous:
                return None
            return ("the compose file must carry a comment above the service key "
                    "bind mount that points at the .env.example rules")
    return None


def _network_mode_text_problem(text):
    """spec: a network_mode line is the bare word none (ruling, round 2). The parsed value cannot
    tell a quoted none from a bare one, so the line itself is read."""
    for line in text.splitlines():
        stripped = line.strip()
        if stripped.startswith('network_mode:') and stripped != 'network_mode: none':
            return ("network_mode must be written as the bare word none, with no quotes "
                    "or other text: %s" % stripped)
    return None


TEXT_GUARDS = (
    _key_mount_pointer_problem,
    _network_mode_text_problem,
)


def compose_text_problems(text):
    problems = []
    for guard in TEXT_GUARDS:
        message = guard(text)
        if message:
            problems.append(message)
    return problems


COMPOSE_GUARDS = (
    _services_problem,
    _project_name_problem,
    _build_problem,
    _image_problem,
    _latest_problem,
    _restart_problem,
    _profiles_problem,
    _required_variable_problem,
    _network_problem,
    _host_problem,
    _ports_problem,
    _proxy_upstream_problem,
    _trusted_proxies_problem,
    _optional_settings_problem,
    _git_tag_problem,
    _secret_form_problem,
    _forbidden_keys_problem,
    _hardening_problem,
    _healthcheck_problem,
    _volumes_problem,
    _bind_mount_problem,
)


def compose_problems(doc):
    problems = []
    for guard in COMPOSE_GUARDS:
        message = guard(doc)
        if message:
            problems.append(message)
    return problems


def env_example_problems(text, compose_text):
    problems = []
    message = _env_example_problem(text, compose_text)
    if message:
        problems.append(message)
    message = _key_file_rules_problem(text)
    if message:
        problems.append(message)
    return problems


class ComposeFilePins(unittest.TestCase):

    def test_the_compose_file_parses_inside_the_yaml_subset(self):
        problems = compose_problems(load_compose())
        self.assertEqual([], problems, 'compose file: %r' % (problems,))

    def test_the_env_example_is_named_both_ways(self):
        problems = env_example_problems(read_text(ENV_EXAMPLE_REL), read_text(COMPOSE_REL))
        self.assertEqual([], problems, 'env example: %r' % (problems,))

    def test_the_compose_file_points_at_the_key_file_rules(self):
        problems = compose_text_problems(read_text(COMPOSE_REL))
        self.assertEqual([], problems, 'compose text: %r' % (problems,))

    def test_the_compose_file_is_ascii(self):
        with open(os.path.join(ROOT, COMPOSE_REL), 'rb') as handle:
            raw = handle.read()
        try:
            raw.decode('ascii')
        except UnicodeDecodeError:
            self.fail('the compose file is not ascii')
        with open(os.path.join(ROOT, ENV_EXAMPLE_REL), 'rb') as handle:
            raw = handle.read()
        try:
            raw.decode('ascii')
        except UnicodeDecodeError:
            self.fail('the env example is not ascii')

    def test_the_runner_memory_default_resolves_to_1600m(self):
        # spec: the default is the measured worst-case peak x1.5, rounded up
        # to the next 100 MiB: 1600m. The one defaulted variable is fixed by the pins; this sets its value.
        value = load_compose()['services'][RUNNER]['mem_limit']
        match = re.match(r'^\$\{TRAINER_RUNNER_MEM_LIMIT:-([^}]*)\}$', value)
        self.assertIsNotNone(match, value)
        self.assertEqual('1600m', match.group(1))  # spec: the measured default


class FiringControls(unittest.TestCase):
    """One control per guard branch: mutate the REAL file with one edit, require
    the guard's own message. assertNotEqual proves the edit changed the text."""

    def _mutate(self, rel, old, new):
        real = read_text(rel)
        sample = real.replace(old, new, 1)
        self.assertNotEqual(real, sample, 'the one edit must change ' + rel)
        return sample

    def _compose_problems(self, sample):
        problems = compose_problems(parse_compose_text(sample))
        self.assertTrue(problems, 'the mutated compose file must report a problem')
        return problems

    def _env_problems(self, sample):
        problems = env_example_problems(sample, read_text(COMPOSE_REL))
        self.assertTrue(problems, 'the mutated env example must report a problem')
        return problems

    # spec: changed: proxy item 4 pins, each dropped once
    def test_a_writable_proxy_root_fails_the_hardening_guard(self):
        sample = self._mutate(COMPOSE_REL, '    read_only: true\n    tmpfs:\n      - /var/lib/nginx:',
                              '    tmpfs:\n      - /var/lib/nginx:')
        self.assertIn(_hardening_problem(parse_compose_text(sample)), self._compose_problems(sample))
        self.assertEqual("proxy: read_only must be true", _hardening_problem(parse_compose_text(sample)))

    def test_a_proxy_tmpfs_without_noexec_fails_the_hardening_guard(self):
        sample = self._mutate(COMPOSE_REL, '/var/lib/nginx:size=64m,rw,nosuid,nodev,noexec,',
                              '/var/lib/nginx:size=64m,rw,nosuid,nodev,')
        self.assertEqual("proxy: the /var/lib/nginx tmpfs must carry noexec",
                         _hardening_problem(parse_compose_text(sample)))

    def test_a_proxy_memswap_above_memory_fails_the_hardening_guard(self):
        sample = self._mutate(COMPOSE_REL, '    memswap_limit: 256m\n', '    memswap_limit: 512m\n')
        self.assertEqual("proxy: mem_limit must be set and memswap_limit must equal it",
                         _hardening_problem(parse_compose_text(sample)))

    def test_a_proxy_without_a_pids_limit_fails_the_hardening_guard(self):
        sample = self._mutate(COMPOSE_REL, '    memswap_limit: 256m\n    pids_limit: 128\n',
                              '    memswap_limit: 256m\n')
        self.assertEqual("proxy: pids_limit must be set", _hardening_problem(parse_compose_text(sample)))

    def test_a_dropped_service_fails_the_services_guard(self):
        sample = self._mutate(COMPOSE_REL, '  proxy:\n', '  proxy2:\n')
        problems = self._compose_problems(sample)
        self.assertIn(_services_problem(parse_compose_text(sample)), problems)

    def test_a_renamed_project_fails_the_project_name_guard(self):
        sample = self._mutate(COMPOSE_REL, 'name: breaker', 'name: other')
        problems = self._compose_problems(sample)
        self.assertIn(_project_name_problem(parse_compose_text(sample)), problems)

    def test_a_version_key_fails_the_project_name_guard(self):
        sample = self._mutate(COMPOSE_REL, 'name: breaker\n', "name: breaker\nversion: '3.8'\n")
        problems = self._compose_problems(sample)
        self.assertIn(_project_name_problem(parse_compose_text(sample)), problems)

    def test_a_dropped_build_block_fails_the_build_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            '    build:\n      context: ../../..\n'
            '      dockerfile: server/modules/deploy/images/sync-api/Dockerfile\n', '')
        problems = self._compose_problems(sample)
        self.assertIn(_build_problem(parse_compose_text(sample)), problems)

    def test_a_wrong_context_fails_the_build_guard(self):
        sample = self._mutate(COMPOSE_REL, 'context: ../../..', 'context: .')
        problems = self._compose_problems(sample)
        self.assertIn(_build_problem(parse_compose_text(sample)), problems)

    def test_a_wrong_dockerfile_fails_the_build_guard(self):
        sample = self._mutate(
            COMPOSE_REL, 'dockerfile: server/modules/deploy/images/sync-api/Dockerfile',
            'dockerfile: server/modules/deploy/images/web-fe/Dockerfile')
        problems = self._compose_problems(sample)
        self.assertIn(_build_problem(parse_compose_text(sample)), problems)

    def test_a_dropped_image_fails_the_image_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            '    image: breaker/sync-api:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}\n', '')
        problems = self._compose_problems(sample)
        self.assertIn(_image_problem(parse_compose_text(sample)), problems)

    def test_a_wrong_image_name_fails_the_image_guard(self):
        sample = self._mutate(
            COMPOSE_REL, 'image: breaker/sync-api:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}',
            'image: breaker/other:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}')
        problems = self._compose_problems(sample)
        self.assertIn(_image_problem(parse_compose_text(sample)), problems)

    def test_a_latest_tag_fails_the_latest_guard(self):
        sample = self._mutate(
            COMPOSE_REL, 'image: breaker/sync-api:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}',
            'image: breaker/sync-api:latest')
        problems = self._compose_problems(sample)
        self.assertIn(_latest_problem(parse_compose_text(sample)), problems)

    def test_an_on_failure_restart_fails_the_restart_guard(self):
        sample = self._mutate(COMPOSE_REL, 'restart: unless-stopped', 'restart: on-failure')
        problems = self._compose_problems(sample)
        self.assertIn(_restart_problem(parse_compose_text(sample)), problems)

    def test_a_wrong_training_profile_fails_the_profiles_guard(self):
        # spec: training service moved to profile training-service
        sample = self._mutate(COMPOSE_REL, '    profiles:\n      - training-service',
                              '    profiles:\n      - other')
        problems = self._compose_problems(sample)
        self.assertIn(_profiles_problem(parse_compose_text(sample)), problems)

    def test_a_proxy_build_block_dropped_fails_the_build_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            '    build:\n      context: ../../..\n'
            '      dockerfile: server/modules/deploy/images/proxy/Dockerfile\n', '')
        problems = self._compose_problems(sample)
        self.assertIn(_build_problem(parse_compose_text(sample)), problems)

    def test_a_default_service_profile_fails_the_profiles_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '    restart: unless-stopped\n',
            '    restart: unless-stopped\n    profiles:\n      - training\n')
        problems = self._compose_problems(sample)
        self.assertIn(_profiles_problem(parse_compose_text(sample)), problems)

    def test_a_defaulted_variable_fails_the_required_variable_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}',
            '${BREAKER_IMAGE_TAG:-latest}')
        problems = self._compose_problems(sample)
        self.assertIn(_required_variable_problem(parse_compose_text(sample)), problems)

    def test_a_renamed_network_fails_the_network_guard(self):
        sample = self._mutate(COMPOSE_REL, 'networks:\n  breaker:', 'networks:\n  other:')
        problems = self._compose_problems(sample)
        self.assertIn(_network_problem(parse_compose_text(sample)), problems)

    def test_a_literal_subnet_fails_the_network_guard(self):
        sample = self._mutate(
            COMPOSE_REL, 'subnet: ${BREAKER_NETWORK_SUBNET:?BREAKER_NETWORK_SUBNET is required}',
            'subnet: 10.20.30.0/24')
        problems = self._compose_problems(sample)
        self.assertIn(_network_problem(parse_compose_text(sample)), problems)

    def test_a_dropped_ipam_config_fails_the_network_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            '    ipam:\n      config:\n'
            '        - subnet: ${BREAKER_NETWORK_SUBNET:?BREAKER_NETWORK_SUBNET is required}\n',
            '    ipam:\n      driver: default\n')
        problems = self._compose_problems(sample)
        self.assertIn(_network_problem(parse_compose_text(sample)), problems)

    def test_a_dropped_service_network_fails_the_network_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            "    networks:\n      breaker:\n"
            "        ipv4_address: ${BREAKER_SYNC_API_ADDRESS:?BREAKER_SYNC_API_ADDRESS is required}\n", '')
        problems = self._compose_problems(sample)
        self.assertIn(_network_problem(parse_compose_text(sample)), problems)

    def test_a_literal_address_fails_the_network_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            'ipv4_address: ${BREAKER_SYNC_API_ADDRESS:?BREAKER_SYNC_API_ADDRESS is required}',
            'ipv4_address: 10.20.30.11')
        problems = self._compose_problems(sample)
        self.assertIn(_network_problem(parse_compose_text(sample)), problems)

    def test_a_shared_address_variable_fails_the_network_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            'ipv4_address: ${BREAKER_WHISPER_ADDRESS:?BREAKER_WHISPER_ADDRESS is required}',
            'ipv4_address: ${BREAKER_SYNC_API_ADDRESS:?BREAKER_SYNC_API_ADDRESS is required}')
        problems = self._compose_problems(sample)
        self.assertIn(_network_problem(parse_compose_text(sample)), problems)

    def test_a_wildcard_host_fails_the_host_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            'BREAKER_SYNC_API_HOST: ${BREAKER_SYNC_API_ADDRESS:?BREAKER_SYNC_API_ADDRESS is required}',
            'BREAKER_SYNC_API_HOST: 0.0.0.0')
        problems = self._compose_problems(sample)
        self.assertIn(_host_problem(parse_compose_text(sample)), problems)

    def test_a_foreign_host_variable_fails_the_host_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            'BREAKER_WHISPER_HOST: ${BREAKER_WHISPER_ADDRESS:?BREAKER_WHISPER_ADDRESS is required}',
            'BREAKER_WHISPER_HOST: ${BREAKER_WEB_FE_ADDRESS:?BREAKER_WEB_FE_ADDRESS is required}')
        problems = self._compose_problems(sample)
        self.assertIn(_host_problem(parse_compose_text(sample)), problems)

    def test_a_wildcard_internal_host_fails_the_host_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            'BREAKER_SYNC_API_INTERNAL_HOST: ${BREAKER_SYNC_API_ADDRESS:?BREAKER_SYNC_API_ADDRESS is required}',
            'BREAKER_SYNC_API_INTERNAL_HOST: 0.0.0.0')
        problems = self._compose_problems(sample)
        self.assertIn(_host_problem(parse_compose_text(sample)), problems)

    PROXY_PORT_LINE = (
        '      - ${BREAKER_BIND_ADDR:?BREAKER_BIND_ADDR is required}:'
        '${BREAKER_PROXY_PORT:?BREAKER_PROXY_PORT is required}:'
        '${BREAKER_PROXY_PORT:?BREAKER_PROXY_PORT is required}\n')

    def test_a_dropped_proxy_port_fails_the_ports_guard(self):
        sample = self._mutate(COMPOSE_REL, self.PROXY_PORT_LINE, '')
        problems = self._compose_problems(sample)
        self.assertIn(_ports_problem(parse_compose_text(sample)), problems)

    def test_a_second_proxy_port_fails_the_ports_guard(self):
        sample = self._mutate(COMPOSE_REL, self.PROXY_PORT_LINE,
                              self.PROXY_PORT_LINE + self.PROXY_PORT_LINE)
        problems = self._compose_problems(sample)
        self.assertIn(_ports_problem(parse_compose_text(sample)), problems)

    def test_a_numeric_published_port_fails_the_ports_guard(self):
        sample = self._mutate(COMPOSE_REL, self.PROXY_PORT_LINE, '      - [8080]\n')
        problems = self._compose_problems(sample)
        self.assertIn(_ports_problem(parse_compose_text(sample)), problems)

    def test_a_bare_published_port_fails_the_ports_guard(self):
        sample = self._mutate(COMPOSE_REL, self.PROXY_PORT_LINE, '      - 8080:8080\n')
        problems = self._compose_problems(sample)
        self.assertIn(_ports_problem(parse_compose_text(sample)), problems)

    def test_a_wildcard_published_port_fails_the_ports_guard(self):
        sample = self._mutate(COMPOSE_REL, self.PROXY_PORT_LINE,
                              '      - 0.0.0.0:8080:8080\n')
        problems = self._compose_problems(sample)
        self.assertIn(_ports_problem(parse_compose_text(sample)), problems)

    def test_an_empty_bind_published_port_fails_the_ports_guard(self):
        sample = self._mutate(COMPOSE_REL, self.PROXY_PORT_LINE, '      - :8080:8080\n')
        problems = self._compose_problems(sample)
        self.assertIn(_ports_problem(parse_compose_text(sample)), problems)

    def test_a_wrong_container_port_fails_the_ports_guard(self):
        sample = self._mutate(
            COMPOSE_REL, self.PROXY_PORT_LINE,
            '      - ${BREAKER_BIND_ADDR:?BREAKER_BIND_ADDR is required}:8080:8080\n')
        problems = self._compose_problems(sample)
        self.assertIn(_ports_problem(parse_compose_text(sample)), problems)

    def test_each_proxied_service_a_published_port_fails_the_ports_guard(self):
        for service, port in (('sync-api', 'BREAKER_SYNC_API_PORT'),
                              ('whisper-server', 'BREAKER_WHISPER_PORT'),
                              ('web-fe', 'BREAKER_WEB_FE_PORT')):
            old = '    image: breaker/%s:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}\n' % service
            new = old + ('    ports:\n      - ${BREAKER_BIND_ADDR:?BREAKER_BIND_ADDR is required}:'
                         '${%s:?%s is required}:${%s:?%s is required}\n'
                         % (port, port, port, port))
            sample = self._mutate(COMPOSE_REL, old, new)
            problems = self._compose_problems(sample)
            self.assertIn(_ports_problem(parse_compose_text(sample)), problems,
                          '%s: a published port must fail the guard' % service)

    def test_a_training_port_fails_the_ports_guard(self):
        sample = self._mutate(
            # spec: training service moved to profile training-service
            COMPOSE_REL, '    profiles:\n      - training-service\n',
            '    profiles:\n      - training-service\n'
            '    ports:\n      - ${BREAKER_BIND_ADDR:?BREAKER_BIND_ADDR is required}:8080:8080\n')
        problems = self._compose_problems(sample)
        self.assertIn(_ports_problem(parse_compose_text(sample)), problems)

    def test_an_internal_port_upstream_fails_the_proxy_upstream_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            'BREAKER_PROXY_SYNC_API_UPSTREAM: ${BREAKER_SYNC_API_ADDRESS:?BREAKER_SYNC_API_ADDRESS is required}:${BREAKER_SYNC_API_PORT:?BREAKER_SYNC_API_PORT is required}',
            'BREAKER_PROXY_SYNC_API_UPSTREAM: ${BREAKER_SYNC_API_ADDRESS:?BREAKER_SYNC_API_ADDRESS is required}:${BREAKER_SYNC_API_INTERNAL_PORT:?BREAKER_SYNC_API_INTERNAL_PORT is required}')
        problems = self._compose_problems(sample)
        message = _proxy_upstream_problem(parse_compose_text(sample))
        self.assertIn(message, problems)
        self.assertIn('internal port', message)

    def test_a_swapped_upstream_fails_the_proxy_upstream_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            'BREAKER_PROXY_WHISPER_UPSTREAM: ${BREAKER_WHISPER_ADDRESS:?BREAKER_WHISPER_ADDRESS is required}',
            'BREAKER_PROXY_WHISPER_UPSTREAM: ${BREAKER_SYNC_API_ADDRESS:?BREAKER_SYNC_API_ADDRESS is required}')
        problems = self._compose_problems(sample)
        self.assertIn(_proxy_upstream_problem(parse_compose_text(sample)), problems)

    def test_a_dropped_upstream_fails_the_proxy_upstream_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            '      BREAKER_PROXY_WEB_FE_UPSTREAM: ${BREAKER_WEB_FE_ADDRESS:?BREAKER_WEB_FE_ADDRESS is required}:${BREAKER_WEB_FE_PORT:?BREAKER_WEB_FE_PORT is required}\n', '')
        problems = self._compose_problems(sample)
        self.assertIn(_proxy_upstream_problem(parse_compose_text(sample)), problems)

    def test_a_dropped_depends_on_fails_the_proxy_upstream_guard(self):
        sample = self._mutate(COMPOSE_REL, '      - whisper-server\n      - web-fe\n', '')
        problems = self._compose_problems(sample)
        self.assertIn(_proxy_upstream_problem(parse_compose_text(sample)), problems)

    def test_a_dropped_trusted_proxy_fails_the_trusted_proxies_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            '      BREAKER_TRUSTED_PROXIES: ${BREAKER_PROXY_ADDRESS:?BREAKER_PROXY_ADDRESS is required}\n', '')
        problems = self._compose_problems(sample)
        self.assertIn(_trusted_proxies_problem(parse_compose_text(sample)), problems)

    def test_a_wrong_trusted_proxy_fails_the_trusted_proxies_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            'BREAKER_TRUSTED_PROXIES: ${BREAKER_PROXY_ADDRESS:?BREAKER_PROXY_ADDRESS is required}',
            'BREAKER_TRUSTED_PROXIES: ${BREAKER_WEB_FE_ADDRESS:?BREAKER_WEB_FE_ADDRESS is required}')
        problems = self._compose_problems(sample)
        self.assertIn(_trusted_proxies_problem(parse_compose_text(sample)), problems)

    def test_a_dropped_git_tag_fails_the_git_tag_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            '      BREAKER_SYNC_API_GIT_TAG: ${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}\n', '')
        message = _git_tag_problem(parse_compose_text(sample))
        self.assertIn('BREAKER_SYNC_API_GIT_TAG must be the image tag', message)
        self.assertIn(message, self._compose_problems(sample))

    def test_another_git_tag_fails_the_git_tag_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            'BREAKER_SYNC_API_GIT_TAG: ${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}',
            'BREAKER_SYNC_API_GIT_TAG: v0.0.0')
        message = _git_tag_problem(parse_compose_text(sample))
        self.assertIn('BREAKER_SYNC_API_GIT_TAG must be the image tag', message)
        self.assertIn(message, self._compose_problems(sample))

    def test_the_optional_settings_parse_as_null(self):
        env = _spec(load_compose(), 'whisper-server')['environment']
        for name in WHISPER_OPTIONAL_VARS:
            self.assertIn(name, env)
            self.assertIsNone(env[name], name)

    def test_an_empty_default_fails_the_optional_settings_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '      BREAKER_WHISPER_RESULT_TTL_S:\n',
            '      BREAKER_WHISPER_RESULT_TTL_S: ${BREAKER_WHISPER_RESULT_TTL_S:-}\n')
        message = _optional_settings_problem(parse_compose_text(sample))
        self.assertIn('BREAKER_WHISPER_RESULT_TTL_S must be written bare', message)
        self.assertIn(message, self._compose_problems(sample))

    def test_a_value_fails_the_optional_settings_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '      BREAKER_WHISPER_WORD_TIMESTAMPS:\n',
            '      BREAKER_WHISPER_WORD_TIMESTAMPS: "false"\n')
        message = _optional_settings_problem(parse_compose_text(sample))
        self.assertIn('BREAKER_WHISPER_WORD_TIMESTAMPS must be written bare', message)
        self.assertIn(message, self._compose_problems(sample))

    def test_a_dropped_optional_setting_fails_the_optional_settings_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '      BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN:\n', '')
        message = _optional_settings_problem(parse_compose_text(sample))
        self.assertIn('BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN must be listed', message)
        self.assertIn(message, self._compose_problems(sample))

    def test_a_bare_entry_elsewhere_fails_the_optional_settings_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            '      BREAKER_WEB_FE_PORT: ${BREAKER_WEB_FE_PORT:?BREAKER_WEB_FE_PORT is required}\n',
            '      BREAKER_WEB_FE_PORT: ${BREAKER_WEB_FE_PORT:?BREAKER_WEB_FE_PORT is required}\n'
            '      BREAKER_WEB_FE_EXTRA:\n')
        message = _optional_settings_problem(parse_compose_text(sample))
        self.assertIn('web-fe: BREAKER_WEB_FE_EXTRA has no value', message)
        self.assertIn(message, self._compose_problems(sample))

    def test_a_value_fails_the_bare_sync_api_names_guard(self):
        for name in ('BREAKER_TRAINING', 'BREAKER_SYNC_API_TRAINING_DATA'):
            sample = self._mutate(COMPOSE_REL, '      %s:\n' % name,
                                  '      %s: ${%s:-}\n' % (name, name))
            message = _optional_settings_problem(parse_compose_text(sample))
            self.assertIsNotNone(message, 'the guard let the sample through')
            self.assertIn('sync-api: %s must be listed bare' % name, message)
            self.assertIn(message, self._compose_problems(sample))

    def test_a_dropped_bare_sync_api_name_fails_the_guard(self):
        for name in ('BREAKER_TRAINING', 'BREAKER_SYNC_API_TRAINING_DATA'):
            sample = self._mutate(COMPOSE_REL, '      %s:\n' % name, '')
            message = _optional_settings_problem(parse_compose_text(sample))
            self.assertIsNotNone(message, 'the guard let the sample through')
            self.assertIn('sync-api: %s must be listed bare' % name, message)

    def test_a_third_bare_name_in_sync_api_fails_the_guard(self):
        sample = self._mutate(COMPOSE_REL, '      BREAKER_TRAINING:\n',
                              '      BREAKER_TRAINING:\n      BREAKER_SYNC_API_EXTRA:\n')
        message = _optional_settings_problem(parse_compose_text(sample))
        self.assertIsNotNone(message, 'the guard let the sample through')
        self.assertIn('sync-api: BREAKER_SYNC_API_EXTRA has no value', message)

    def test_the_two_names_are_bare_only_in_sync_api(self):
        line = '      BREAKER_WEB_FE_PORT: ${BREAKER_WEB_FE_PORT:?BREAKER_WEB_FE_PORT is required}\n'
        sample = self._mutate(COMPOSE_REL, line, line + '      BREAKER_TRAINING:\n')
        message = _optional_settings_problem(parse_compose_text(sample))
        self.assertIsNotNone(message, 'the guard let the sample through')
        self.assertIn('web-fe: BREAKER_TRAINING has no value', message)

    def test_a_dropped_proxy_healthcheck_fails_the_healthcheck_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            '        - http://${BREAKER_PROXY_ADDRESS:?BREAKER_PROXY_ADDRESS is required}:${BREAKER_PROXY_PORT:?BREAKER_PROXY_PORT is required}/health',
            '        - http://${BREAKER_PROXY_ADDRESS:?BREAKER_PROXY_ADDRESS is required}:${BREAKER_WEB_FE_PORT:?BREAKER_WEB_FE_PORT is required}/health')
        problems = self._compose_problems(sample)
        self.assertIn(_healthcheck_problem(parse_compose_text(sample)), problems)

    def test_a_baked_in_secret_value_fails_the_secret_form_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            'BREAKER_WHISPER_SYNC_API_SERVICE_KEY: ${BREAKER_WHISPER_SYNC_API_SERVICE_KEY:?BREAKER_WHISPER_SYNC_API_SERVICE_KEY is required}',
            'BREAKER_WHISPER_SYNC_API_SERVICE_KEY: change-me')
        problems = self._compose_problems(sample)
        self.assertIn(_secret_form_problem(parse_compose_text(sample)), problems)

    def test_a_defaulted_secret_value_fails_the_secret_form_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            'BREAKER_WHISPER_SYNC_API_SERVICE_KEY: ${BREAKER_WHISPER_SYNC_API_SERVICE_KEY:?BREAKER_WHISPER_SYNC_API_SERVICE_KEY is required}',
            'BREAKER_WHISPER_SYNC_API_SERVICE_KEY: ${BREAKER_WHISPER_SYNC_API_SERVICE_KEY:-change-me}')
        problems = self._compose_problems(sample)
        self.assertIn(_secret_form_problem(parse_compose_text(sample)), problems)

    def test_a_privileged_service_fails_the_forbidden_keys_guard(self):
        sample = self._mutate(COMPOSE_REL, '    restart: unless-stopped\n',
                              '    restart: unless-stopped\n    privileged: true\n')
        problems = self._compose_problems(sample)
        self.assertIn(_forbidden_keys_problem(parse_compose_text(sample)), problems)

    def test_a_host_network_mode_fails_the_forbidden_keys_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '    image: breaker/whisper-server:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}\n',
            '    network_mode: host\n'
            '    image: breaker/whisper-server:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}\n')
        problems = self._compose_problems(sample)
        self.assertIn(_forbidden_keys_problem(parse_compose_text(sample)), problems)

    def test_a_host_pid_fails_the_forbidden_keys_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '    image: breaker/web-fe:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}\n',
            '    pid: host\n'
            '    image: breaker/web-fe:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}\n')
        problems = self._compose_problems(sample)
        self.assertIn(_forbidden_keys_problem(parse_compose_text(sample)), problems)

    def test_a_docker_socket_mount_fails_the_forbidden_keys_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '      - breaker_sync_api_data:/var/lib/breaker/sync-api\n',
            '      - breaker_sync_api_data:/var/lib/breaker/sync-api\n'
            '      - /var/run/docker.sock:/var/run/docker.sock\n')
        problems = self._compose_problems(sample)
        self.assertIn(_forbidden_keys_problem(parse_compose_text(sample)), problems)

    def test_a_dropped_no_new_privileges_fails_the_hardening_guard(self):
        sample = self._mutate(COMPOSE_REL, '      - no-new-privileges:true',
                              '      - no-new-privileges:false')
        problems = self._compose_problems(sample)
        self.assertIn(_hardening_problem(parse_compose_text(sample)), problems)

    def test_a_dropped_cap_drop_fails_the_hardening_guard(self):
        sample = self._mutate(COMPOSE_REL, '      - ALL', '      - NET_BIND_SERVICE')
        problems = self._compose_problems(sample)
        self.assertIn(_hardening_problem(parse_compose_text(sample)), problems)

    def test_a_read_only_service_fails_the_hardening_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '    image: breaker/web-fe:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}\n',
            '    read_only: true\n'
            '    image: breaker/web-fe:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}\n')
        problems = self._compose_problems(sample)
        self.assertIn(_hardening_problem(parse_compose_text(sample)), problems)

    def test_a_dropped_healthcheck_fails_the_healthcheck_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            '    healthcheck:\n      test:\n        - CMD\n        - curl\n'
            '        - -fsS\n'
            '        - http://${BREAKER_SYNC_API_ADDRESS:?BREAKER_SYNC_API_ADDRESS is required}:${BREAKER_SYNC_API_PORT:?BREAKER_SYNC_API_PORT is required}/health\n'
            '      interval: 30s\n      timeout: 5s\n      retries: 3\n'
            '      start_period: 20s\n', '')
        problems = self._compose_problems(sample)
        self.assertIn(_healthcheck_problem(parse_compose_text(sample)), problems)

    def test_a_non_curl_healthcheck_fails_the_healthcheck_guard(self):
        sample = self._mutate(COMPOSE_REL, '        - curl', '        - wget')
        problems = self._compose_problems(sample)
        self.assertIn(_healthcheck_problem(parse_compose_text(sample)), problems)

    def test_a_wrong_healthcheck_url_fails_the_healthcheck_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            '        - http://${BREAKER_SYNC_API_ADDRESS:?BREAKER_SYNC_API_ADDRESS is required}:${BREAKER_SYNC_API_PORT:?BREAKER_SYNC_API_PORT is required}/health',
            '        - http://${BREAKER_WHISPER_ADDRESS:?BREAKER_WHISPER_ADDRESS is required}:${BREAKER_SYNC_API_PORT:?BREAKER_SYNC_API_PORT is required}/health')
        problems = self._compose_problems(sample)
        self.assertIn(_healthcheck_problem(parse_compose_text(sample)), problems)

    def test_a_web_fe_healthcheck_fails_the_healthcheck_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '    image: breaker/web-fe:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}\n',
            '    image: breaker/web-fe:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}\n'
            '    healthcheck:\n      test: ["CMD", "true"]\n')
        problems = self._compose_problems(sample)
        self.assertIn(_healthcheck_problem(parse_compose_text(sample)), problems)

    def test_a_dropped_data_volume_fails_the_volumes_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '      - breaker_sync_api_data:/var/lib/breaker/sync-api\n', '')
        problems = self._compose_problems(sample)
        self.assertIn(_volumes_problem(parse_compose_text(sample)), problems)

    def test_an_undeclared_data_volume_fails_the_volumes_guard(self):
        sample = self._mutate(COMPOSE_REL, '  breaker_sync_api_data:\n', '')
        problems = self._compose_problems(sample)
        self.assertIn(_volumes_problem(parse_compose_text(sample)), problems)

    def test_a_web_fe_volume_fails_the_volumes_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '      - breaker_releases:/srv/breaker/releases:ro\n',
            '      - breaker_releases:/srv/breaker/releases:ro\n'
            '      - /etc/localtime:/etc/localtime:ro\n')
        problems = self._compose_problems(sample)
        self.assertIn(_volumes_problem(parse_compose_text(sample)), problems)

    def test_a_web_fe_releases_mount_read_write_fails_the_volumes_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '      - breaker_releases:/srv/breaker/releases:ro\n',
            '      - breaker_releases:/srv/breaker/releases\n')
        problems = self._compose_problems(sample)
        self.assertIn(_volumes_problem(parse_compose_text(sample)), problems)

    def test_a_dropped_web_fe_releases_mount_fails_the_volumes_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            '    volumes:\n      - breaker_releases:/srv/breaker/releases:ro\n', '')
        problems = self._compose_problems(sample)
        self.assertIn(_volumes_problem(parse_compose_text(sample)), problems)

    def test_a_training_volume_fails_the_volumes_guard(self):
        # spec: the duplicate-key insert moved to training's own mount list. No service is left without a
        # volumes key (training and the runner both mount the spool now), so a second key would be a parse error
        # and never reach the guard (ruling, round 2)
        sample = self._mutate(
            COMPOSE_REL, '      - breaker_trainer_out:/var/lib/breaker/spool/out\n',
            '      - breaker_trainer_out:/var/lib/breaker/spool/out\n'
            '      - /etc/localtime:/etc/localtime:ro\n')
        problems = self._compose_problems(sample)
        self.assertIn(_volumes_problem(parse_compose_text(sample)), problems)

    def test_a_proxy_volume_fails_the_volumes_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '  proxy:\n',
            '  proxy:\n    volumes:\n      - breaker_releases:/srv/breaker/releases:ro\n')
        problems = self._compose_problems(sample)
        self.assertIn(_volumes_problem(parse_compose_text(sample)), problems)

    def test_a_third_mount_on_the_training_service_fails_the_volumes_guard(self):
        # spec: new (ruling, round 2): training mounts exactly the two spool volumes
        sample = self._mutate(
            COMPOSE_REL, '      - breaker_trainer_out:/var/lib/breaker/spool/out\n',
            '      - breaker_trainer_out:/var/lib/breaker/spool/out\n'
            '      - breaker_releases:/var/lib/breaker/releases:ro\n')
        problems = self._compose_problems(sample)
        self.assertIn(_volumes_problem(parse_compose_text(sample)), problems)

    def test_a_bridge_network_mode_on_the_runner_fails_the_forbidden_keys_guard(self):
        # spec: new (ruling, round 2): the runner's network_mode is the literal none, not bridge
        sample = self._mutate(COMPOSE_REL, '    network_mode: none\n', '    network_mode: bridge\n')
        problems = self._compose_problems(sample)
        self.assertIn(_forbidden_keys_problem(parse_compose_text(sample)), problems)

    def test_the_runner_admits_network_mode_only_as_the_literal_none(self):
        # spec: new (ruling, round 2): host, container:x, a defaulted variable and an absent key are all refused
        for replacement in ('    network_mode: host\n',
                            '    network_mode: container:whisper-server\n',
                            '    network_mode: ${NETWORK_MODE:-none}\n',
                            ''):
            with self.subTest(replacement=replacement):
                sample = self._mutate(COMPOSE_REL, '    network_mode: none\n', replacement)
                problems = self._compose_problems(sample)
                self.assertIn(_forbidden_keys_problem(parse_compose_text(sample)), problems)

    def test_a_quoted_network_mode_none_fails_the_text_pin(self):
        # spec: new (ruling, round 2): the literal is the bare word none, so quotes are refused
        sample = self._mutate(COMPOSE_REL, '    network_mode: none\n', '    network_mode: "none"\n')
        problems = compose_text_problems(sample)
        self.assertIn(_network_mode_text_problem(sample), problems)

    def test_a_defaulted_other_variable_fails_the_required_variable_guard(self):
        # spec: new (ruling, round 2): the one admitted default is the runner's memory limit, at its own key
        sample = self._mutate(
            COMPOSE_REL, 'BREAKER_WEB_FE_PORT: ${BREAKER_WEB_FE_PORT:?BREAKER_WEB_FE_PORT is required}',
            'BREAKER_WEB_FE_PORT: ${OTHER:-x}')
        problems = self._compose_problems(sample)
        self.assertIn(_required_variable_problem(parse_compose_text(sample)), problems)

    def test_a_ports_key_on_the_runner_fails_the_ports_guard(self):
        # spec: new (ruling, round 2): the runner publishes no port and carries no ports key
        sample = self._mutate(
            COMPOSE_REL, '    network_mode: none\n',
            '    network_mode: none\n    ports:\n      - 8080:8080\n')
        problems = self._compose_problems(sample)
        self.assertIn(_ports_problem(parse_compose_text(sample)), problems)

    def test_a_runner_without_cap_drop_fails_the_hardening_guard(self):
        # spec: new (ruling, round 2): the hardening guard pins the runner too
        sample = self._mutate(
            COMPOSE_REL, '      - no-new-privileges:true\n    cap_drop:\n      - ALL\n    pids_limit: 256\n',
            '      - no-new-privileges:true\n    pids_limit: 256\n')
        problems = self._compose_problems(sample)
        self.assertIn(_hardening_problem(parse_compose_text(sample)), problems)

    def test_a_runner_without_no_new_privileges_fails_the_hardening_guard(self):
        # spec: new (ruling, round 2): the hardening guard pins the runner too
        sample = self._mutate(
            COMPOSE_REL, '    security_opt:\n      - no-new-privileges:true\n    cap_drop:\n      - ALL\n    pids_limit: 256\n',
            '    cap_drop:\n      - ALL\n    pids_limit: 256\n')
        problems = self._compose_problems(sample)
        self.assertIn(_hardening_problem(parse_compose_text(sample)), problems)

    def test_a_runner_with_a_writable_root_fails_the_hardening_guard(self):
        # spec: new (ruling, round 2): the runner's root filesystem is read-only
        # spec: named with its tmpfs line, so it cannot match training's read_only (training service moved to its own profile)
        # spec: the runner's tmpfs line now ends with ,mode=0777 (old -> new anchor, same edit): the anchor carries it so it still matches
        sample = self._mutate(COMPOSE_REL, '    read_only: true\n    tmpfs:\n      - /tmp:size=512m,noexec,nosuid,nodev,mode=0777\n',
                              '    tmpfs:\n      - /tmp:size=512m,noexec,nosuid,nodev,mode=0777\n')
        problems = self._compose_problems(sample)
        self.assertIn(_hardening_problem(parse_compose_text(sample)), problems)

    def test_a_runner_tmpfs_without_noexec_fails_the_hardening_guard(self):
        # spec: new (ruling, round 2): the /tmp tmpfs is noexec
        sample = self._mutate(COMPOSE_REL, '/tmp:size=512m,noexec,nosuid,nodev', '/tmp:size=512m,nosuid,nodev')
        problems = self._compose_problems(sample)
        self.assertIn(_hardening_problem(parse_compose_text(sample)), problems)

    def test_a_runner_tmpfs_without_nosuid_fails_the_hardening_guard(self):
        # spec: new (ruling, round 2): the /tmp tmpfs is nosuid
        sample = self._mutate(COMPOSE_REL, '/tmp:size=512m,noexec,nosuid,nodev', '/tmp:size=512m,noexec,nodev')
        problems = self._compose_problems(sample)
        self.assertIn(_hardening_problem(parse_compose_text(sample)), problems)

    def test_a_runner_tmpfs_without_nodev_fails_the_hardening_guard(self):
        # spec: new (ruling, round 2): the /tmp tmpfs is nodev
        sample = self._mutate(COMPOSE_REL, '/tmp:size=512m,noexec,nosuid,nodev', '/tmp:size=512m,noexec,nosuid')
        problems = self._compose_problems(sample)
        self.assertIn(_hardening_problem(parse_compose_text(sample)), problems)

    def test_a_runner_tmpfs_without_a_size_fails_the_hardening_guard(self):
        # spec: new (ruling, round 2): the /tmp tmpfs is sized
        sample = self._mutate(COMPOSE_REL, '/tmp:size=512m,noexec,nosuid,nodev', '/tmp:noexec,nosuid,nodev')
        problems = self._compose_problems(sample)
        self.assertIn(_hardening_problem(parse_compose_text(sample)), problems)

    def test_a_runner_without_pids_limit_fails_the_hardening_guard(self):
        # spec: new (ruling, round 2): the runner's process count is capped
        sample = self._mutate(COMPOSE_REL, '    pids_limit: 256\n', '')
        problems = self._compose_problems(sample)
        self.assertIn(_hardening_problem(parse_compose_text(sample)), problems)

    def test_a_sync_api_releases_mount_read_write_fails_the_volumes_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '      - breaker_releases:/var/lib/breaker/releases:ro\n',
            '      - breaker_releases:/var/lib/breaker/releases\n')
        problems = self._compose_problems(sample)
        self.assertIn(_volumes_problem(parse_compose_text(sample)), problems)

    def test_a_duplicated_sync_api_releases_mount_fails_the_volumes_guard(self):
        line = '      - breaker_releases:/var/lib/breaker/releases:ro\n'
        sample = self._mutate(COMPOSE_REL, line, line + line)
        problems = self._compose_problems(sample)
        message = _volumes_problem(parse_compose_text(sample))
        self.assertIn('sync-api: the release volume breaker_releases', message)
        self.assertIn(message, problems)

    def test_a_dropped_sync_api_releases_mount_fails_the_volumes_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '      - breaker_releases:/var/lib/breaker/releases:ro\n', '')
        problems = self._compose_problems(sample)
        self.assertIn(_volumes_problem(parse_compose_text(sample)), problems)

    def test_a_db_path_outside_the_volume_fails_the_volumes_guard(self):
        sample = self._mutate(
            COMPOSE_REL, 'BREAKER_SYNC_API_DB: /var/lib/breaker/sync-api/sync-api.db',
            'BREAKER_SYNC_API_DB: /tmp/sync-api.db')
        problems = self._compose_problems(sample)
        self.assertIn(_volumes_problem(parse_compose_text(sample)), problems)

    def test_a_second_bind_mount_fails_the_bind_mount_guard(self):
        sample = self._mutate(
            COMPOSE_REL, '      - breaker_whisper_data:/var/lib/breaker/whisper-server\n',
            '      - breaker_whisper_data:/var/lib/breaker/whisper-server\n'
            '      - /etc/localtime:/etc/localtime:ro\n')
        problems = self._compose_problems(sample)
        self.assertIn(_bind_mount_problem(parse_compose_text(sample)), problems)

    def test_a_named_volume_with_a_bogus_third_part_counts_as_a_bind(self):
        sample = self._mutate(
            COMPOSE_REL, '      - breaker_releases:/srv/breaker/releases:ro\n',
            '      - breaker_releases:/srv/breaker/releases:bogus\n')
        problems = self._compose_problems(sample)
        message = _bind_mount_problem(parse_compose_text(sample))
        # spec: changed: training reads the key file too, so it is listed in the message and found
        self.assertEqual(message, 'the only host bind mounts are the service key '
                         'file, once each in sync-api and training; found '
                         'sync-api, web-fe, training')
        self.assertIn(message, problems)

    def test_an_undeclared_name_in_a_three_part_entry_counts_as_a_bind(self):
        sample = self._mutate(
            COMPOSE_REL, '      - breaker_releases:/srv/breaker/releases:ro\n',
            '      - breaker_other:/srv/breaker/releases:ro\n')
        problems = self._compose_problems(sample)
        message = _bind_mount_problem(parse_compose_text(sample))
        # spec: changed: training reads the key file too, so it is listed in the message and found
        self.assertEqual(message, 'the only host bind mounts are the service key '
                         'file, once each in sync-api and training; found '
                         'sync-api, web-fe, training')
        self.assertIn(message, problems)

    def test_a_writable_bind_mount_fails_the_bind_mount_guard(self):
        sample = self._mutate(
            COMPOSE_REL, ':/run/breaker/keys/sync-api-service-key:ro',
            ':/run/breaker/keys/sync-api-service-key')
        problems = self._compose_problems(sample)
        self.assertIn(_bind_mount_problem(parse_compose_text(sample)), problems)

    def test_a_wrong_bind_source_fails_the_bind_mount_guard(self):
        sample = self._mutate(
            COMPOSE_REL,
            '${BREAKER_SYNC_API_SERVICE_KEY_HOST:?BREAKER_SYNC_API_SERVICE_KEY_HOST is required}',
            '${BREAKER_OTHER:?BREAKER_OTHER is required}')
        problems = self._compose_problems(sample)
        self.assertIn(_bind_mount_problem(parse_compose_text(sample)), problems)

    def test_a_wrong_bind_target_fails_the_bind_mount_guard(self):
        sample = self._mutate(
            COMPOSE_REL, ':/run/breaker/keys/sync-api-service-key:ro',
            ':/run/breaker/keys/other:ro')
        problems = self._compose_problems(sample)
        self.assertIn(_bind_mount_problem(parse_compose_text(sample)), problems)

    def test_a_missing_env_line_fails_the_env_example_guard(self):
        sample = self._mutate(ENV_EXAMPLE_REL, 'BREAKER_WHISPER_PORT=\n', '')
        problems = self._env_problems(sample)
        self.assertIn(_env_example_problem(sample, read_text(COMPOSE_REL)), problems)

    def test_an_extra_env_line_fails_the_env_example_guard(self):
        sample = self._mutate(ENV_EXAMPLE_REL, 'BREAKER_IMAGE_TAG=\n',
                              'BREAKER_IMAGE_TAG=\nBREAKER_UNREFERENCED=value\n')
        problems = self._env_problems(sample)
        self.assertIn(_env_example_problem(sample, read_text(COMPOSE_REL)), problems)

    def test_an_angle_bracket_token_fails_the_env_example_guard(self):
        sample = self._mutate(ENV_EXAMPLE_REL, 'BREAKER_WHISPER_FORWARDER_URL=\n',
                              'BREAKER_WHISPER_FORWARDER_URL=<change me>\n')
        problems = self._env_problems(sample)
        self.assertIn(_env_example_problem(sample, read_text(COMPOSE_REL)), problems)

    def test_a_secret_literal_in_the_env_example_fails_the_env_example_guard(self):
        sample = self._mutate(ENV_EXAMPLE_REL, 'BREAKER_WHISPER_SYNC_API_SERVICE_KEY=\n',
                              'BREAKER_WHISPER_SYNC_API_SERVICE_KEY=change-me\n')
        problems = self._env_problems(sample)
        self.assertIn(_env_example_problem(sample, read_text(COMPOSE_REL)), problems)

    def test_a_real_looking_address_fails_the_env_example_guard(self):
        sample = self._mutate(ENV_EXAMPLE_REL, 'BREAKER_SYNC_API_ADDRESS=10.20.30.11',
                              'BREAKER_SYNC_API_ADDRESS=203.0.113.5')
        problems = self._env_problems(sample)
        self.assertIn(_env_example_problem(sample, read_text(COMPOSE_REL)), problems)

    def test_a_dropped_placeholder_comment_fails_the_env_example_guard(self):
        sample = self._mutate(
            ENV_EXAMPLE_REL,
            '# Example addresses in private space (10.20.30.x); placeholders, not real hosts.\n', '')
        problems = self._env_problems(sample)
        self.assertIn(_env_example_problem(sample, read_text(COMPOSE_REL)), problems)

    def test_a_dropped_key_length_rule_fails_the_key_file_rules_guard(self):
        sample = self._mutate(
            ENV_EXAMPLE_REL,
            '# the file named below must be exactly 43 characters of the URL-safe alphabet '
            'A-Z a-z 0-9 _ - with at most one trailing newline\n', '')
        problems = self._env_problems(sample)
        self.assertIn(_key_file_rules_problem(sample), problems)

    def test_a_dropped_owner_only_rule_fails_the_key_file_rules_guard(self):
        sample = self._mutate(
            ENV_EXAMPLE_REL,
            '# it must be owner-only: mode 0600, no group or other permission bits\n', '')
        problems = self._env_problems(sample)
        self.assertIn(_key_file_rules_problem(sample), problems)

    def test_a_dropped_must_exist_rule_fails_the_key_file_rules_guard(self):
        sample = self._mutate(
            ENV_EXAMPLE_REL,
            '# it must exist before `up`: a missing source path makes the container runtime '
            'create a directory there and sync-api refuses to start\n', '')
        problems = self._env_problems(sample)
        self.assertIn(_key_file_rules_problem(sample), problems)

    def test_a_dropped_key_mount_pointer_fails_the_pin(self):
        sample = self._mutate(
            COMPOSE_REL,
            "      # The host file's rules are in .env.example above "
            "BREAKER_SYNC_API_SERVICE_KEY_HOST.\n", '')
        problems = compose_text_problems(sample)
        self.assertIn(_key_mount_pointer_problem(sample), problems)


if __name__ == '__main__':
    unittest.main()
