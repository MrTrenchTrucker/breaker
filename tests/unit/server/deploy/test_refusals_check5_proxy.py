"""Check 5 of the refusals proof script: the proxy-only route.

PASS only on a 404 whose body is not a JSON object (the proxy's own page). A 404 with a JSON
object body came from another layer and FAILs; a 403 FAILs; any other status FAILs. Each test
drives check_5 in process against a canned HTTP answer on loopback, one request per answer.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_check5_proxy.py
"""
import contextlib
import http.server
import io
import os
import sys
import threading
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from test_refusals_script_proof import SCRIPT  # noqa: E402

sys.path.insert(0, os.path.dirname(SCRIPT))
import prove_refusals_e2e as e2e  # noqa: E402

HTML_404 = '<html><head><title>404 Not Found</title></head><body>nginx</body></html>'
JSON_404 = '{"error":"not_found","message":"No such route"}'


def answer(status, body, content_type='text/html'):
    """A one-thread HTTP server that answers every GET with the given status and body."""
    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            data = body.encode('utf-8')
            self.send_response(status)
            self.send_header('Content-Type', content_type)
            self.send_header('Content-Length', str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def log_message(self, fmt, *args):
            pass

    server = http.server.HTTPServer(('127.0.0.1', 0), Handler)
    thread = threading.Thread(target=server.serve_forever, kwargs={'poll_interval': 0.05},
                              daemon=True)
    thread.start()
    return server, 'http://127.0.0.1:%d' % server.server_address[1]


def check5_lines(status, body, content_type='text/html'):
    server, base = answer(status, body, content_type)
    try:
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            e2e.check_5(base)
    finally:
        server.shutdown()
        server.server_close()
    return [line for line in buf.getvalue().splitlines() if 'check 5' in line]


class ProxyOnlyRoute(unittest.TestCase):

    def test_a_404_with_the_proxy_html_page_passes(self):
        lines = check5_lines(404, HTML_404)
        self.assertEqual(len(lines), 1, msg=lines)
        self.assertTrue(lines[0].startswith('PASS check 5 '), msg=lines[0])

    def test_a_404_with_an_empty_body_passes(self):
        lines = check5_lines(404, '')
        self.assertEqual(len(lines), 1, msg=lines)
        self.assertTrue(lines[0].startswith('PASS check 5 '), msg=lines[0])

    def test_a_404_with_a_json_object_body_fails_as_answered_by_another_layer(self):
        lines = check5_lines(404, JSON_404, 'application/json')
        self.assertEqual(len(lines), 1, msg=lines)
        self.assertTrue(lines[0].startswith('FAIL check 5 '), msg=lines[0])
        self.assertIn('answered by another layer', lines[0])

    def test_a_403_fails_whatever_the_body_is(self):
        for body, content_type in ((HTML_404, 'text/html'), (JSON_404, 'application/json')):
            with self.subTest(body=content_type):
                lines = check5_lines(403, body, content_type)
                self.assertEqual(len(lines), 1, msg=lines)
                self.assertTrue(lines[0].startswith('FAIL check 5 '), msg=lines[0])

    def test_any_other_status_fails(self):
        for status in (200, 401, 500):
            with self.subTest(status=status):
                lines = check5_lines(status, HTML_404)
                self.assertEqual(len(lines), 1, msg=lines)
                self.assertTrue(lines[0].startswith('FAIL check 5 '), msg=lines[0])


if __name__ == '__main__':
    unittest.main()
