"""Pins for the training health answer on the proxy (ADR-055).

GET /health/training is an exact-match location. With the stack's training switch on it
forwards to training's own /health, and a down training upstream gets the same fixed 503 JSON
as /v1/training/. With the switch off, unset or empty, the proxy answers 404 itself and
connects to nothing.

The tests run the real entrypoint in a temporary folder, read the rendered nginx config and the
rendered health snippet, and resolve request paths the way nginx does for this config: an exact
(=) location first, then the longest prefix. No nginx and no container runs here.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p 'test_proxy_training_health.py'
"""
import os
import shutil
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

from test_proxy_routes import (  # noqa: E402
    ASSETS, ENTRYPOINT, IMAGE_DIR, PROXY_PORT, TRAINING_ON, TRAINING_UPSTREAM,
    UPSTREAMS, header_problems, locations, resolve, target)

ROUTE = '/health/training'
HEALTH_NAME = 'training-health.conf'
HEALTH_INCLUDE = 'include /var/lib/nginx/%s;' % HEALTH_NAME
TRAINING_HOST = TRAINING_UPSTREAM.split(':')[0]
TRAINING_OFF = {'BREAKER_PROXY_TRAINING': 'off',
                'BREAKER_PROXY_TRAINING_UPSTREAM': TRAINING_UPSTREAM}
LOG_FORMAT = ("log_format breaker '$remote_addr [$time_iso8601] \"$request_method $uri\" "
              "$status $body_bytes_sent $request_time';")
NEIGHBOURS = ('/health/training/', '/health/training/x', '/health/trainingx',
              '/health/Training', '/health/training/../internal/v1/token/peek')


def _read(path):
    if not os.path.exists(path):
        return None
    with open(path, encoding='utf-8') as handle:
        return handle.read()


def render(env_extra=None, drop=()):
    """Run the real entrypoint in a temporary folder, as the route tests do, and also keep
    the training health snippet it renders. The nginx config returned has the snippet in
    place of its include, so the locations can be resolved. Keys: code, err, config,
    health (None when the entrypoint did not write it), training, locs."""
    work = tempfile.mkdtemp(prefix='proxy-health-')
    try:
        assets = os.path.join(work, 'assets')
        run_dir = os.path.join(work, 'run')
        os.mkdir(assets)
        os.mkdir(run_dir)
        for name in ASSETS:
            shutil.copy(os.path.join(IMAGE_DIR, name), os.path.join(assets, name))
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
        out = {'code': result.returncode, 'err': result.stderr, 'config': None,
               'health': None, 'training': None, 'locs': None}
        if result.returncode == 0:
            config = _read(os.path.join(run_dir, 'nginx.conf'))
            training = _read(os.path.join(run_dir, 'training.conf'))
            health = _read(os.path.join(run_dir, HEALTH_NAME))
            inlined = config
            if health is not None:
                inlined = config.replace(HEALTH_INCLUDE, health)
            out.update(config=config, health=health, training=training,
                       locs=locations(inlined, training))
        return out
    finally:
        shutil.rmtree(work)


def named(locs):
    return dict((loc, body) for _, loc, body in locs)


class SwitchOn(unittest.TestCase):

    def setUp(self):
        self.out = render(TRAINING_ON)
        self.assertEqual(0, self.out['code'], self.out['err'])

    def test_the_health_path_is_an_exact_match_location(self):
        self.assertIn('location = %s {' % ROUTE, self.out['config'])

    def test_on_forwards_the_health_path_to_the_training_health_answer(self):
        self.assertIsNotNone(self.out['health'],
                             'the entrypoint did not write %s' % HEALTH_NAME)
        self.assertIn('proxy_pass http://%s/health;' % TRAINING_UPSTREAM, self.out['health'])
        loc, got = resolve(self.out['locs'], ROUTE)
        self.assertEqual(ROUTE, loc)
        self.assertEqual(('forward', 'training'), got)

    def test_a_down_training_upstream_answers_the_same_fixed_503(self):
        self.assertIsNotNone(self.out['health'],
                             'the entrypoint did not write %s' % HEALTH_NAME)
        self.assertIn('error_page 502 504 = @training_down;', self.out['health'])
        fallback = named(self.out['locs']).get('@training_down', '')
        self.assertIn('{"error":"training_not_running"}', fallback)
        self.assertEqual(('return', 503), target(fallback))


class SwitchOff(unittest.TestCase):

    def setUp(self):
        self.out = render(TRAINING_OFF)
        self.assertEqual(0, self.out['code'], self.out['err'])

    def test_off_answers_404_from_the_proxy_itself(self):
        loc, got = resolve(self.out['locs'], ROUTE)
        self.assertEqual(ROUTE, loc)
        self.assertEqual(('return', 404), got)
        self.assertIsNotNone(self.out['health'],
                             'the entrypoint did not write %s' % HEALTH_NAME)
        self.assertEqual('return 404;', self.out['health'].strip())

    def test_off_forwards_nothing_and_names_no_training_upstream(self):
        self.assertIsNotNone(self.out['health'],
                             'the entrypoint did not write %s' % HEALTH_NAME)
        self.assertNotIn('proxy_pass', self.out['health'])
        for text in (self.out['config'], self.out['health'], self.out['training']):
            self.assertNotIn(TRAINING_HOST, text)

    def test_unset_and_empty_render_the_same_health_answer_as_off(self):
        self.assertIsNotNone(self.out['health'],
                             'the entrypoint did not write %s' % HEALTH_NAME)
        unset = render({'BREAKER_PROXY_TRAINING_UPSTREAM': TRAINING_UPSTREAM},
                       drop=('BREAKER_PROXY_TRAINING',))
        empty = render({'BREAKER_PROXY_TRAINING': '',
                        'BREAKER_PROXY_TRAINING_UPSTREAM': TRAINING_UPSTREAM})
        self.assertEqual(0, unset['code'], unset['err'])
        self.assertEqual(0, empty['code'], empty['err'])
        self.assertEqual(self.out['health'], unset['health'])
        self.assertEqual(self.out['health'], empty['health'])


class HostilePaths(unittest.TestCase):
    """Neighbours of the health path, and the query string, in both configs."""

    SWITCHES = (('on', TRAINING_ON), ('off', TRAINING_OFF))

    def _locations(self, env):
        out = render(env)
        self.assertEqual(0, out['code'], out['err'])
        return out['locs']

    def test_neighbours_of_the_health_path_still_reach_web_fe(self):
        for label, env in self.SWITCHES:
            locs = self._locations(env)
            for path in NEIGHBOURS:
                with self.subTest(switch=label, path=path):
                    loc, got = resolve(locs, path)
                    self.assertEqual(('forward', 'web-fe'), got,
                                     '%s goes to %r through %r' % (path, got, loc))

    def test_the_query_string_is_not_part_of_the_match(self):
        # nginx matches the path without its query string, so this is the same request
        # as the health path itself.
        for label, env in self.SWITCHES:
            locs = self._locations(env)
            path_only = '/health/training?x=1'.split('?', 1)[0]
            with self.subTest(switch=label):
                self.assertEqual(ROUTE, resolve(locs, path_only)[0])
                self.assertEqual(resolve(locs, ROUTE), resolve(locs, path_only))

    def test_internal_stays_404_and_the_other_health_paths_are_unchanged(self):
        wanted = (('/internal/v1/token/peek', ('return', 404)),
                  ('/internal/v1/token/use', ('return', 404)),
                  ('/internal/', ('return', 404)),
                  ('/health', ('return', 200)),
                  ('/health/sync-api', ('forward', 'sync-api')),
                  ('/health/whisper-server', ('forward', 'whisper-server')),
                  ('/health/web-fe', ('forward', 'web-fe')))
        for label, env in self.SWITCHES:
            locs = self._locations(env)
            for path, want in wanted:
                with self.subTest(switch=label, path=path):
                    self.assertEqual(want, resolve(locs, path)[1])


class RefusalsStillStop(unittest.TestCase):

    def test_a_bad_switch_value_stops_before_any_health_file(self):
        out = render({'BREAKER_PROXY_TRAINING': 'yes',
                      'BREAKER_PROXY_TRAINING_UPSTREAM': TRAINING_UPSTREAM})
        self.assertNotEqual(0, out['code'])
        self.assertIsNone(out['config'])
        self.assertIsNone(out['health'])
        self.assertIn('BREAKER_PROXY_TRAINING must be on or off', out['err'])

    def test_on_without_a_training_upstream_stops_before_any_health_file(self):
        out = render({'BREAKER_PROXY_TRAINING': 'on'},
                     drop=('BREAKER_PROXY_TRAINING_UPSTREAM',))
        self.assertNotEqual(0, out['code'])
        self.assertIsNone(out['config'])
        self.assertIsNone(out['health'])
        self.assertIn('BREAKER_PROXY_TRAINING_UPSTREAM is required', out['err'])


class AccessLogAndForwardedFor(unittest.TestCase):

    def test_the_access_log_and_forwarded_for_are_unchanged_with_the_switch_on_or_off(self):
        for env in (TRAINING_ON, TRAINING_OFF):
            out = render(env)
            self.assertEqual(0, out['code'], out['err'])
            self.assertEqual([], header_problems(out['config']))
            self.assertIn(LOG_FORMAT, out['config'])
            self.assertIn('access_log /dev/stdout breaker;', out['config'])
            self.assertIn('proxy_set_header X-Forwarded-For $remote_addr;', out['config'])


if __name__ == '__main__':
    unittest.main()
