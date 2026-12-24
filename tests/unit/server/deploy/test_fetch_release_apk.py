"""Unit tests for scripts/fetch-release-apk.sh and its helper fetch-release-apk.py.

A small http server on 127.0.0.1, inside the test, serves the two release files, and a STUB
stands in for docker and zipalign. The zip files are made by the test. No real container,
no zipalign and no outside network is used. What the real zipalign does is not shown here.

Each test keeps its scratch folder: the product script deletes nothing and neither does the test.

Run: python3 -m pytest tests/unit/server/deploy/test_fetch_release_apk.py
"""
import base64
import hashlib
import http.server
import io
import os
import re
import secrets
import stat
import struct
import subprocess
import tempfile
import threading
import unittest
import zipfile

SCRIPTS = os.path.normpath(os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    '..', '..', '..', '..', 'server', 'modules', 'deploy', 'scripts'))
SCRIPT = os.path.join(SCRIPTS, 'fetch-release-apk.sh')
HELPER = os.path.join(SCRIPTS, 'fetch-release-apk.py')

TAG = 'app-v1.2.3.4'
NAME = 'breaker-1.2.3.4-unsigned.apk'
ASSET = 'assets/update_keys.txt'
PAGE = 4096
BIG_PAGE = 16384
# the largest APK the app's updater downloads
PHONE_LIMIT = 268435456
# what a fetch over http says on stderr; the server of these tests has an http address
HTTP_LINE = ('The app release is fetched over plain http; anyone on the network path could swap it '
             'before this server signs it. Use an https address to prevent that.\n')

# `<stub> run ... IMAGE zipalign ARGS`: records argv, then copies in.apk to out.apk, which is what
# zipalign does with a file whose entries all sit right. STUB_MODE picks a fault.
STUB = r'''#!/bin/sh
n=1
while [ -e "$STUB_DIR/run$n.argv" ]; do n=$((n+1)); done
for a in "$@"; do printf '%s\n' "$a" >> "$STUB_DIR/run$n.argv"; done
io=""; check=0
while [ $# -gt 0 ]; do
    case "$1" in
        -v) io="${2%:/work}"; io="${io%:/work:ro}"; shift ;;
        -c) check=1 ;;
    esac
    shift
done
echo "stub noise on stdout"; echo "stub noise on stderr" >&2
if [ "$check" = 1 ]; then
    [ "$STUB_MODE" = check-fails ] && exit 1
    exit 0
fi
case "$STUB_MODE" in
    align-fails) exit 1 ;;
    no-output) exit 0 ;;
    swaps) cp "$STUB_SWAP" "$io/out.apk"; exit 0 ;;
esac
cp "$io/in.apk" "$io/out.apk"
'''


def make_apk(entries=None, extra=()):
    """An APK-like zip: stored entries sit on 4 bytes, stored .so files on 16384 bytes."""
    if entries is None:
        entries = [
            ('AndroidManifest.xml', b'<manifest/>' * 30, True),
            ('resources.arsc', b'table' * 33, False),
            ('lib/arm64-v8a/libone.so', b'\x7fELF' + b'code' * 501, False),
            ('assets/note.bin', b'abc', False),
            ('classes.dex', b'dex\n' * 200, True),
        ]
    out = io.BytesIO()
    with zipfile.ZipFile(out, 'w') as z:
        for name, data, squeeze in list(entries) + list(extra):
            info = zipfile.ZipInfo(name, (1981, 1, 1, 1, 1, 2))
            info.compress_type = zipfile.ZIP_DEFLATED if squeeze else zipfile.ZIP_STORED
            if not squeeze:
                unit = BIG_PAGE if name.endswith('.so') else 4
                start = out.tell() + 30 + len(name.encode())
                pad = -start % unit
                if 0 < pad < 4:
                    pad += unit
                if pad:
                    info.extra = struct.pack('<HH', 0xD935, pad - 4) + b'\0' * (pad - 4)
            z.writestr(info, data)
    return out.getvalue()


def raw_entries(blob):
    """name -> (data offset, method, raw bytes as they lie in the file), and the order of names."""
    res = {}
    with zipfile.ZipFile(io.BytesIO(blob)) as z:
        for i in z.infolist():
            n, x = struct.unpack('<HH', blob[i.header_offset + 26:i.header_offset + 30])
            at = i.header_offset + 30 + n + x
            res[i.filename] = (at, i.compress_type, blob[at:at + i.compress_size])
    return res


def add_signing_block(blob):
    end = blob.rindex(b'PK\x05\x06')
    start = struct.unpack('<I', blob[end + 16:end + 20])[0]
    body = b'\0' * 32
    size = struct.pack('<Q', len(body) + 24)
    block = size + body + size + b'APK Sig Block 42'
    tail = bytearray(blob[end:])
    tail[16:20] = struct.pack('<I', start + len(block))
    return blob[:start] + block + blob[start:end] + bytes(tail)


def app_reads(text):
    """The rule of the app's own key list reader: any bad line empties the list."""
    keys = []
    for raw in text.split('\n'):
        line = raw.strip()
        if not line or line.startswith('#'):
            continue
        try:
            key = base64.b64decode(line, validate=True)
        except ValueError:
            return []
        if len(key) != 32 or base64.b64encode(key).decode() != line:
            return []
        keys.append(key)
    return keys


class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        srv = self.server
        srv.asked.append(self.path)
        answer = srv.answers.get(self.path)
        if answer is None:
            self.send_error(404)
            return
        kind, value = answer
        if kind == 'status':
            self.send_error(value)
        elif kind == 'redirect':
            self.send_response(302)
            self.send_header('Location', value)
            self.send_header('Content-Length', '0')
            self.end_headers()
        elif kind == 'claims':
            self.send_response(200)
            self.send_header('Content-Length', str(value))
            self.end_headers()
        elif kind == 'no-length':
            self.send_response(200)
            self.end_headers()
            self.wfile.write(value)
        elif kind == 'short':
            self.send_response(200)
            self.send_header('Content-Length', str(len(value) + 10))
            self.end_headers()
            self.wfile.write(value)
        elif kind == 'drip':
            self.send_response(200)
            self.send_header('Content-Length', '100000')
            self.end_headers()
            for _ in range(100):
                if srv.stop.wait(0.2):
                    return
                try:
                    self.wfile.write(b'x')
                except OSError:
                    return
        else:
            self.send_response(200)
            self.send_header('Content-Length', str(len(value)))
            self.end_headers()
            self.wfile.write(value)


class FetchCase(unittest.TestCase):
    def setUp(self):
        self.root = tempfile.mkdtemp(prefix='fetchapk-test-')
        self.rec = os.path.join(self.root, 'rec')
        self.out = os.path.join(self.root, 'out')
        os.mkdir(self.rec)
        stub = os.path.join(self.root, 'fakedocker')
        with open(stub, 'w') as fh:
            fh.write(STUB)
        os.chmod(stub, 0o755)
        self.stub = stub
        self.key = secrets.token_bytes(32)
        self.keys = self.put('update_keys.txt', base64.b64encode(self.key) + b'\n')
        self.server = self.serve()
        self.base = 'http://127.0.0.1:%d/rel' % self.server.server_port
        self.apk = make_apk()
        self.publish(self.apk)

    def serve(self):
        server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        server.daemon_threads = True
        server.answers, server.asked, server.stop = {}, [], threading.Event()
        threading.Thread(target=server.serve_forever, kwargs={'poll_interval': 0.05}, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        self.addCleanup(server.stop.set)
        return server

    def put(self, name, data):
        path = os.path.join(self.root, name)
        with open(path, 'wb') as fh:
            fh.write(data)
        return path

    def url(self, name):
        return '/rel/%s/%s' % (TAG, name)

    def sums(self, data):
        return ('%s  %s\n' % (hashlib.sha256(data).hexdigest(), NAME)).encode()

    def publish(self, apk, sums=None):
        self.server.answers[self.url(NAME)] = ('body', apk)
        self.server.answers[self.url('SHA256SUMS')] = ('body', self.sums(apk) if sums is None else sums)

    def run_script(self, mode='', extra_env=None, **over):
        a = {'--tag': TAG, '--release-base': self.base, '--keys': self.keys,
             '--out-dir': self.out, '--docker-bin': self.stub}
        a.update({'--' + k.replace('_', '-'): v for k, v in over.items()})
        args = [x for k, v in a.items() if v is not None for x in (k, v)]
        env = {'PATH': '/usr/bin:/bin', 'STUB_DIR': self.rec, 'STUB_MODE': mode}
        env.update(extra_env or {})
        return subprocess.run(['sh', SCRIPT] + args, env=env, capture_output=True, text=True, timeout=60)

    def runs(self):
        res = []
        for name in sorted(os.listdir(self.rec)):
            with open(os.path.join(self.rec, name)) as fh:
                res.append(fh.read().split('\n')[:-1])
        return res

    def target(self):
        return os.path.join(self.out, NAME)

    def refused(self, res, reason, code=1):
        self.assertEqual(res.returncode, code, res.stderr)
        self.assertEqual(res.stderr, 'fetch-release-apk.sh: refused: %s\n' % reason)
        self.assertEqual(res.stdout, '')
        self.assertFalse(os.path.lexists(self.target()))


class GoodWayTest(FetchCase):
    def test_prints_the_path_and_the_app_reads_the_stamped_key(self):
        res = self.run_script()
        self.assertEqual((res.returncode, res.stderr), (0, HTTP_LINE))
        self.assertEqual(res.stdout, self.target() + '\n')
        self.assertEqual(stat.S_IMODE(os.stat(self.target()).st_mode), 0o644)
        with zipfile.ZipFile(self.target()) as z:
            self.assertIsNone(z.testzip())
            self.assertEqual(z.getinfo(ASSET).compress_type, zipfile.ZIP_STORED)
            self.assertEqual(app_reads(z.read(ASSET).decode()), [self.key])

    def test_the_stamped_file_is_the_key_file_byte_for_byte(self):
        text = b'# the key of this server\r\n\n' + base64.b64encode(self.key) + b'\r\n'
        self.assertEqual(self.run_script(keys=self.put('k2', text)).returncode, 0)
        with zipfile.ZipFile(self.target()) as z:
            self.assertEqual(z.read(ASSET), text)
            self.assertEqual(app_reads(z.read(ASSET).decode()), [self.key])

    def test_every_other_entry_keeps_its_bytes_its_place_and_its_method(self):
        self.assertEqual(self.run_script().returncode, 0)
        with open(self.target(), 'rb') as fh:
            after = raw_entries(fh.read())
        before = raw_entries(self.apk)
        self.assertEqual(list(after), list(before) + [ASSET])
        for name in before:
            self.assertEqual(after[name], before[name], name)
        self.assertEqual(after[ASSET][0] % 4, 0)
        self.assertEqual(after['resources.arsc'][0] % 4, 0)
        self.assertEqual(after['lib/arm64-v8a/libone.so'][0] % BIG_PAGE, 0)

    def test_the_two_container_calls(self):
        self.assertEqual(self.run_script(signer_image='some-signer:7').returncode, 0)
        part = self.target() + '.part'
        head = ['run', '--rm', '--pull=never', '--network', 'none', '--memory', '512m',
                '--memory-swap', '512m', '--pids-limit', '256',
                '--user', '%d:%d' % (os.getuid(), os.getgid()), '-v']
        self.assertEqual(self.runs(), [
            head + [part + ':/work', 'some-signer:7', 'zipalign', '-f', '-p', '4', '/work/in.apk', '/work/out.apk'],
            head + [part + ':/work:ro', 'some-signer:7', 'zipalign', '-c', '-p', '4', '/work/out.apk'],
        ])

    def test_the_default_image(self):
        self.assertEqual(self.run_script().returncode, 0)
        self.assertIn('breaker-apk-signer:1', self.runs()[0])

    def test_a_part_folder_of_a_run_cut_short_is_kept_aside(self):
        for n in ('.part', '.part.1'):
            os.makedirs(self.target() + n)
            with open(os.path.join(self.target() + n, 'in.apk'), 'w') as fh:
                fh.write('left' + n)
        self.assertEqual(self.run_script().returncode, 0)
        for n, first in (('.part.1', '.part.1'), ('.part.2', '.part')):
            with open(os.path.join(self.target() + n, 'in.apk')) as fh:
                self.assertEqual(fh.read(), 'left' + first)

    def test_a_redirect_to_the_same_host_is_followed(self):
        self.server.answers['/moved'] = ('body', self.apk)
        self.server.answers[self.url(NAME)] = ('redirect', '/moved')
        self.assertEqual(self.run_script().returncode, 0)

    def test_other_lines_in_the_sums_file_do_no_harm(self):
        self.publish(self.apk, b'0' * 64 + b'  other.zip\n' + self.sums(self.apk))
        self.assertEqual(self.run_script().returncode, 0)


class ChecksumTest(FetchCase):
    def test_a_changed_byte_is_refused_before_any_container(self):
        bad = bytearray(self.apk)
        bad[len(bad) // 2] ^= 1
        self.publish(bytes(bad), self.sums(self.apk))
        self.refused(self.run_script(), 'the checksum does not match')
        self.assertEqual(self.runs(), [])

    def test_no_line_for_the_name(self):
        line = 'no checksum line for the release file'
        digest = hashlib.sha256(self.apk).hexdigest().encode()
        for sums in (b'', digest + b'  breaker-1.2.3.5-unsigned.apk\n', digest + b'  ./' + NAME.encode() + b'\n',
                     digest + b'  ' + NAME.encode() + b'.zip\n'):
            with self.subTest(sums=sums[64:]):
                self.publish(self.apk, sums)
                self.refused(self.run_script(), line)

    def test_two_lines_for_the_name(self):
        self.publish(self.apk, self.sums(self.apk) + self.sums(b'x'))
        self.refused(self.run_script(), 'more than one checksum line for the release file')

    def test_a_line_that_is_no_checksum_line(self):
        self.publish(self.apk, self.sums(self.apk) + b'<html>\n')
        self.refused(self.run_script(), 'SHA256SUMS is not a list of checksums')


class DownloadTest(FetchCase):
    def helper(self, *args):
        fresh = tempfile.mkdtemp(dir=self.root)
        apk = os.path.join(fresh, 'h.apk')
        sums = os.path.join(fresh, 'h.sums')
        return subprocess.run(['python3', '-I', HELPER, 'fetch', '--url', self.base + '/' + TAG, '--name', NAME,
                               '--apk', apk, '--sums', sums] + list(args),
                              env={'PATH': '/usr/bin:/bin'}, capture_output=True, text=True, timeout=30)

    def test_404_of_each_file_is_exit_4(self):
        for name in (NAME, 'SHA256SUMS'):
            with self.subTest(name=name):
                self.publish(self.apk)
                del self.server.answers[self.url(name)]
                self.refused(self.run_script(), 'the release or one of its two files is not there', 4)

    def test_another_http_fault_is_exit_1(self):
        for status in (403, 410, 500):
            with self.subTest(status=status):
                self.server.answers[self.url(NAME)] = ('status', status)
                self.refused(self.run_script(), 'the download failed')

    def test_no_server_is_exit_1(self):
        gone = self.serve()
        base = 'http://127.0.0.1:%d/rel' % gone.server_port
        gone.shutdown()
        gone.server_close()
        self.refused(self.run_script(release_base=base), 'the download failed')

    def test_a_download_cut_short(self):
        self.server.answers[self.url(NAME)] = ('short', self.apk)
        self.refused(self.run_script(), 'the download failed')

    def test_a_length_over_the_limit(self):
        for name, size in ((NAME, PHONE_LIMIT + 1), ('SHA256SUMS', 65537)):
            with self.subTest(name=name):
                self.publish(self.apk)
                self.server.answers[self.url(name)] = ('claims', size)
                self.refused(self.run_script(), 'the download is too large')

    def test_a_length_the_phone_takes_is_not_too_large(self):
        self.server.answers[self.url(NAME)] = ('claims', PHONE_LIMIT)
        self.refused(self.run_script(), 'the download failed')

    def test_a_body_over_the_limit_without_a_length(self):
        self.server.answers[self.url(NAME)] = ('no-length', self.apk)
        res = self.helper('--max-bytes', str(len(self.apk) - 1))
        self.assertEqual((res.returncode, res.stderr),
                         (1, 'fetch-release-apk.sh: refused: the download is too large\n'))
        self.assertEqual(self.helper('--max-bytes', str(len(self.apk))).returncode, 0)

    def test_a_server_that_drips_is_cut_off_by_the_whole_time_limit(self):
        self.server.answers[self.url(NAME)] = ('drip', None)
        res = self.helper('--seconds', '1')
        self.assertEqual((res.returncode, res.stderr),
                         (1, 'fetch-release-apk.sh: refused: the download took too long\n'))

    def test_a_redirect_to_http_on_another_host_is_not_followed(self):
        other = self.serve()
        other.answers['/x'] = ('body', self.apk)
        self.server.answers[self.url(NAME)] = ('redirect', 'http://127.0.0.1:%d/x' % other.server_port)
        self.refused(self.run_script(), 'the download leads to an address that is not allowed')
        self.assertEqual(other.asked, [])

    def test_a_redirect_to_another_scheme_is_not_followed(self):
        for where in ('ftp://127.0.0.1/x', 'file:///etc/hostname'):
            with self.subTest(where=where):
                self.server.answers[self.url(NAME)] = ('redirect', where)
                self.refused(self.run_script(), 'the download leads to an address that is not allowed')


class ProbeTest(FetchCase):
    """--probe asks for the two files and makes nothing."""

    def ask(self, *more):
        return subprocess.run(['sh', SCRIPT, '--tag', TAG, '--release-base', self.base, '--probe'] + list(more),
                              env={'PATH': '/usr/bin:/bin'}, capture_output=True, text=True, timeout=60)

    def test_two_files_that_are_there(self):
        res = self.ask()
        self.assertEqual((res.returncode, res.stdout, res.stderr), (0, '', ''))
        self.assertEqual(self.server.asked, [self.url('SHA256SUMS'), self.url(NAME)])
        self.assertFalse(os.path.exists(self.out))

    def test_a_file_that_is_missing_is_exit_4(self):
        for name in (NAME, 'SHA256SUMS'):
            with self.subTest(name=name):
                self.publish(self.apk)
                del self.server.answers[self.url(name)]
                self.refused(self.ask(), 'the release or one of its two files is not there', 4)

    def test_a_server_fault_is_exit_1(self):
        self.server.answers[self.url(NAME)] = ('status', 500)
        self.refused(self.ask(), 'the download failed')

    def test_it_goes_with_the_tag_and_the_address_alone(self):
        for more in (('--keys', self.keys), ('--out-dir', self.out)):
            with self.subTest(more=more[0]):
                self.assertEqual(self.ask(*more).returncode, 2)
        self.assertEqual(self.server.asked, [])


class ArchiveTest(FetchCase):
    def refuses(self, apk, reason):
        self.publish(apk)
        self.refused(self.run_script(), reason)
        self.assertEqual(self.runs(), [])

    def test_a_stamped_apk(self):
        self.refuses(make_apk(extra=[(ASSET, b'k', False)]), 'the APK holds an update key list')

    def test_a_signed_apk(self):
        for name in ('META-INF/CERT.RSA', 'META-INF/CERT.SF', 'META-INF/X.EC', 'META-INF/x.dsa'):
            with self.subTest(name=name):
                self.refuses(make_apk(extra=[(name, b's', True)]), 'the APK is signed')

    def test_a_signing_block(self):
        blob = add_signing_block(self.apk)
        self.assertEqual(len(raw_entries(blob)), 5)
        self.refuses(blob, 'the APK is signed')

    def test_other_meta_inf_files_are_no_signature(self):
        self.publish(make_apk(extra=[('META-INF/services/a.b', b's', True)]))
        self.assertEqual(self.run_script().returncode, 0)

    def test_a_double_name(self):
        twin = make_apk(extra=[('assets/nota.bin', b'xyz', False)]).replace(b'assets/nota.bin', b'assets/note.bin')
        self.refuses(twin, 'the APK holds one name twice')

    def test_a_local_name_that_differs_from_the_list(self):
        blob = self.apk.replace(b'assets/note.bin', b'assets/nota.bin', 1)
        self.refuses(blob, 'the APK is not a readable zip archive')

    def test_no_zip(self):
        for blob in (b'PK\x03\x04' + b'x' * 99, b'<html></html>', self.apk[:-30], self.apk + b'tail', b'x' + self.apk):
            with self.subTest(head=blob[:8], size=len(blob)):
                self.refuses(blob, 'the APK is not a readable zip archive')

    def test_entries_that_lie_over_each_other(self):
        # one local header inside the data of another entry
        inner = b'PK\x03\x04' + struct.pack('<5H3L2H', 10, 0, 0, 0, 0x21, 0, 3, 3, 1, 0) + b'b' + b'xyz'
        data = b'1' + inner
        first = b'PK\x03\x04' + struct.pack('<5H3L2H', 10, 0, 0, 0, 0x21, 0, len(data), len(data), 1, 0) + b'a' + data
        rows = b''
        for name, size, at in ((b'a', len(data), 0), (b'b', 3, 32)):
            rows += (b'PK\x01\x02' + struct.pack('<6H3L5H2L', 10, 10, 0, 0, 0, 0x21, 0, size, size, 1, 0, 0, 0, 0, 0, at)
                     + name)
        blob = first + rows + b'PK\x05\x06' + struct.pack('<4H2LH', 0, 0, 2, 2, len(rows), len(first), 0)
        self.assertEqual(first[32:36], b'PK\x03\x04')
        self.refuses(blob, 'the APK is not a readable zip archive')

    def test_a_stored_entry_off_its_place(self):
        reason = 'a stored entry of the APK is not aligned'
        for name in ('resources.arsc', 'lib/arm64-v8a/libone.so'):
            with self.subTest(name=name):
                out = io.BytesIO()
                with zipfile.ZipFile(out, 'w') as z:
                    pad = (-(30 + len(name)) % 4) + (1 if name.endswith('arsc') else 4)
                    info = zipfile.ZipInfo(name)
                    info.extra = b'\0' * pad if pad < 4 else struct.pack('<HH', 0xD935, pad - 4) + b'\0' * (pad - 4)
                    z.writestr(info, b'data')
                self.refuses(out.getvalue(), reason)


class AlignToolTest(FetchCase):
    def test_faults_of_the_tool(self):
        for mode, reason in (('align-fails', 'the alignment failed'), ('no-output', 'the alignment failed'),
                             ('check-fails', 'the alignment check failed')):
            with self.subTest(mode=mode):
                self.refused(self.run_script(mode), reason)

    def test_an_output_that_differs_is_refused(self):
        entries = [('AndroidManifest.xml', b'<manifest/>' * 30, True), ('resources.arsc', b'table' * 33, False)]
        self.publish(make_apk(entries))
        with open(self.keys, 'rb') as fh:
            stamp = (ASSET, fh.read(), False)
        other_key = (ASSET, base64.b64encode(secrets.token_bytes(32)) + b'\n', False)
        cases = {
            'changed': [entries[0], ('resources.arsc', b'tablE' * 33, False), stamp],
            'missing': [entries[0], stamp],
            'added': entries + [('more', b'm', False), stamp],
            'squeezed': [entries[0], ('resources.arsc', b'table' * 33, True), stamp],
            'other key': entries + [other_key],
            'other order': [entries[1], entries[0], stamp],
        }
        for what, items in cases.items():
            with self.subTest(what=what):
                swap = self.put('swap.apk', make_apk(items))
                self.refused(self.run_script('swaps', {'STUB_SWAP': swap}),
                             'the aligned APK does not match the stamped APK')
        flagged = make_apk(entries + [stamp])
        at = flagged.index(b'PK\x01\x02') + 8
        with self.subTest(what='other flags'):
            swap = self.put('swap.apk', flagged[:at] + b'\x00\x08' + flagged[at + 2:])
            self.refused(self.run_script('swaps', {'STUB_SWAP': swap}),
                         'the aligned APK does not match the stamped APK')
        swap = self.put('swap.apk', make_apk(entries + [stamp]))
        self.assertEqual(self.run_script('swaps', {'STUB_SWAP': swap}).returncode, 0)

    def test_a_library_that_loses_its_large_page_is_refused(self):
        lib = ('lib/arm64-v8a/libone.so', b'\x7fELF', False)
        self.publish(make_apk([lib]))
        with open(self.keys, 'rb') as fh:
            stamp = (ASSET, fh.read(), False)
        out = io.BytesIO()
        with zipfile.ZipFile(out, 'w') as z:
            for (name, data, _), unit in ((lib, PAGE), (stamp, 4)):
                info = zipfile.ZipInfo(name)
                pad = -(out.tell() + 30 + len(name)) % unit
                pad += unit if 0 < pad < 4 else 0
                info.extra = struct.pack('<HH', 0xD935, pad - 4) + b'\0' * (pad - 4) if pad else b''
                z.writestr(info, data)
        swap = self.put('swap.apk', out.getvalue())
        self.assertEqual(raw_entries(out.getvalue())[lib[0]][0], PAGE)
        self.refused(self.run_script('swaps', {'STUB_SWAP': swap}), 'the aligned APK does not match the stamped APK')


class ArgumentTest(FetchCase):
    def test_usage_errors(self):
        for over in ({'tag': None}, {'release_base': None}, {'keys': None}, {'out_dir': None}, {'tag': ''},
                     {'nonsense': 'x'}):
            with self.subTest(over=over):
                res = self.run_script(**over)
                self.assertEqual((res.returncode, res.stdout), (2, ''))
                self.assertTrue(res.stderr.startswith('fetch-release-apk.sh: '), res.stderr)
                self.assertNotIn('refused', res.stderr)
        res = subprocess.run(['sh', SCRIPT, '--tag'], capture_output=True, text=True, timeout=60)
        self.assertEqual(res.returncode, 2)
        self.assertEqual(self.server.asked, [])

    def test_a_tag_of_another_form(self):
        for tag in ('v1.2.3.4', 'app-v1.2.3', 'app-v1.2.3.4.5', 'app-v1.2.3.4x', 'app-v1..3.4', 'app-v1.2.3.4\n5',
                    'app-v../1.2.3.4', 'app-v1.2.3.1234567890', 'app-v1.2.3.*'):
            with self.subTest(tag=tag):
                self.refused(self.run_script(tag=tag), 'the tag is not of the form app-vA.B.C.D')
        self.assertEqual(self.server.asked, [])

    def test_a_release_base_of_another_form(self):
        for base in ('ftp://127.0.0.1/x', 'file:///tmp', '127.0.0.1/x', 'http://', 'http://u:p@127.0.0.1/x',
                     self.base + '?a=b', self.base + '#x', self.base + ' x', self.base + '\n'):
            with self.subTest(base=base):
                self.refused(self.run_script(release_base=base), 'the release base is not a plain http or https address')
        self.assertEqual(self.server.asked, [])

    def test_a_key_file_the_app_would_not_read(self):
        good = base64.b64encode(self.key)
        for what, text in {'empty': b'', 'only a comment': b'# x\n', 'short': base64.b64encode(b'x' * 31),
                           'no base64': b'hello\n', 'one bad line': good + b'\nbad\n', 'inner space': good[:9] + b' ' + good[9:],
                           'mark': b'\xef\xbb\xbf' + good, 'large': b'# ' + b'x' * 70000 + b'\n' + good}.items():
            with self.subTest(what=what):
                self.assertEqual(app_reads(text.decode()) if what != 'large' else [], [])
                self.refused(self.run_script(keys=self.put('k', text)), 'the key file is not a list of update keys')
        self.assertEqual(self.server.asked, [])

    def test_a_key_file_that_is_no_plain_file(self):
        link = os.path.join(self.root, 'link')
        os.symlink(self.keys, link)
        for path in (link, self.root, os.path.join(self.root, 'none')):
            with self.subTest(path=path):
                self.refused(self.run_script(keys=path), 'the key file is not a regular file')

    def test_an_output_that_is_there_stays(self):
        os.mkdir(self.out)
        with open(self.target(), 'w') as fh:
            fh.write('mine')
        res = self.run_script()
        self.assertEqual((res.returncode, res.stderr), (1, 'fetch-release-apk.sh: refused: the output file exists\n'))
        with open(self.target()) as fh:
            self.assertEqual(fh.read(), 'mine')
        self.assertEqual(self.server.asked, [])

    def test_no_docker(self):
        self.refused(self.run_script(docker_bin='no-such-docker'), 'docker is not available')
        self.assertEqual(self.server.asked, [])

    def test_an_output_folder_docker_cannot_mount(self):
        self.refused(self.run_script(out_dir=os.path.join(self.root, 'a:b')), 'output directory path is not usable')


class SourceTest(unittest.TestCase):
    def test_nothing_is_deleted(self):
        for path in (SCRIPT, HELPER):
            with open(path) as fh:
                text = fh.read()
            self.assertIsNone(re.search(r'(?<!-)\brm\b|rmdir|unlink|rmtree|os\.remove|truncate', text), path)


if __name__ == '__main__':
    unittest.main()
