"""Routing pins for the proxy, the stack's one published port (ADR-055).

The tests run the REAL entrypoint (server/modules/deploy/images/proxy/
docker-entrypoint.sh) with sh and envsubst in a temp directory, read the nginx
config it renders, and resolve request paths the way nginx does for this config:
an exact (=) location first, then the longest prefix location. A regex location
is refused outright, so no other nginx rule can apply. No nginx and no container
runs here; a real-stack run is recorded in the deploy card.

What is pinned:
- every path in openapi.yaml and every route literal in the sync-api and
  whisper-server sources reaches its own service: transcriptions and jobs go to
  whisper-server, /v1/training/ to training (or a fixed 503 when the training
  switch is off), every other /v1/ path to sync-api, and no API path falls through to
  web-fe;
- the website, /releases/ and anything else reach web-fe;
- /internal/ (the service-key token check) is never forwarded;
- /health is the proxy's own answer and /health/<service> reaches that service;
- X-Forwarded-For is replaced by the peer the proxy saw, the access log holds no query string, header or
  body, server_tokens is off, the audio upload limit fits whisper's 25 MiB;
- the entrypoint refuses a missing or malformed setting before nginx starts.

Each pin has a control that breaks the real template (or input) on purpose and
requires the failure, with a message that names the path or setting.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_proxy_routes.py'
"""
import os
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = os.path.normpath(os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    '..', '..', '..', '..',
))
IMAGE_DIR = os.path.join(ROOT, 'server', 'modules', 'deploy', 'images', 'proxy')
ENTRYPOINT = os.path.join(IMAGE_DIR, 'docker-entrypoint.sh')
ASSETS = ('nginx.conf.template', 'training-on.conf.template', 'training-off.conf')
OPENAPI_REL = 'shared/modules/api-contracts/openapi.yaml'
ROUTE_SOURCES = {
    'sync-api': 'server/modules/sync-api/src/main/kotlin',
    'whisper-server': 'server/modules/whisper-server/src/main/kotlin',
}
TRAINING_INCLUDE = '/var/lib/nginx/training.conf'

# Fixed test upstreams; each address names one service.
UPSTREAMS = {
    'BREAKER_PROXY_SYNC_API_UPSTREAM': '10.20.30.11:8081',
    'BREAKER_PROXY_WHISPER_UPSTREAM': '10.20.30.12:8082',
    'BREAKER_PROXY_WEB_FE_UPSTREAM': '10.20.30.13:8083',
}
TRAINING_UPSTREAM = '10.20.30.14:8084'
SERVICE_OF = {
    '10.20.30.11:8081': 'sync-api',
    '10.20.30.12:8082': 'whisper-server',
    '10.20.30.13:8083': 'web-fe',
    TRAINING_UPSTREAM: 'training',
}
PROXY_PORT = '8080'
# spec: changed: the proxy follows the stack's one training switch; exactly on forwards to the upstream
TRAINING_ON = {'BREAKER_PROXY_TRAINING': 'on', 'BREAKER_PROXY_TRAINING_UPSTREAM': TRAINING_UPSTREAM}
WHISPER_MAX_AUDIO = 25 * 1024 * 1024

LOCATION_RE = re.compile(r'location[ \t]+(?:(=|\^~|~\*|~)[ \t]+)?(\S+)[ \t]*\{')
ROUTE_RE = re.compile(r'\b(?:get|post|put|delete|patch|head)\("(/[^"]*)"')
# Internal health checks that no public location may forward to whisper-server. whisper-server answers
# /health/forwarder for sync-api only, so it is exempt from the owner check and pinned on its own.
UNPUBLISHED = ('/health/forwarder',)


# -- running the real entrypoint -----------------------------------------------

def render(env_extra=None, template_text=None, drop=()):
    """Run the entrypoint in a temp dir; return (code, stderr, config, training)."""
    work = tempfile.mkdtemp(prefix='proxy-routes-')
    try:
        assets = os.path.join(work, 'assets')
        run_dir = os.path.join(work, 'run')
        os.mkdir(assets)
        os.mkdir(run_dir)
        for name in ASSETS:
            shutil.copy(os.path.join(IMAGE_DIR, name), os.path.join(assets, name))
        if template_text is not None:
            with open(os.path.join(assets, 'nginx.conf.template'), 'w',
                      encoding='utf-8') as handle:
                handle.write(template_text)
        env = {'PATH': os.environ.get('PATH', '/usr/bin:/bin'),
               'BREAKER_PROXY_ASSETS': assets,
               'BREAKER_PROXY_RUN_DIR': run_dir,
               'BREAKER_PROXY_PORT': PROXY_PORT}
        env.update(UPSTREAMS)
        env.update(env_extra or {})
        for name in drop:
            env.pop(name, None)
        result = subprocess.run(['sh', ENTRYPOINT, 'true'], env=env,
                                capture_output=True, text=True, timeout=60)
        config = training = None
        if result.returncode == 0:
            with open(os.path.join(run_dir, 'nginx.conf'), encoding='utf-8') as handle:
                config = handle.read()
            with open(os.path.join(run_dir, 'training.conf'), encoding='utf-8') as handle:
                training = handle.read()
        return result.returncode, result.stderr, config, training
    finally:
        shutil.rmtree(work)


def read_template():
    with open(os.path.join(IMAGE_DIR, 'nginx.conf.template'), encoding='utf-8') as handle:
        return handle.read()


# -- a small reader for this config's shape ------------------------------------

def strip_comments(text):
    out = []
    for line in text.splitlines():
        stripped = line.strip()
        if stripped.startswith('#'):
            continue
        out.append(line)
    return '\n'.join(out)


def block_after(text, open_index):
    """The text between the '{' at open_index and its matching '}'."""
    depth = 0
    for index in range(open_index, len(text)):
        if text[index] == '{':
            depth += 1
        elif text[index] == '}':
            depth -= 1
            if depth == 0:
                return text[open_index + 1:index]
    raise ValueError('unbalanced braces in the rendered config')


def server_block(config):
    text = strip_comments(config)
    match = re.search(r'\bserver[ \t]*\{', text)
    if not match:
        raise ValueError('the rendered config has no server block')
    return block_after(text, match.end() - 1)


def http_block(config):
    text = strip_comments(config)
    match = re.search(r'\bhttp[ \t]*\{', text)
    if not match:
        raise ValueError('the rendered config has no http block')
    return block_after(text, match.end() - 1)


def locations(config, training):
    """[(modifier, path, body)] of the server block, the training include
    replaced by the rendered training snippet."""
    server = server_block(config)
    out = []
    for match in LOCATION_RE.finditer(server):
        body = block_after(server, match.end() - 1)
        if 'include %s;' % TRAINING_INCLUDE in body:
            body = body.replace('include %s;' % TRAINING_INCLUDE, strip_comments(training))
        out.append((match.group(1) or '', match.group(2), body))
    return out


def target(body):
    """('forward', service) or ('return', status) for a location body."""
    forward = re.search(r'proxy_pass[ \t]+http://([^/;\s]+)[^;]*;', body)
    if forward:
        return ('forward', SERVICE_OF.get(forward.group(1), forward.group(1)))
    answer = re.search(r'return[ \t]+(\d{3})\b', body)
    if answer:
        return ('return', int(answer.group(1)))
    return ('none', None)


def resolve(locs, path):
    """The location nginx picks for path in this config: exact first, then the
    longest prefix. Regex locations are refused by the pin, not resolved."""
    for modifier, loc, body in locs:
        if modifier == '=' and loc == path:
            return loc, target(body)
    best = None
    for modifier, loc, body in locs:
        if modifier in ('', '^~') and not loc.startswith('@') and path.startswith(loc):
            if best is None or len(loc) > len(best[0]):
                best = (loc, body)
    if best is None:
        return None, ('none', None)
    return best[0], target(best[1])


def concrete(path):
    """A request path for a route template: each {param} becomes 'x1'."""
    return re.sub(r'\{[^}]*\}', 'x1', path)


def openapi_paths():
    with open(os.path.join(ROOT, OPENAPI_REL), encoding='utf-8') as handle:
        return [match.group(1) for match in
                re.finditer(r'(?m)^  (/[^:\s]*):[ \t]*$', handle.read())]


def route_literals(service):
    found = set()
    base = os.path.join(ROOT, ROUTE_SOURCES[service])
    for folder, _, files in os.walk(base):
        for name in files:
            if name.endswith('.kt'):
                with open(os.path.join(folder, name), encoding='utf-8') as handle:
                    found.update(ROUTE_RE.findall(handle.read()))
    return sorted(found)


def expected_for(path):
    """The owner of an API path by its documented prefix (ARCHITECTURE s6,
    openapi.yaml): this is the table the proxy must agree with."""
    if path == '/health':
        return ('return', 200)
    if path.startswith('/internal/'):
        return ('return', 404)
    if path.startswith(('/v1/audio/transcriptions', '/v1/jobs/')):
        return ('forward', 'whisper-server')
    if path.startswith('/v1/training/'):
        return ('forward', 'training')
    if path.startswith('/v1/'):
        return ('forward', 'sync-api')
    return ('forward', 'web-fe')


# -- pins (each returns a list of messages) ------------------------------------

def routing_problems(config, training, training_on=True):
    problems = []
    locs = locations(config, training)
    for modifier, loc, _ in locs:
        if modifier in ('~', '~*'):
            problems.append('regex location %s is not allowed (it would bypass '
                            'the prefix routing)' % loc)
    checks = []
    for path in openapi_paths():
        checks.append(('openapi', path))
    for service in ROUTE_SOURCES:
        for path in route_literals(service):
            if path in UNPUBLISHED:
                continue
            checks.append((service, path))
    for path in ('/', '/signin.html', '/js/signin-page.js',
                 '/releases/1.2.3.4-5/Breaker.apk', '/releases/current/latest.json'):
        checks.append(('web-fe', path))
    for path in ('/internal/v1/token/use', '/internal/v1/token/peek',
                 '/internal/v1/pending-sealed'):
        checks.append(('internal', path))
    for source, path in checks:
        request = concrete(path)
        want = expected_for(request)
        if want == ('forward', 'training') and not training_on:
            want = ('return', 503)
        if source in ROUTE_SOURCES and want[0] == 'forward' and want[1] != source:
            problems.append('%s serves %s, but the documented owner of that path is %s'
                            % (source, path, want[1]))
        loc, got = resolve(locs, request)
        if got != want:
            problems.append('%s %s goes to %r through location %r; it must go to %r'
                            % (source, path, got, loc, want))
    for service in ('sync-api', 'whisper-server', 'web-fe'):
        loc, got = resolve(locs, '/health/' + service)
        body = dict((l, b) for _, l, b in locs if l == loc).get(loc, '')
        if got != ('forward', service) or not re.search(r'proxy_pass[^;]*/health;', body):
            problems.append('/health/%s must reach %s /health (got %r)' % (service, service, got))
    return problems


def header_problems(config):
    problems = []
    http = http_block(config)
    if 'proxy_set_header X-Forwarded-For $remote_addr;' not in http:
        problems.append('X-Forwarded-For must be replaced by $remote_addr (sync-api '
                        'trusts the proxy, so a client-supplied entry must never '
                        'reach it)')
    if '$proxy_add_x_forwarded_for' in http or '$http_x_forwarded_for' in http:
        problems.append('X-Forwarded-For must never carry the client-supplied header')
    if not re.search(r'(?m)^\s*server_tokens off;', http):
        problems.append('server_tokens must be off')
    formats = re.findall(r"log_format[^;]*;", http)
    if len(formats) != 1:
        problems.append('exactly one log_format is required')
    for fmt in formats:
        for token in ('$request ', '$request"', "$request'", '$request_uri', '$args',
                      '$query_string', '$http_', '$request_body', '$is_args'):
            if token in fmt:
                problems.append('the access log must not hold %s (no query string, '
                                'header or body is logged, F32)' % token.strip('"\' '))
    access = re.findall(r'(?m)^\s*access_log[ \t]+(\S+)[ \t]*(\S*);', http)
    if not access or any(fmt != 'breaker' for _, fmt in access if _ != 'off'):
        problems.append('every access_log must use the breaker log format')
    return problems


def body_limit_problems(config, training):
    problems = []
    for modifier, loc, body in locations(config, training):
        if loc == '/v1/audio/transcriptions':
            match = re.search(r'client_max_body_size[ \t]+(\d+)m;', body)
            if not match or int(match.group(1)) * 1024 * 1024 <= WHISPER_MAX_AUDIO:
                problems.append('/v1/audio/transcriptions must accept more than '
                                'whisper\'s 25 MiB of audio (client_max_body_size)')
            return problems
    problems.append('no /v1/audio/transcriptions location')
    return problems


def all_problems(config, training, training_on=True):
    return (routing_problems(config, training, training_on)
            + header_problems(config) + body_limit_problems(config, training))


def unpublished_problems(config, training):
    """Each UNPUBLISHED path must not reach whisper-server through any location."""
    problems = []
    locs = locations(config, training)
    for path in UNPUBLISHED:
        loc, got = resolve(locs, path)
        if got == ('forward', 'whisper-server'):
            problems.append('%s reaches whisper-server through location %r; an internal health '
                            'check must not be published' % (path, loc))
    return problems


# -- tests ---------------------------------------------------------------------

class ProxyRoutes(unittest.TestCase):

    def test_there_are_routes_to_check(self):
        self.assertGreater(len(openapi_paths()), 30)
        self.assertIn('/v1/audio/transcriptions', route_literals('whisper-server'))
        self.assertIn('/v1/sync', route_literals('sync-api'))

    def test_every_path_reaches_its_service_with_training_on(self):
        code, err, config, training = render(
            TRAINING_ON)
        self.assertEqual(0, code, err)
        self.assertEqual([], all_problems(config, training, training_on=True))

    def test_every_path_reaches_its_service_with_training_off(self):
        code, err, config, training = render()
        self.assertEqual(0, code, err)
        self.assertEqual([], all_problems(config, training, training_on=False))

    def test_training_down_behind_a_running_overlay_answers_503(self):
        code, err, config, training = render(
            TRAINING_ON)
        self.assertEqual(0, code, err)
        self.assertIn('error_page 502 504 = @training_down;', training)
        named = dict((loc, body) for _, loc, body in locations(config, training))
        self.assertEqual(('return', 503), target(named.get('@training_down', '')))

    def test_the_rendered_config_keeps_no_placeholder(self):
        code, err, config, training = render(
            TRAINING_ON)
        self.assertEqual(0, code, err)
        self.assertNotIn('${', config + training)
        self.assertIn('listen %s;' % PROXY_PORT, config)


class EntrypointRefusals(unittest.TestCase):

    def _refused(self, name, value=None, drop=False):
        extra = {} if drop else {name: value}
        code, err, config, _ = render(extra, drop=(name,) if drop else ())
        self.assertNotEqual(0, code, '%s=%r must be refused' % (name, value))
        self.assertIsNone(config, 'no config may be rendered on a refusal')
        self.assertIn(name, err)

    def test_each_missing_setting_is_refused(self):
        for name in ['BREAKER_PROXY_PORT'] + sorted(UPSTREAMS):
            self._refused(name, drop=True)

    def test_a_malformed_upstream_is_refused(self):
        for value in ('sync-api:8081', '10.20.30.11', '10.20.30.11:', '10.20.30:8081',
                      '10.20.30.256:8081', '10.20.30.011:8081', '10.20.30.11:0',
                      '10.20.30.11:65536', '10.20.30.11:80a', '10.20.30.11.5:8081',
                      'http://10.20.30.11:8081', '10.20.30.11:8081;evil',
                      '10.20.30.11:8081 /x'):
            self._refused('BREAKER_PROXY_SYNC_API_UPSTREAM', value)

    def test_a_malformed_training_upstream_is_refused(self):
        code, err, config, _ = render({'BREAKER_PROXY_TRAINING': 'on',
                                       'BREAKER_PROXY_TRAINING_UPSTREAM': 'training:8084'})
        self.assertNotEqual(0, code)
        self.assertIsNone(config)
        self.assertIn('BREAKER_PROXY_TRAINING_UPSTREAM', err)

    def test_training_on_without_an_upstream_is_refused(self):
        code, err, config, _ = render({'BREAKER_PROXY_TRAINING': 'on'},
                                      drop=('BREAKER_PROXY_TRAINING_UPSTREAM',))
        self.assertNotEqual(0, code)
        self.assertIsNone(config)
        self.assertIn('BREAKER_PROXY_TRAINING_UPSTREAM is required when BREAKER_PROXY_TRAINING is on', err)


    def test_a_privileged_or_bad_port_is_refused(self):
        for value in ('80', '1024', '65536', '08080', 'x'):
            self._refused('BREAKER_PROXY_PORT', value)

class TrainingSwitch(unittest.TestCase):
    """spec: changed: the proxy reads the stack's one training switch. Off answers the fixed 503 with no
    upstream configured at all; on forwards to the one upstream; unset is exactly off; any other value is
    refused when the config is rendered, never treated as on."""

    def _off_snippet(self):
        with open(os.path.join(IMAGE_DIR, 'training-off.conf'), encoding='utf-8') as handle:
            return handle.read()

    def test_off_answers_the_fixed_503_and_names_no_upstream(self):
        code, err, config, training = render({'BREAKER_PROXY_TRAINING': 'off',
                                              'BREAKER_PROXY_TRAINING_UPSTREAM': TRAINING_UPSTREAM})
        self.assertEqual(0, code, err)
        self.assertEqual(self._off_snippet(), training)
        # nothing to connect to: no proxy_pass and no address in the rendered training route
        self.assertNotIn('proxy_pass', strip_comments(training))
        self.assertNotIn(TRAINING_UPSTREAM.split(':')[0], training + config)
        named = dict((loc, body) for _, loc, body in locations(config, training))
        self.assertEqual(('return', 503), target(named.get('/v1/training/', '')))

    def test_on_forwards_to_the_one_upstream(self):
        code, err, config, training = render(TRAINING_ON)
        self.assertEqual(0, code, err)
        self.assertIn('proxy_pass http://%s;' % TRAINING_UPSTREAM, training)

    def test_unset_renders_exactly_like_off(self):
        off = render({'BREAKER_PROXY_TRAINING': 'off', 'BREAKER_PROXY_TRAINING_UPSTREAM': TRAINING_UPSTREAM})
        unset = render({'BREAKER_PROXY_TRAINING_UPSTREAM': TRAINING_UPSTREAM},
                       drop=('BREAKER_PROXY_TRAINING',))
        empty = render({'BREAKER_PROXY_TRAINING': '', 'BREAKER_PROXY_TRAINING_UPSTREAM': TRAINING_UPSTREAM})
        self.assertEqual(0, off[0], off[1])
        self.assertEqual(off, unset)
        self.assertEqual(off, empty)

    def test_any_other_value_is_refused_at_render_time(self):
        for value in ('yes', 'ON', 'On', 'true', '1', 'on ', ' on', 'off ', 'enabled'):
            with self.subTest(value=value):
                code, err, config, training = render({'BREAKER_PROXY_TRAINING': value,
                                                      'BREAKER_PROXY_TRAINING_UPSTREAM': TRAINING_UPSTREAM})
                self.assertNotEqual(0, code)
                self.assertIsNone(config)
                self.assertIn('BREAKER_PROXY_TRAINING must be on or off', err)


class FiringControls(unittest.TestCase):
    """Break the REAL template on purpose; the pins must fail and say why."""

    def _mutated(self, old, new, training_on=True):
        real = read_template()
        sample = real.replace(old, new, 1)
        self.assertNotEqual(real, sample, 'the one edit must change the template')
        extra = TRAINING_ON if training_on else {}
        code, err, config, training = render(extra, template_text=sample)
        self.assertEqual(0, code, err)
        problems = all_problems(config, training, training_on)
        self.assertTrue(problems, 'the mutated template must report a problem')
        return '\n'.join(problems)

    def test_jobs_sent_to_sync_api_fail(self):
        report = self._mutated(
            'location ^~ /v1/jobs/ {\n            proxy_pass http://${BREAKER_PROXY_WHISPER_UPSTREAM};',
            'location ^~ /v1/jobs/ {\n            proxy_pass http://${BREAKER_PROXY_SYNC_API_UPSTREAM};')
        self.assertIn('/v1/jobs/{job_id}', report)

    def test_a_dropped_transcriptions_location_fails(self):
        report = self._mutated('location ^~ /v1/audio/transcriptions {', 'location ^~ /v1/audio/x {')
        self.assertIn('/v1/audio/transcriptions', report)

    def test_a_dropped_internal_location_fails(self):
        report = self._mutated('location ^~ /internal/ {', 'location ^~ /internal-x/ {')
        self.assertIn('/internal/v1/token/use', report)

    def test_a_dropped_api_location_fails(self):
        report = self._mutated('location ^~ /v1/ {', 'location ^~ /v2/ {')
        self.assertIn('/v1/auth/login', report)

    def test_a_dropped_training_location_fails(self):
        report = self._mutated('location ^~ /v1/training/ {', 'location ^~ /v1/train/ {')
        self.assertIn('/v1/training/model', report)

    def test_a_regex_location_fails(self):
        report = self._mutated('location / {', 'location ~ / {')
        self.assertIn('regex location', report)

    def test_a_health_location_to_the_wrong_service_fails(self):
        report = self._mutated(
            'proxy_pass http://${BREAKER_PROXY_WHISPER_UPSTREAM}/health;',
            'proxy_pass http://${BREAKER_PROXY_SYNC_API_UPSTREAM}/health;')
        self.assertIn('/health/whisper-server', report)

    def test_an_appended_forwarded_for_fails(self):
        report = self._mutated('X-Forwarded-For $remote_addr;',
                               'X-Forwarded-For $proxy_add_x_forwarded_for;')
        self.assertIn('X-Forwarded-For', report)

    def test_a_query_string_in_the_log_fails(self):
        report = self._mutated('"$request_method $uri"', '"$request"')
        self.assertIn('$request', report)

    def test_server_tokens_on_fails(self):
        report = self._mutated('server_tokens off;', 'server_tokens on;')
        self.assertIn('server_tokens', report)

    def test_a_small_audio_limit_fails(self):
        report = self._mutated('client_max_body_size 26m;', 'client_max_body_size 2m;')
        self.assertIn('25 MiB', report)

    def test_training_off_answers_503_not_forwarded(self):
        # With the overlay off, a training snippet that forwarded would be wrong:
        # the pin expects the fixed 503 for every /v1/training/ path.
        code, err, config, training = render()
        self.assertEqual(0, code, err)
        forged = 'proxy_pass http://%s;' % TRAINING_UPSTREAM
        problems = routing_problems(config, forged, training_on=False)
        self.assertTrue(any('/v1/training/' in p for p in problems), problems)


class UnpublishedHealthForwarder(unittest.TestCase):
    """spec: /health/forwarder is whisper-server's check for sync-api and is never published. A public request
    for it must not reach whisper-server. Today it falls to the web-fe catch-all; no location may forward it to
    whisper-server."""

    def test_a_public_forwarder_health_request_does_not_reach_whisper_server(self):
        code, err, config, training = render()
        self.assertEqual(0, code, err)
        self.assertEqual([], unpublished_problems(config, training))

    def test_today_it_falls_to_the_web_fe_catch_all(self):
        code, err, config, training = render()
        self.assertEqual(0, code, err)
        self.assertEqual(('/', ('forward', 'web-fe')),
                         resolve(locations(config, training), '/health/forwarder'))

    def test_a_control_forwarding_it_to_whisper_server_by_an_exact_location_fails(self):
        real = read_template()
        sample = real.replace(
            'location / {',
            'location = /health/forwarder {\n'
            '            proxy_pass http://${BREAKER_PROXY_WHISPER_UPSTREAM}/health/forwarder;\n'
            '        }\n\n'
            '        location / {', 1)
        self.assertNotEqual(real, sample, 'the one edit must change the template')
        code, err, config, training = render(template_text=sample)
        self.assertEqual(0, code, err)
        problems = unpublished_problems(config, training)
        self.assertTrue(problems, 'the mutated template must report a problem')
        self.assertIn('/health/forwarder', '\n'.join(problems))

    def test_a_control_moving_the_catch_all_to_whisper_server_fails(self):
        real = read_template()
        sample = real.replace(
            'location / {\n            proxy_pass http://${BREAKER_PROXY_WEB_FE_UPSTREAM};',
            'location / {\n            proxy_pass http://${BREAKER_PROXY_WHISPER_UPSTREAM};', 1)
        self.assertNotEqual(real, sample, 'the one edit must change the template')
        code, err, config, training = render(template_text=sample)
        self.assertEqual(0, code, err)
        problems = unpublished_problems(config, training)
        self.assertTrue(problems, 'the mutated template must report a problem')
        self.assertIn('/health/forwarder', '\n'.join(problems))


if __name__ == '__main__':
    unittest.main()
