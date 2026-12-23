"""Unit tests for signer_stub.py, the stand-in for docker that does the signer image's work.

The stub is started as a program named docker, by itself and from the scripts that call it.
The zip files are made by the test. No container and no signing tool is started; the only
network is a small server on 127.0.0.1 inside one test.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_signer_stub.py'
"""
import base64
import functools
import hashlib
import http.server
import io
import os
import secrets
import shutil
import struct
import subprocess
import sys
import tempfile
import threading
import unittest
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import signer_stub  # noqa: E402

IMAGE = 'breaker-apk-signer:1'
BUILDER = 'breaker-android-builder:jdk25-api36-1'
SDK = '/opt/android-sdk/build-tools/36.0.0/apksigner'
NAME = 'breaker-1.2.3.4-unsigned.apk'


def find_scripts():
    """The deploy scripts: under the repository this file is in, or under a tree beside a parent."""
    at = HERE
    while at != os.path.dirname(at):
        for root in (at, os.path.join(at, 'tree')):
            found = os.path.join(root, 'server', 'modules', 'deploy', 'scripts')
            if os.path.isdir(found):
                return found
        at = os.path.dirname(at)
    return None


SCRIPTS = os.environ.get('SIGNER_STUB_SCRIPTS') or find_scripts()


def script(name):
    return os.path.join(SCRIPTS or '', name)


def make_apk(aligned=False, extra=(), manifest=True):
    """A small zip with stored, compressed and .so entries, one written with a data descriptor."""
    class NoSeek(io.BytesIO):
        def seekable(self):
            return False

        def seek(self, *_):
            raise io.UnsupportedOperation()

        def tell(self):
            raise io.UnsupportedOperation()

    entries = [('AndroidManifest.xml', b'<manifest/>' * 9, zipfile.ZIP_DEFLATED)] if manifest else []
    entries += [('resources.arsc', b'table' * 5, zipfile.ZIP_STORED),
                ('classes.dex', b'dex' * 40, zipfile.ZIP_DEFLATED),
                ('lib/arm64-v8a/libone.so', b'\x7fELF' + b'n' * 77, zipfile.ZIP_STORED),
                ('assets/odd.bin', b'x' * 7, zipfile.ZIP_STORED)]
    entries += [(name, data, zipfile.ZIP_STORED) for name, data in extra]
    out = NoSeek()
    with zipfile.ZipFile(out, 'w') as zf:
        for name, data, method in entries:
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.compress_type = method
            zf.writestr(info, data)
    data = out.getvalue()
    return signer_stub.align(signer_stub.Zip(data), True) if aligned else data


def content(data):
    with zipfile.ZipFile(io.BytesIO(data)) as zf:
        assert zf.testzip() is None
        return [(i.filename, i.compress_type, zf.read(i)) for i in zf.infolist()]


def data_offsets(data):
    """Name to offset of the data, read here from the local headers and not by the stub."""
    found = {}
    with zipfile.ZipFile(io.BytesIO(data)) as zf:
        for info in zf.infolist():
            names, extras = struct.unpack('<2H', data[info.header_offset + 26:info.header_offset + 30])
            found[info.filename] = info.header_offset + 30 + names + extras
    return found


class Base(unittest.TestCase):
    def setUp(self):
        self.root = tempfile.mkdtemp(prefix='signerstub-test-')
        self.addCleanup(shutil.rmtree, self.root, ignore_errors=True)
        self.bin, self.rec, self.keys, self.work, self.tmp = (
            os.path.join(self.root, n) for n in ('bin', 'rec', 'keys', 'work', 'tmp'))
        for folder in (self.bin, self.rec, self.keys, self.work, self.tmp):
            os.mkdir(folder, 0o700)
        self.docker = signer_stub.install(self.bin)
        self.pw = 'pw-' + secrets.token_hex(8)
        self.put(self.keys, 'pass', self.pw.encode() + b'\n')

    def put(self, folder, name, data, mode=0o600):
        path = os.path.join(folder, name)
        with open(path, 'wb') as fh:
            fh.write(data)
        os.chmod(path, mode)
        return path

    def get(self, folder, name):
        with open(os.path.join(folder, name), 'rb') as fh:
            return fh.read()

    def env(self, **more):
        found = {'PATH': self.bin + ':/usr/bin:/bin', 'TMPDIR': self.tmp, 'SIGNER_STUB_REC': self.rec,
                 'SIGNER_STUB_IMAGES': IMAGE + ',' + BUILDER, 'PYTHONDONTWRITEBYTECODE': '1'}
        found.update(more)
        return found

    def call(self, *args, **more):
        return subprocess.run([self.docker] + list(args), env=self.env(**more), stdin=subprocess.DEVNULL,
                              capture_output=True, text=True, timeout=30)

    def run_in(self, *tool, image=IMAGE, mounts=None, user=None, **more):
        args = ['run', '--rm', '--pull', 'never', '--network', 'none',
                '--user', user or '%d:%d' % (os.getuid(), os.getgid())]
        for mount in mounts or [self.keys + ':/ks', self.work + ':/work']:
            args += ['-v', mount]
        return self.call(*args, image, *tool, **more)

    def ok(self, result):
        self.assertEqual(result.returncode, 0, result.stderr)
        return result

    def no(self, result, code, text):
        self.assertEqual(result.returncode, code, result.stderr)
        self.assertIn(text, result.stderr)

    def genkey(self, *more, store='store.p12', alias='breaker', **env):
        return self.run_in('keytool', '-genkeypair', '-keystore', '/ks/' + store, '-storetype', 'PKCS12',
                           '-storepass:file', '/ks/pass', '-alias', alias, '-keyalg', 'RSA', '-dname', 'CN=x',
                           *more, **env)

    def sign(self, name='in.apk', out='out.apk', store='store.p12', alias='breaker', **env):
        return self.run_in('/usr/bin/apksigner', 'sign', '--ks', '/ks/' + store, '--ks-type', 'pkcs12',
                           '--ks-key-alias', alias, '--ks-pass', 'file:/ks/pass',
                           '--out', '/work/' + out, '/work/' + name, **env)

    def verify(self, name='out.apk', *more, **env):
        return self.run_in('/usr/bin/apksigner', 'verify', *more, '/work/' + name,
                           mounts=[self.work + ':/work:ro'], **env)


class DockerTest(Base):
    def test_every_call_leaves_its_argument_list_and_its_exit_code(self):
        self.ok(self.call('image', 'inspect', IMAGE))
        self.no(self.run_in('zipalign', '-c', '4', '/work/none.apk'), 1, 'No such file')
        first, second = signer_stub.records(self.rec)
        self.assertEqual(first['argv'], ['image', 'inspect', IMAGE])
        self.assertEqual((first['step'], first['rc']), ('inspect', 0))
        self.assertEqual(second['argv'][-4:], ['zipalign', '-c', '4', '/work/none.apk'])
        self.assertEqual((second['step'], second['rc'], second['uid']), ('zipalign-c', 1, os.getuid()))

    def test_an_image_is_there_only_after_its_build(self):
        recipe = self.put(self.work, 'Dockerfile', b'FROM x\n')
        none = {'SIGNER_STUB_IMAGES': ''}
        self.no(self.call('image', 'inspect', IMAGE, **none), 1, 'No such image')
        self.no(self.run_in('keytool', '-list', **none), 125, 'No such image')
        self.no(self.call('build', '--pull=false', '-f', recipe + 'x', '-t', IMAGE, self.work, **none), 1, 'recipe')
        self.no(self.call('image', 'inspect', IMAGE, **none), 1, 'No such image')
        self.ok(self.call('build', '--pull=false', '-f', recipe, '-t', IMAGE, self.work, **none))
        self.ok(self.call('image', 'inspect', IMAGE, **none))
        self.no(self.call('image', 'inspect', 'breaker-apk-signer', **none), 1, 'No such image')

    def test_a_tool_is_found_only_where_the_image_has_it(self):
        self.no(self.run_in(SDK, 'verify', '/work/a'), 127, 'not found in the image')
        self.no(self.run_in('/usr/bin/apksigner', 'verify', '/work/a', image=BUILDER), 127, 'not found in the image')
        self.no(self.run_in(SDK, 'verify', '/work/a', image=BUILDER), 1, 'No such file')
        self.no(self.run_in('sh', '-c', 'true'), 127, 'not found in the image')

    def test_a_read_only_mount_and_a_path_outside_the_mounts_are_held(self):
        self.put(self.work, 'in.apk', make_apk())
        self.no(self.run_in('zipalign', '4', '/work/in.apk', '/work/out.apk', mounts=[self.work + ':/work:ro']),
                1, 'Read-only file system')
        self.no(self.run_in('zipalign', '4', '/work/in.apk', '/tmp/out.apk'), 1, 'No such file')
        self.no(self.run_in('zipalign', '-c', '4', '/work/../ks/in.apk'), 1, 'No such file')
        self.assertEqual(os.listdir(self.work), ['in.apk'])

    def test_a_run_without_the_callers_uid_does_not_reach_the_files(self):
        self.put(self.work, 'in.apk', make_apk())
        other = str(os.getuid() + 1)
        self.no(self.run_in('zipalign', '-c', '4', '/work/in.apk', user=other), 1, 'Permission denied')
        self.no(self.call('run', '--rm', '-v', self.work + ':/work', IMAGE, 'zipalign', '-c', '4', '/work/in.apk'),
                1, 'Permission denied')

    def test_a_mount_of_a_missing_path_and_an_unknown_flag_are_refused(self):
        self.no(self.run_in('keytool', '-list', mounts=[self.work + '/none:/work']), 125, 'does not exist')
        self.no(self.call('run', '--privileged', IMAGE, 'keytool', '-list'), 125, 'unknown flag')

    def test_a_call_that_is_not_the_signers_goes_to_the_next_stub_or_is_refused(self):
        self.no(self.call('compose', 'ps'), 64, 'not known to the stub')
        self.no(self.call('run', 'other:1', 'true'), 64, 'not known to the stub')
        seen = os.path.join(self.root, 'seen')
        text = '#!/bin/sh\nprintf "%s\\n" "$@" >"' + seen + '"\nexit 7\n'
        other = self.put(self.root, 'other', text.encode(), 0o700)
        self.assertEqual(self.call('compose', 'ps', '-q', SIGNER_STUB_NEXT=other).returncode, 7)
        self.assertEqual(self.get(self.root, 'seen'), b'compose\nps\n-q\n')
        self.assertIs(signer_stub.records(self.rec)[-1]['next'], True)

    def test_the_next_stub_is_never_a_program_that_is_not_a_script_and_never_the_stub_itself(self):
        binary = self.put(self.root, 'docker', b'\x7fELF' + b'0' * 40, 0o700)
        for path in (binary, self.docker, 'docker', self.root + '/none'):
            self.no(self.call('compose', 'ps', SIGNER_STUB_NEXT=path), 64, 'not another script')

    def test_without_a_record_folder_nothing_is_done(self):
        self.no(self.call('image', 'inspect', IMAGE, SIGNER_STUB_REC=self.root + '/none'), 64, 'not a folder')


class KeytoolTest(Base):
    def list(self, alias='breaker', **env):
        return self.run_in('keytool', '-list', '-keystore', '/ks/store.p12', '-storetype', 'PKCS12',
                           '-storepass:file', '/ks/pass', '-alias', alias, mounts=[self.keys + ':/ks:ro'], **env)

    def test_a_keystore_opens_only_with_its_password_and_its_alias(self):
        self.ok(self.genkey())
        self.ok(self.list())
        self.no(self.list('other'), 1, 'does not exist')
        self.put(self.keys, 'pass', b'another-password\n')
        self.no(self.list(), 1, 'incorrect keystore password')

    def test_the_file_has_the_mode_a_container_gives_it_and_not_the_password(self):
        self.ok(self.genkey())
        self.assertEqual(os.stat(os.path.join(self.keys, 'store.p12')).st_mode & 0o777, 0o644)
        self.assertNotIn(self.pw.encode(), self.get(self.keys, 'store.p12'))

    def test_a_key_is_not_made_twice_and_a_short_password_is_refused(self):
        self.ok(self.genkey())
        before = self.get(self.keys, 'store.p12')
        self.no(self.genkey(), 1, 'exists')
        self.assertEqual(self.get(self.keys, 'store.p12'), before)
        self.put(self.keys, 'pass', b'short')
        self.no(self.genkey(store='two.p12'), 1, 'at least 6')

    def test_a_file_that_is_not_a_keystore_is_refused(self):
        self.put(self.keys, 'store.p12', b'half a file')
        self.no(self.list(), 1, 'not a keystore')

    def test_the_record_says_where_the_password_can_be_seen(self):
        self.ok(self.genkey())
        self.assertEqual(signer_stub.records(self.rec)[-1]['password_seen'], [])
        self.ok(self.genkey(store='b.p12', LEAK='x' + self.pw))
        self.assertEqual(signer_stub.records(self.rec)[-1]['password_seen'], ['env LEAK'])
        self.ok(self.run_in('keytool', '-genkeypair', '-keystore', '/ks/c.p12', '-storepass', self.pw,
                            '-keyalg', 'RSA', '-dname', 'CN=x'))
        self.assertEqual(signer_stub.records(self.rec)[-1]['password_seen'], ['argv'])


class ZipalignTest(Base):
    def test_the_alignment_is_real_and_no_content_changes(self):
        before = make_apk()
        self.put(self.work, 'in.apk', before)
        offsets = data_offsets(before)
        self.assertTrue(offsets['assets/odd.bin'] % 4 or offsets['resources.arsc'] % 4, 'the input is aligned')
        self.no(self.run_in('zipalign', '-c', '-p', '4', '/work/in.apk'), 1, 'not aligned')
        self.ok(self.run_in('zipalign', '-f', '-p', '4', '/work/in.apk', '/work/out.apk'))
        self.ok(self.run_in('zipalign', '-c', '-p', '4', '/work/out.apk', mounts=[self.work + ':/work:ro']))
        after = self.get(self.work, 'out.apk')
        self.assertEqual(content(after), content(before))
        offsets = data_offsets(after)
        self.assertEqual(offsets['lib/arm64-v8a/libone.so'] % 4096, 0)
        for name in ('resources.arsc', 'assets/odd.bin'):
            self.assertEqual(offsets[name] % 4, 0, name)

    def test_without_p_a_native_library_sits_on_4_bytes_only_and_the_page_check_says_so(self):
        self.put(self.work, 'in.apk', make_apk())
        self.ok(self.run_in('zipalign', '4', '/work/in.apk', '/work/out.apk'))
        self.ok(self.run_in('zipalign', '-c', '4', '/work/out.apk'))
        self.no(self.run_in('zipalign', '-c', '-p', '4', '/work/out.apk'), 1, 'libone.so')

    def test_a_file_that_is_aligned_comes_out_byte_for_byte(self):
        data = make_apk(aligned=True)
        self.put(self.work, 'in.apk', data)
        self.ok(self.run_in('zipalign', '-p', '4', '/work/in.apk', '/work/out.apk'))
        self.assertEqual(self.get(self.work, 'out.apk'), data)

    def test_an_output_that_exists_needs_f_and_is_never_the_input(self):
        self.put(self.work, 'in.apk', make_apk())
        self.put(self.work, 'out.apk', b'kept')
        self.no(self.run_in('zipalign', '4', '/work/in.apk', '/work/out.apk'), 1, 'exists')
        self.assertEqual(self.get(self.work, 'out.apk'), b'kept')
        self.no(self.run_in('zipalign', '-f', '4', '/work/in.apk', '/work/in.apk'), 1, 'same file')

    def test_a_file_that_is_no_zip_and_a_wrong_command_line_are_refused(self):
        self.put(self.work, 'in.apk', b'PK\x03\x04' + b'x' * 50)
        self.no(self.run_in('zipalign', '-c', '4', '/work/in.apk'), 1, 'not a zip')
        self.no(self.run_in('zipalign', '-c', '/work/in.apk'), 2, 'usage')
        self.no(self.run_in('zipalign', '-P', '16', '4', '/work/in.apk', '/work/o'), 2, 'usage')


class ApksignerTest(Base):
    def setUp(self):
        super().setUp()
        self.ok(self.genkey())
        self.before = make_apk(aligned=True)
        self.put(self.work, 'in.apk', self.before)

    def signer(self, name='out.apk'):
        said = self.ok(self.verify(name, '--print-certs')).stdout
        return said.rsplit(' ', 1)[-1].strip()

    def test_a_signed_file_verifies_keeps_its_content_and_stays_aligned(self):
        self.no(self.verify('in.apk'), 1, 'DOES NOT VERIFY')
        self.ok(self.sign())
        self.ok(self.verify())
        after = self.get(self.work, 'out.apk')
        self.assertEqual(content(after)[:-1], content(self.before))
        self.ok(self.run_in('zipalign', '-c', '-p', '4', '/work/out.apk'))
        self.assertNotIn(self.pw.encode(), after)

    def test_a_change_after_the_signing_is_found(self):
        self.ok(self.sign())
        good = self.get(self.work, 'out.apk')
        listing = good.rfind(b'PK\x05\x06')
        for at in (good.index(b'table'), good.index(b'libone.so'), good.rindex(b'libone.so'),
                   good.index(b'"digest"') + 12, listing - 3):
            bad = bytearray(good)
            bad[at] ^= 1
            self.put(self.work, 'bad.apk', bytes(bad))
            self.assertEqual(self.verify('bad.apk').returncode, 1, at)
        self.put(self.work, 'bad.apk', good[:len(good) // 2])
        self.assertEqual(self.verify('bad.apk').returncode, 1)

    def test_an_entry_added_after_the_signing_is_found(self):
        self.ok(self.sign())
        with zipfile.ZipFile(os.path.join(self.work, 'out.apk'), 'a') as zf:
            zf.writestr('assets/more', b'more')
        self.no(self.verify(), 1, 'DOES NOT VERIFY')

    def test_the_same_key_gives_the_same_signer_and_another_key_another(self):
        self.ok(self.sign())
        self.ok(self.sign(out='again.apk'))
        self.ok(self.sign(name='out.apk', out='twice.apk'))
        self.ok(self.genkey(store='two.p12'))
        self.ok(self.sign(out='other.apk', store='two.p12'))
        self.assertEqual(self.signer(), self.signer('again.apk'))
        self.assertEqual(self.get(self.work, 'twice.apk'), self.get(self.work, 'out.apk'))
        self.assertNotEqual(self.signer(), self.signer('other.apk'))

    def test_a_wrong_password_alias_or_input_is_refused_and_nothing_is_written(self):
        self.no(self.sign(alias='nobody'), 2, 'no key of that name')
        self.put(self.work, 'odd.apk', make_apk(manifest=False))
        self.no(self.sign(name='odd.apk'), 1, 'Missing AndroidManifest.xml')
        self.put(self.keys, 'pass', b'another-password')
        self.no(self.sign(), 1, 'incorrect keystore password')
        self.assertFalse(os.path.exists(os.path.join(self.work, 'out.apk')))


class FaultTest(Base):
    def test_a_fault_hits_its_step_only(self):
        self.put(self.work, 'in.apk', make_apk(aligned=True))
        self.ok(self.genkey(SIGNER_STUB_FAIL='apksigner-sign=9'))
        self.no(self.sign(SIGNER_STUB_FAIL='apksigner-sign=9'), 9, 'asked for')
        self.ok(self.sign(SIGNER_STUB_FAIL='apksigner-sign=silent'))
        self.assertFalse(os.path.exists(os.path.join(self.work, 'out.apk')))
        self.ok(self.sign(SIGNER_STUB_FAIL='apksigner-sign=half'))
        self.assertEqual(self.verify().returncode, 1)
        self.no(self.genkey(store='b.p12', SIGNER_STUB_FAIL='all=125'), 125, 'asked for')
        self.no(self.genkey(store='b.p12', SIGNER_STUB_FAIL='all=maybe'), 64, 'no such form')


@unittest.skipUnless(SCRIPTS and os.path.isfile(script('sign-apk.sh')), 'the deploy scripts are not here')
class ScriptsTest(Base):
    def sh(self, name, *args, **env):
        return subprocess.run(['sh', script(name)] + list(args), env=self.env(**env), stdin=subprocess.DEVNULL,
                              capture_output=True, text=True, timeout=60)

    def sign_script(self, apk, keys, out, **env):
        return self.sh('sign-apk.sh', '--in', apk, '--keystore', os.path.join(keys, 'keystore.p12'),
                       '--alias', 'breaker', '--pass-file', os.path.join(keys, 'keystore.pass'), '--out-dir', out,
                       '--builder-image', IMAGE, '--apksigner', '/usr/bin/apksigner', **env)

    def test_sign_apk_signs_and_verifies_with_the_stub(self):
        self.ok(self.genkey(store='keystore.p12'))
        os.chmod(os.path.join(self.keys, 'keystore.p12'), 0o600)
        self.put(self.keys, 'keystore.pass', self.pw.encode() + b'\n')
        apk = self.put(self.work, NAME, make_apk(aligned=True))
        out = os.path.join(self.root, 'out')
        self.no(self.sign_script(apk, self.keys, out, SIGNER_STUB_FAIL='apksigner-sign=half'), 1, 'verification failed')
        self.no(self.sign_script(apk, self.keys, out, SIGNER_STUB_FAIL='apksigner-sign=silent'), 1, 'signing failed')
        made = self.ok(self.sign_script(apk, self.keys, out)).stdout.strip()
        self.assertEqual(made, os.path.join(out, 'breaker-1.2.3.4.apk'))
        with open(made, 'rb') as fh:
            self.assertRegex(signer_stub.signer_of(fh.read()), '^[0-9a-f]{64}$')
        self.assertEqual([r['step'] for r in signer_stub.records(self.rec)[-2:]],
                         ['apksigner-sign', 'apksigner-verify'])
        self.assertTrue(all(r['password_seen'] == [] for r in signer_stub.records(self.rec)))

    @unittest.skipUnless(shutil.which('openssl') and os.path.isfile(script('server-keys.sh'))
                         and os.path.isfile(script('fetch-release-apk.sh')), 'a script or openssl is not here')
    def test_the_keys_the_release_file_and_the_signature_in_one_way(self):
        keys = os.path.join(self.root, 'release-keys')
        self.assertEqual(self.ok(self.sh('server-keys.sh', '--dir', keys)).stdout, 'made\n')
        self.assertEqual(self.ok(self.sh('server-keys.sh', '--dir', keys)).stdout, 'present\n')
        line = self.get(keys, 'update_keys.txt')
        self.assertEqual(len(base64.b64decode(line.strip())), 32)

        release = os.path.join(self.root, 'www', 'app-v1.2.3.4')
        os.makedirs(release)
        apk = make_apk(aligned=True)
        self.put(release, NAME, apk)
        self.put(release, 'SHA256SUMS', ('%s  %s\n' % (hashlib.sha256(apk).hexdigest(), NAME)).encode())

        class Quiet(http.server.SimpleHTTPRequestHandler):
            def log_message(self, *_):
                pass

        server = http.server.ThreadingHTTPServer(
            ('127.0.0.1', 0), functools.partial(Quiet, directory=os.path.dirname(release)))
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        fetched = self.ok(self.sh(
            'fetch-release-apk.sh', '--tag', 'app-v1.2.3.4', '--keys', os.path.join(keys, 'update_keys.txt'),
            '--release-base', 'http://127.0.0.1:%d' % server.server_address[1],
            '--out-dir', os.path.join(self.root, 'unsigned'))).stdout.strip()
        made = self.ok(self.sign_script(fetched, keys, os.path.join(self.root, 'signed'))).stdout.strip()
        with open(made, 'rb') as fh:
            data = fh.read()
        self.assertIn(('assets/update_keys.txt', zipfile.ZIP_STORED, line), content(data))
        self.assertRegex(signer_stub.signer_of(data), '^[0-9a-f]{64}$')
        self.assertEqual([r['step'] for r in signer_stub.records(self.rec)],
                         ['keytool-genkeypair', 'keytool-list', 'zipalign', 'zipalign-c',
                          'apksigner-sign', 'apksigner-verify'])
        self.assertTrue(all(r['password_seen'] == [] and r['rc'] == 0 for r in signer_stub.records(self.rec)))


if __name__ == '__main__':
    unittest.main()
