"""Unit tests for scripts/make-manifest-key.sh.

Real openssl and throwaway Ed25519 keys made at run time. Every temp directory
is made by own_dir and removed by addCleanup. The printed public key is checked
by the SPKI derivation verify-web-manifest.sh uses, and by a real sign-manifest.sh signature.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_make_manifest_key.py
"""
import base64
import os
import re
import shlex
import shutil
import stat
import subprocess
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, '..', '..', '..', '..'))
SCRIPTS = os.path.join(ROOT, 'server', 'modules', 'deploy', 'scripts')
SCRIPT = os.path.join(SCRIPTS, 'make-manifest-key.sh')
SIGN = os.path.join(SCRIPTS, 'sign-manifest.sh')

ME = 'make-manifest-key.sh'
SPKI_PREFIX = bytes.fromhex('302a300506032b6570032100')
PRIV_HEADER = '-----BEGIN PRIV' + 'ATE KEY-----'
PRIV_FOOTER = '-----END PRIV' + 'ATE KEY-----'
CHECKOUT = 'the key must be made outside a source checkout'
VERSION = '0.0.0.1'
SHA = 'ab' * 32


def run(cmd, env=None):
    return subprocess.run(cmd, capture_output=True, timeout=60, env=env)


def shim(d, body):
    os.makedirs(d, exist_ok=True)
    p = os.path.join(d, 'openssl')
    with open(p, 'w') as fh:
        fh.write('#!/bin/sh\n' + body)
    os.chmod(p, 0o755)
    return d


class MakeManifestKeyTest(unittest.TestCase):
    def setUp(self):
        self.root = self.own_dir('mmk-test-')
        self.tmpdir = self.own_dir('mmk-tmp-')

    def own_dir(self, prefix):
        d = tempfile.mkdtemp(prefix=prefix)
        self.addCleanup(shutil.rmtree, d, True)
        return d

    def path(self, *parts):
        return os.path.join(self.root, *parts)

    def write(self, name, data):
        p = self.path(name)
        with open(p, 'wb') as fh:
            fh.write(data)
        return p

    def env(self, **extra):
        e = {'PATH': os.environ['PATH'], 'TMPDIR': self.tmpdir, 'LC_ALL': 'C'}
        e.update(extra)
        return e

    def make(self, args, env=None):
        r = run(['sh', SCRIPT] + args, env if env is not None else self.env())
        self.assertFalse(b'PRIVATE KEY' in r.stdout + r.stderr, 'the private key header reached the output')
        return r

    def make_ok(self, out):
        r = self.make(['--out', out])
        self.assertEqual(r.returncode, 0, r.stderr)
        return r

    def assert_refused(self, args, reason):
        r = self.make(args)
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertFalse(r.stdout, 'nothing may reach stdout')
        self.assertTrue(r.stderr.startswith((ME + ': refused: ').encode()), r.stderr)
        self.assertEqual(r.stderr.count(b'\n'), 1)
        self.assertIn(reason.encode(), r.stderr)
        self.assertEqual(os.listdir(self.tmpdir), [])

    def assert_usage(self, args):
        r = self.make(args)
        self.assertEqual(r.returncode, 2, args)
        self.assertFalse(r.stdout, 'nothing may reach stdout')
        self.assertTrue(r.stderr.startswith((ME + ': ').encode()), r.stderr)
        self.assertNotIn(b'refused', r.stderr)
        self.assertEqual(os.listdir(self.tmpdir), [])
        self.assertEqual(os.listdir(self.root), [])

    def mkrepo(self, name, marker):
        repo = self.path(name)
        os.makedirs(os.path.join(repo, 'sub', 'deeper'))
        git = os.path.join(repo, '.git')
        if marker == 'dir':
            os.mkdir(git)
        else:
            with open(git, 'w') as fh:
                fh.write('gitdir: elsewhere\n')
        return repo

    def verify(self, pub_b64, msg, sig):
        fd, pem = tempfile.mkstemp(dir=self.root, suffix='.pem')
        with os.fdopen(fd, 'w') as fh:
            fh.write('-----BEGIN PUBLIC KEY-----\n')
            fh.write(base64.b64encode(SPKI_PREFIX + base64.b64decode(pub_b64)).decode() + '\n')
            fh.write('-----END PUBLIC KEY-----\n')
        return run(['openssl', 'pkeyutl', '-verify', '-rawin', '-pubin', '-inkey', pem,
                    '-in', msg, '-sigfile', sig]).returncode

    # ---- success ----
    def test_stdout_is_one_44_char_canonical_base64_line_of_32_bytes(self):
        r = self.make_ok(self.path('k1.pem'))
        self.assertIsNotNone(re.fullmatch(r'[A-Za-z0-9+/]{43}=\n', r.stdout.decode()), 'stdout is not one 44-character key line')
        raw = base64.b64decode(r.stdout.strip(), validate=True)
        self.assertEqual(len(raw), 32)
        self.assertTrue(base64.b64encode(raw) + b'\n' == r.stdout, 'stdout is not the canonical encoding')

    def test_the_printed_key_is_the_last_32_bytes_of_the_ed25519_spki(self):
        out = self.path('k2.pem')
        r = self.make_ok(out)
        der = run(['openssl', 'pkey', '-in', out, '-pubout', '-outform', 'DER']).stdout
        self.assertEqual(len(der), 44)
        self.assertEqual(der[:12], SPKI_PREFIX)
        self.assertTrue(base64.b64encode(der[12:]) + b'\n' == r.stdout, 'stdout is not the SPKI tail')

    def test_private_file_is_a_pkcs8_pem_ed25519_key_at_mode_600(self):
        out = self.path('k3.pem')
        self.make_ok(out)
        self.assertEqual(stat.S_IMODE(os.stat(out).st_mode), 0o600)
        with open(out) as fh:
            lines = fh.read().split('\n')
        self.assertEqual(lines[0], PRIV_HEADER)
        self.assertTrue(PRIV_FOOTER in lines, 'the PEM footer line is missing')
        der = run(['openssl', 'pkey', '-in', out, '-pubout', '-outform', 'DER']).stdout
        self.assertEqual(der[:12], SPKI_PREFIX, 'the key must be Ed25519')

    def test_stdout_and_stderr_hold_no_line_of_the_private_file(self):
        out = self.path('k4.pem')
        r = self.make_ok(out)
        with open(out, 'rb') as fh:
            body = [ln for ln in fh.read().splitlines() if not ln.startswith(b'-----')]
        self.assertTrue(body and all(len(ln) >= 16 for ln in body))
        leaked = [ln for ln in body if ln in r.stdout or ln in r.stderr]
        self.assertEqual(len(leaked), 0, 'private key body lines reached the output')

    def test_stderr_is_one_fixed_line_that_names_the_key_path(self):
        out = self.path('k5.pem')
        r = self.make_ok(out)
        self.assertTrue(r.stderr.startswith((ME + ': ').encode()), r.stderr)
        self.assertEqual(r.stderr.count(b'\n'), 1)
        self.assertIn(os.path.realpath(out).encode(), r.stderr)
        self.assertIn(b'600', r.stderr)

    def test_the_printed_key_verifies_a_signature_made_by_sign_manifest(self):
        out = self.path('k6.pem')
        pub = self.make_ok(out).stdout.strip()
        other = self.make_ok(self.path('k7.pem')).stdout.strip()
        s = run(['sh', SIGN, '--key-file', out, '--version', VERSION, '--sha256', SHA], self.env())
        self.assertEqual(s.returncode, 0, s.stderr)
        sig = self.write('sig', base64.b64decode(s.stdout.strip(), validate=True))
        msg = self.write('msg', b'breaker-update-v1\n' + VERSION.encode() + b'\n' + SHA.encode() + b'\n')
        self.assertEqual(self.verify(pub, msg, sig), 0)
        self.assertNotEqual(self.verify(other, msg, sig), 0)

    def test_two_runs_make_different_keys(self):
        a = self.make_ok(self.path('a.pem')).stdout
        b = self.make_ok(self.path('b.pem')).stdout
        self.assertNotEqual(a, b)

    def test_positive_control_outside_any_checkout_succeeds(self):
        plain = self.path('plain')
        os.mkdir(plain)
        self.make_ok(os.path.join(plain, 'k.pem'))
        self.assertEqual(os.listdir(self.tmpdir), [])

    def test_the_temp_directory_is_empty_after_success(self):
        self.make_ok(self.path('k8.pem'))
        self.assertEqual(os.listdir(self.tmpdir), [])

    def test_a_public_key_that_cannot_be_printed_is_a_refusal(self):
        with open('/dev/full', 'w') as full:
            p = subprocess.run(['sh', SCRIPT, '--out', self.path('k8.pem')], env=self.env(), stdin=subprocess.DEVNULL,
                               stdout=full, stderr=subprocess.PIPE, timeout=60)
        self.assertEqual(p.returncode, 1, p.stderr)
        self.assertTrue(p.stderr.endswith((ME + ': refused: cannot write the public key\n').encode()), p.stderr)

    # ---- refusals: a fixed reason, one line, nothing written ----
    def test_an_existing_file_is_refused_and_left_as_it_is(self):
        out = self.write('exists.pem', b'keep me\n')
        self.assert_refused(['--out', out], 'already exists')
        with open(out, 'rb') as fh:
            self.assertEqual(fh.read(), b'keep me\n')

    def test_an_existing_directory_is_refused(self):
        d = self.path('adir')
        os.mkdir(d)
        self.assert_refused(['--out', d], 'already exists')

    def test_a_symlink_to_a_missing_target_is_refused(self):
        out = self.path('dangle.pem')
        os.symlink(self.path('missing.pem'), out)
        self.assert_refused(['--out', out], 'already exists')
        self.assertTrue(os.path.islink(out))
        self.assertFalse(os.path.exists(self.path('missing.pem')))

    def test_a_symlink_to_an_existing_file_is_refused_and_the_target_kept(self):
        target = self.write('target.pem', b'keep\n')
        out = self.path('link.pem')
        os.symlink(target, out)
        self.assert_refused(['--out', out], 'already exists')
        with open(target, 'rb') as fh:
            self.assertEqual(fh.read(), b'keep\n')

    def test_a_fifo_is_refused(self):
        out = self.path('pipe.pem')
        os.mkfifo(out)
        self.assert_refused(['--out', out], 'already exists')

    def test_a_path_in_a_checkout_marked_by_a_git_directory_is_refused(self):
        repo = self.mkrepo('repo', 'dir')
        out = os.path.join(repo, 'k.pem')
        self.assert_refused(['--out', out], CHECKOUT)
        self.assertFalse(os.path.exists(out))

    def test_a_path_in_a_checkout_marked_by_a_git_file_is_refused(self):
        repo = self.mkrepo('repo2', 'file')
        out = os.path.join(repo, 'k.pem')
        self.assert_refused(['--out', out], CHECKOUT)
        self.assertFalse(os.path.exists(out))

    def test_a_path_in_a_subdirectory_of_a_checkout_is_refused(self):
        repo = self.mkrepo('repo3', 'dir')
        out = os.path.join(repo, 'sub', 'deeper', 'k.pem')
        self.assert_refused(['--out', out], CHECKOUT)
        self.assertFalse(os.path.exists(out))

    def test_a_symlink_into_a_subdirectory_of_a_checkout_is_refused(self):
        repo = self.mkrepo('repo4', 'dir')
        link = self.path('link-dir')
        os.symlink(os.path.join(repo, 'sub'), link)
        self.assert_refused(['--out', os.path.join(link, 'k.pem')], CHECKOUT)
        self.assertEqual(os.listdir(os.path.join(repo, 'sub')), ['deeper'])

    def test_the_fallback_checkout_root_is_two_levels_above_the_script(self):
        tree = self.path('tree')
        scripts = os.path.join(tree, 'server', 'modules', 'deploy', 'scripts')
        os.makedirs(scripts)
        copied = os.path.join(scripts, ME)
        shutil.copy(SCRIPT, copied)
        inside = os.path.join(tree, 'server', 'modules', 'k.pem')
        r = run(['sh', copied, '--out', inside], self.env())
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertIn(CHECKOUT.encode(), r.stderr)
        self.assertFalse(os.path.exists(inside))
        outside = os.path.join(tree, 'k.pem')
        r = run(['sh', copied, '--out', outside], self.env())
        self.assertEqual(r.returncode, 0, r.stderr)

    def test_a_missing_output_directory_is_refused(self):
        self.assert_refused(['--out', self.path('nope', 'k.pem')], 'output directory does not exist')

    def test_a_temp_directory_inside_the_output_directory_is_refused(self):
        outdir = self.path('outdir')
        os.mkdir(outdir)
        out = os.path.join(outdir, 'k.pem')
        r = self.make(['--out', out], self.env(TMPDIR=outdir))
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertIn(b'the temp directory is inside the output directory', r.stderr)
        self.assertEqual(os.listdir(outdir), [])
        self.assertFalse(os.path.exists(out))

    def test_a_generated_key_that_is_not_ed25519_is_refused(self):
        real = shutil.which('openssl')
        bindir = shim(self.path('shimbin'), '''
case "$*" in *genpkey*)
  exec %s genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$(printf '%%s\\n' "$@" | tail -n 1)" ;;
esac
exec %s "$@"
''' % (shlex.quote(real), shlex.quote(real)))
        out = self.path('rsa.pem')
        r = self.make(['--out', out], self.env(PATH=bindir + os.pathsep + os.environ['PATH']))
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertIn(b'not an Ed25519 PKCS#8 PEM private key', r.stderr)
        self.assertFalse(os.path.exists(out))
        self.assertEqual(os.listdir(self.tmpdir), [])

    # ---- usage: exit 2, no stdout, nothing written ----
    def test_each_usage_error_exits_2_with_nothing_written(self):
        cases = [[], ['--out'], ['--out', self.path('a.pem'), '--out', self.path('b.pem')],
                 ['--out', self.path('c.pem'), '--bogus'], ['--out', self.path('d.pem'), 'stray']]
        for args in cases:
            with self.subTest(args=args):
                self.assert_usage(args)


if __name__ == '__main__':
    unittest.main()
