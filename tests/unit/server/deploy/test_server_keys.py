"""Unit tests for scripts/server-keys.sh.

The script is driven via subprocess with a STUB in place of docker: it records
each run's argv, environment and the mounted folder, and stands in for keytool.
Real openssl makes throwaway keys at run time. No container, JDK or network.

Test folders are left for the system's temp cleanup: this file removes nothing.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_server_keys.py
"""
import base64
import fcntl
import hashlib
import os
import re
import shutil
import stat
import subprocess
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, '..', '..', '..', '..'))
SCRIPTS = os.path.join(ROOT, 'server', 'modules', 'deploy', 'scripts')
SCRIPT = os.path.join(SCRIPTS, 'server-keys.sh')

ME = 'server-keys.sh'
IMAGE = 'breaker-apk-signer:1'
MODES = {'keystore.p12': 0o600, 'keystore.pass': 0o600, 'manifest.key': 0o600, 'update_keys.txt': 0o644}
SPKI_PREFIX = bytes.fromhex('302a300506032b6570032100')
# The programs of one run that a kill is tried after (see WRAP).
WRAPPED = ('mkdir', 'openssl', 'chmod', 'sync', 'mv', 'cat', 'mktemp')

# keytool stand-in. -genkeypair writes a keystore that names the hash of the
# password file, at mode 0644; -list succeeds only when the two files fit. It
# prints the password on both streams, so a script that passes the container's
# output on is caught.
STUB = r'''#!/bin/sh
PATH=/usr/bin:/bin
n=1
while [ -e "$STUB_DIR/run$n.argv" ]; do n=$((n+1)); done
printf '%s\n' "$@" > "$STUB_DIR/run$n.argv"
env > "$STUB_DIR/run$n.env"
mode=""; vol=""; prev=""
for a in "$@"; do
    case "$a" in -genkeypair) mode=gen ;; -list) mode=list ;; esac
    [ "$prev" = "-v" ] && vol="$a"
    prev="$a"
done
host=${vol%%:*}
ls "$host" > "$STUB_DIR/run$n.listing"
stat -c %a "$host" "$host/keystore.pass" > "$STUB_DIR/run$n.modes"
cat "$host/keystore.pass"
cat "$host/keystore.pass" >&2
sum=$(sha256sum < "$host/keystore.pass")
rc=0
if [ "$mode" = gen ]; then
    [ -n "$STUB_FAIL_GEN" ] && exit 3
    if [ -z "$STUB_NO_OUT" ]; then
        (umask 022; printf 'P12 %s\n' "$sum" > "$host/keystore.p12")
    fi
elif [ "$mode" = list ]; then
    [ -n "$STUB_FAIL_LIST" ] && exit 4
    [ "$(cat "$host/keystore.p12")" = "P12 $sum" ] || exit 5
else
    exit 9
fi
[ -n "$STUB_KILL_AFTER" ] && [ "$STUB_KILL_AFTER" = "$mode" ] && kill -KILL 0
exit 0
'''

# Stands in front of one real program: records argv and environment, runs the
# program, and after call number KILL_AT ends the whole process group.
WRAP = r'''#!/bin/sh
printf '%%s\n' "%(name)s $*" >> "$WRAP_DIR/calls"
/usr/bin/env >> "$WRAP_DIR/env"
%(real)s "$@"
rc=$?
if [ -n "$KILL_AT" ] && [ "$(/usr/bin/wc -l < "$WRAP_DIR/calls")" -ge "$KILL_AT" ]; then kill -KILL 0; fi
exit $rc
'''


class ServerKeysTest(unittest.TestCase):
    def setUp(self):
        self.root = tempfile.mkdtemp(prefix='server-keys-test-')
        self.bin = self.path('bin')
        self.wrapbin = self.path('wrapbin')
        self.rec = self.path('rec')
        self.tmp = self.path('tmp')
        self.parent = self.path('etc-breaker')
        for d in (self.bin, self.wrapbin, self.rec, self.tmp, self.parent):
            os.mkdir(d)
        self.dir = os.path.join(self.parent, 'release-keys')
        self.program(self.bin, 'fakedocker', STUB)
        for name in WRAPPED:
            self.program(self.wrapbin, name, WRAP % {'name': name, 'real': shutil.which(name)})

    def path(self, *parts):
        return os.path.join(self.root, *parts)

    def program(self, folder, name, text):
        p = os.path.join(folder, name)
        with open(p, 'w') as fh:
            fh.write(text)
        os.chmod(p, 0o755)

    def env(self, **extra):
        e = {'PATH': self.bin + ':/usr/bin:/bin', 'TMPDIR': self.tmp, 'STUB_DIR': self.rec, 'LC_ALL': 'C'}
        e.update(extra)
        return e

    def wrapped_env(self, **extra):
        return self.env(PATH='%s:%s:/usr/bin:/bin' % (self.wrapbin, self.bin), WRAP_DIR=self.rec, **extra)

    def run_script(self, args=None, env=None):
        if args is None:
            args = ['--dir', self.dir, '--docker-bin', 'fakedocker']
        return subprocess.run(['sh', SCRIPT] + args, env=env or self.env(), stdin=subprocess.DEVNULL,
                              capture_output=True, text=True, timeout=60, start_new_session=True)

    def make_ok(self, env=None):
        r = self.run_script(env=env)
        self.assertEqual((r.returncode, r.stdout), (0, 'made\n'), r.stderr)
        return r

    def runs(self, ext='argv'):
        out = []
        n = 1
        while os.path.exists(os.path.join(self.rec, 'run%d.%s' % (n, ext))):
            with open(os.path.join(self.rec, 'run%d.%s' % (n, ext))) as fh:
                out.append(fh.read().split('\n')[:-1])
            n += 1
        return out

    def read(self, *parts):
        with open(os.path.join(*parts), 'rb') as fh:
            return fh.read()

    def snapshot(self, folder):
        """Name -> (mode, inode, mtime, bytes) of each file, and the folder's own mode."""
        snap = {'.': stat.S_IMODE(os.lstat(folder).st_mode)}
        for name in sorted(os.listdir(folder)):
            p = os.path.join(folder, name)
            st = os.lstat(p)
            if stat.S_ISREG(st.st_mode):
                snap[name] = (oct(st.st_mode), st.st_ino, st.st_mtime_ns, self.read(p))
            else:
                snap[name] = (oct(st.st_mode), st.st_ino)
        return snap

    def assert_whole_set(self, folder):
        self.assertEqual(stat.S_IMODE(os.lstat(folder).st_mode), 0o700)
        self.assertEqual(sorted(os.listdir(folder)), sorted(MODES))
        for name, mode in MODES.items():
            st = os.lstat(os.path.join(folder, name))
            self.assertTrue(stat.S_ISREG(st.st_mode), name)
            self.assertEqual(stat.S_IMODE(st.st_mode), mode, name)
        password = self.read(folder, 'keystore.pass')
        self.assertIsNotNone(re.fullmatch(rb'[0-9a-f]{64}\n', password), 'the password is not 32 bytes as text')
        self.assertIn(hashlib.sha256(password).hexdigest().encode(), self.read(folder, 'keystore.p12'),
                      'the keystore belongs to another password')
        der = subprocess.run(['openssl', 'pkey', '-in', os.path.join(folder, 'manifest.key'), '-pubout',
                              '-outform', 'DER'], capture_output=True, timeout=60).stdout
        self.assertEqual(der[:12], SPKI_PREFIX)
        self.assertTrue(self.read(folder, 'update_keys.txt') == base64.b64encode(der[12:]) + b'\n',
                        'update_keys.txt is not the public line of manifest.key')

    def assert_refused(self, r, reason):
        self.assertEqual((r.returncode, r.stdout), (1, ''), r.stderr)
        self.assertEqual(r.stderr, '%s: refused: %s\n' % (ME, reason))

    # ---- made once ----
    def test_the_first_run_makes_the_whole_set_with_its_modes(self):
        self.make_ok()
        self.assert_whole_set(self.dir)
        self.assertEqual(os.listdir(self.parent), ['release-keys'])

    def test_a_second_run_says_present_and_changes_nothing(self):
        self.make_ok()
        before = self.snapshot(self.dir)
        r = self.run_script(['--dir', self.dir, '--docker-bin', 'no-such-docker'])
        self.assertEqual((r.returncode, r.stdout, r.stderr), (0, 'present\n', ''))
        self.assertEqual(self.snapshot(self.dir), before)
        self.assertEqual(len(self.runs()), 2, 'the second run started a container')
        self.assertEqual(os.listdir(self.parent), ['release-keys'])

    def test_two_servers_get_different_keys(self):
        self.make_ok()
        other = self.path('other')
        os.mkdir(other)
        r = self.run_script(['--dir', os.path.join(other, 'release-keys'), '--docker-bin', 'fakedocker'])
        self.assertEqual(r.returncode, 0, r.stderr)
        for name in ('keystore.pass', 'manifest.key', 'update_keys.txt'):
            self.assertFalse(self.read(self.dir, name) == self.read(other, 'release-keys', name), name)

    def test_a_set_group_id_parent_still_gives_a_folder_the_next_run_accepts(self):
        os.chmod(self.parent, 0o2755)
        self.make_ok()
        self.assert_whole_set(self.dir)
        self.assertEqual(self.run_script().stdout, 'present\n')

    def test_a_loose_umask_changes_no_mode(self):
        r = subprocess.run(['sh', '-c', 'umask 000; exec sh "$@"', 'sh', SCRIPT, '--dir', self.dir,
                            '--docker-bin', 'fakedocker'], env=self.env(), capture_output=True, text=True, timeout=60)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assert_whole_set(self.dir)
        self.assertEqual(self.runs('modes')[0], ['700', '600'], 'modes while the keystore is made')

    def test_a_parent_that_hands_down_a_loose_mode_gives_a_private_password(self):
        # stands in for a default ACL: the password file is 660 before openssl fills it
        self.program(self.bin, 'openssl', '#!/bin/sh\n'
                     '[ "$1" != rand ] || chmod 660 "$LOOSE"\nexec /usr/bin/openssl "$@"\n')
        self.make_ok(self.env(LOOSE=os.path.join(self.dir + '.part', 'keystore.pass')))
        self.assert_whole_set(self.dir)
        self.assertEqual(self.runs('modes')[0], ['700', '600'], 'modes while the keystore is made')

    # ---- the backup note ----
    def test_the_backup_note_names_the_folder_and_what_a_loss_costs(self):
        r = self.make_ok()
        self.assertEqual(r.stderr, (
            '%s: the release keys of this server are in %s\n'
            '%s: make a backup copy of this folder and keep it private; without it, '
            'every phone must uninstall the app and install it again, and loses what is only on that phone\n') % (ME, os.path.realpath(self.dir), ME))

    # ---- the containers ----
    def test_the_two_container_runs_have_exactly_the_pinned_argv(self):
        self.make_ok()
        part = os.path.realpath(self.parent) + '/release-keys.part'
        caps = ['run', '--rm', '--pull', 'never', '--network', 'none', '--memory', '512m', '--memory-swap', '512m',
                '--pids-limit', '256', '--user', '%d:%d' % (os.getuid(), os.getgid())]
        store = ['-keystore', '/keys/keystore.p12', '-storetype', 'PKCS12', '-storepass:file', '/keys/keystore.pass',
                 '-alias', 'breaker']
        self.assertEqual(self.runs(), [
            caps + ['-v', part + ':/keys', IMAGE, 'keytool', '-genkeypair'] + store
            + ['-keyalg', 'RSA', '-keysize', '4096', '-sigalg', 'SHA256withRSA', '-validity', '18250',
               '-dname', 'CN=Breaker'],
            caps + ['-v', part + ':/keys:ro', IMAGE, 'keytool', '-list'] + store,
        ])

    def test_the_keystore_lives_thirty_years_or_more(self):
        self.make_ok()
        argv = self.runs()[0]
        self.assertGreaterEqual(int(argv[argv.index('-validity') + 1]), 30 * 366)

    def test_the_manifest_key_is_never_in_a_folder_a_container_sees(self):
        self.make_ok()
        self.assertEqual(self.runs('listing'), [['keystore.pass'], ['keystore.p12', 'keystore.pass']])

    def test_the_signer_image_can_be_named_and_docker_may_come_from_the_environment(self):
        r = self.run_script(['--dir', self.dir, '--signer-image', 'other/image:9'],
                            self.env(DEPLOY_DOCKER='fakedocker'))
        self.assertEqual(r.returncode, 0, r.stderr)
        for argv in self.runs():
            self.assertIn('other/image:9', argv)
            self.assertNotIn(IMAGE, argv)

    # ---- secrets appear nowhere ----
    def test_no_secret_in_an_argument_the_environment_or_the_output(self):
        r = self.make_ok(self.wrapped_env())
        records = r.stdout.encode() + r.stderr.encode()
        for name in os.listdir(self.rec):
            records += self.read(self.rec, name)
        self.assertIn(b'openssl', records, 'the records are empty')
        secrets = [self.read(self.dir, 'keystore.pass').strip()]
        secrets += [ln for ln in self.read(self.dir, 'manifest.key').splitlines() if not ln.startswith(b'-----')]
        self.assertEqual([len(s) >= 32 for s in secrets], [True] * len(secrets))
        self.assertEqual(sum(s in records for s in secrets), 0, 'a secret reached a record')

    def test_a_failing_container_leaks_nothing(self):
        for flag in ('STUB_FAIL_GEN', 'STUB_FAIL_LIST'):
            r = self.run_script(env=self.env(**{flag: '1'}))
            password = self.read(self.dir + '.part', 'keystore.pass').decode().strip()
            self.assertEqual(r.returncode, 1)
            self.assertFalse(password in r.stdout + r.stderr, flag)

    # ---- cut short ----
    def test_a_run_cut_short_after_any_step_leaves_no_half_set_and_the_next_run_is_whole(self):
        self.make_ok(self.wrapped_env())
        steps = len(self.read(self.rec, 'calls').splitlines())
        self.assertTrue(5 < steps < 60, steps)
        cut_before_the_rename = 0
        cases = [{'KILL_AT': str(n)} for n in range(1, steps + 1)]
        cases += [{'STUB_KILL_AFTER': 'gen'}, {'STUB_KILL_AFTER': 'list'}]
        for i, case in enumerate(cases):
            with self.subTest(case=case):
                self.parent = self.path('cut%d' % i)
                self.rec = self.path('rec%d' % i)
                os.mkdir(self.parent)
                os.mkdir(self.rec)
                self.dir = os.path.join(self.parent, 'release-keys')
                part = self.dir + '.part'
                r = self.run_script(env=self.wrapped_env(**case))
                self.assertEqual(r.returncode, -9, 'the run ended by itself')
                self.assertEqual(r.stdout, '')
                if os.path.exists(self.dir):
                    self.assert_whole_set(self.dir)
                    self.assertEqual(self.run_script().stdout, 'present\n')
                    continue
                cut_before_the_rename += 1
                left = self.snapshot(part)
                again = self.run_script()
                self.assertEqual((again.returncode, again.stdout), (0, 'made\n'), again.stderr)
                self.assert_whole_set(self.dir)
                self.assertFalse(os.path.exists(part))
                self.assertEqual(self.snapshot(part + '.1'), left, 'the leftover changed')
                for name in set(left) & {'keystore.pass', 'manifest.key'}:
                    if left[name][3]:
                        self.assertFalse(self.read(self.dir, name) == left[name][3], 'the new set uses the leftover: ' + name)
        self.assertGreaterEqual(cut_before_the_rename, steps - 1)

    def test_a_leftover_moves_to_the_first_free_number_and_the_run_says_so(self):
        for name in ('release-keys.part', 'release-keys.part.1'):
            os.mkdir(os.path.join(self.parent, name))
        os.symlink('nowhere', self.dir + '.part.2')
        r = self.make_ok()
        self.assertEqual(sorted(os.listdir(self.parent)), [
            'release-keys', 'release-keys.part.1', 'release-keys.part.2', 'release-keys.part.3'])
        self.assertTrue(os.path.islink(self.dir + '.part.2'))
        self.assertTrue(r.stderr.startswith(
            '%s: an unfinished run left files; they are kept in %s.part.3; '
            'they can hold private keys, so keep them private\n' % (ME, os.path.realpath(self.dir))), r.stderr)

    def test_a_leftover_that_is_a_link_is_moved_and_its_target_is_not_written(self):
        target = self.path('target')
        os.mkdir(target)
        os.symlink(target, self.dir + '.part')
        self.make_ok()
        self.assert_whole_set(self.dir)
        self.assertTrue(os.path.islink(self.dir + '.part.1'))
        self.assertEqual(os.listdir(target), [])

    def test_the_files_reach_the_disk_before_the_folder_gets_its_name(self):
        self.make_ok(self.wrapped_env())
        calls = [ln.split(' ')[0] for ln in self.read(self.rec, 'calls').decode().splitlines()]
        self.assertEqual(calls[-3:], ['sync', 'mv', 'sync'])

    def test_the_new_name_of_the_folder_reaches_the_disk_before_made_is_said(self):
        self.make_ok(self.wrapped_env())
        self.assertEqual(self.read(self.rec, 'calls').decode().splitlines()[-1],
                         'sync -- ' + os.path.realpath(self.parent))
        self.program(self.bin, 'sync', '#!/bin/sh\n[ "$2" != "$NO_SYNC" ] || exit 1\nexec /usr/bin/sync "$@"\n')
        other = self.path('other')
        os.mkdir(other)
        r = self.run_script(['--dir', os.path.join(other, 'release-keys'), '--docker-bin', 'fakedocker'],
                            self.env(NO_SYNC=os.path.realpath(other)))
        self.assert_refused(r, 'the name of the release keys folder cannot be written to the disk')
        self.assert_whole_set(os.path.join(other, 'release-keys'))

    def test_a_second_run_at_the_same_time_is_refused(self):
        fd = os.open(self.parent, os.O_RDONLY)
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            self.assert_refused(self.run_script(), 'another run is making the release keys')
        finally:
            os.close(fd)
        self.assertEqual(os.listdir(self.parent), [])
        self.make_ok()

    # ---- half sets and wrong sets ----
    def half_set(self, change, reason):
        """A whole set, changed in one way, is refused; nothing in it or beside it changes."""
        n = len(os.listdir(self.root))
        self.parent = self.path('half%d' % n)
        os.mkdir(self.parent)
        self.dir = os.path.join(self.parent, 'release-keys')
        self.make_ok()
        change(self.dir)
        started = len(self.runs())
        before = self.snapshot(self.dir) if not os.path.islink(self.dir) else None
        beside = sorted(os.listdir(self.parent))
        self.assert_refused(self.run_script(), reason)
        self.assertEqual(sorted(os.listdir(self.parent)), beside)
        self.assertEqual(len(self.runs()), started, 'a container started')
        if before is not None:
            self.assertEqual(self.snapshot(self.dir), before)

    def test_a_set_that_lacks_one_file_is_refused_by_name(self):
        for name in MODES:
            with self.subTest(name=name):
                self.half_set(lambda d: os.rename(os.path.join(d, name), self.path('moved-' + name)),
                              'the release keys folder has no %s; put your backup copy back' % name)

    def test_an_empty_file_is_refused(self):
        for name in MODES:
            with self.subTest(name=name):
                self.half_set(lambda d: os.truncate(os.path.join(d, name), 0),
                              '%s in the release keys folder is empty; put your backup copy back' % name)

    def test_a_link_in_the_place_of_a_file_is_refused(self):
        for name in MODES:
            def change(d):
                kept = os.path.join(self.parent, 'real')
                os.rename(os.path.join(d, name), kept)
                os.symlink(kept, os.path.join(d, name))
            with self.subTest(name=name):
                self.half_set(change, '%s in the release keys folder is not a regular file' % name)

    def test_a_wrong_mode_is_refused(self):
        for name, mode in MODES.items():
            for wrong in (0o640, 0o666, 0o400):
                with self.subTest(name=name, wrong=oct(wrong)):
                    self.half_set(lambda d: os.chmod(os.path.join(d, name), wrong),
                                  'the mode of %s in the release keys folder is not %o' % (name, mode))

    def test_a_folder_with_a_wrong_mode_is_refused(self):
        for wrong in (0o750, 0o755):
            self.half_set(lambda d: os.chmod(d, wrong), 'the mode of the release keys folder is not 700')

    def test_a_link_or_a_file_in_the_place_of_the_folder_is_refused(self):
        def link(d):
            os.rename(d, d + '.real')
            os.symlink(d + '.real', d)
        self.half_set(link, 'the release keys folder is a link')
        self.dir = self.path('plain')
        with open(self.dir, 'w') as fh:
            fh.write('x')
        self.assert_refused(self.run_script(), 'the release keys folder is not a folder')

    # ---- the public line belongs to the private key, and all of it to the caller ----
    def other_set(self):
        mine = self.parent, self.dir
        self.parent = self.path('another%d' % len(os.listdir(self.root)))
        os.mkdir(self.parent)
        self.dir = os.path.join(self.parent, 'release-keys')
        self.make_ok()
        made = self.dir
        self.parent, self.dir = mine
        return made

    def put(self, folder, name, data):
        with open(os.path.join(folder, name), 'r+b') as fh:
            fh.write(data)
            fh.truncate()

    def test_a_key_file_of_another_set_is_refused(self):
        other = self.other_set()
        for name in ('update_keys.txt', 'manifest.key'):
            with self.subTest(name=name):
                self.half_set(lambda d: self.put(d, name, self.read(other, name)),
                              'update_keys.txt in the release keys folder does not hold the public key of '
                              'manifest.key; put your backup copy back')

    def test_a_public_line_that_is_only_a_comment_or_a_part_of_a_line_is_refused(self):
        for before, after in ((b'# ', b''), (b'x', b''), (b'', b'x')):
            with self.subTest(before=before, after=after):
                self.half_set(lambda d: self.put(d, 'update_keys.txt', before
                                                 + self.read(d, 'update_keys.txt').strip() + after + b'\n'),
                              'update_keys.txt in the release keys folder does not hold the public key of '
                              'manifest.key; put your backup copy back')

    def test_a_list_that_holds_the_line_among_others_is_present(self):
        other = self.read(self.other_set(), 'update_keys.txt')
        self.make_ok()
        mine = self.read(self.dir, 'update_keys.txt').strip()
        for text in (other + mine + b'\n', b'# two keys\r\n\r\n \t' + mine + b' \r\n' + other, mine):
            with self.subTest(text=text):
                self.put(self.dir, 'update_keys.txt', text)
                r = self.run_script()
                self.assertEqual((r.returncode, r.stdout, r.stderr), (0, 'present\n', ''))

    def test_a_manifest_key_that_is_no_ed25519_private_key_is_refused(self):
        def key(*args):
            return subprocess.run(['openssl'] + list(args), capture_output=True, timeout=60, check=True).stdout
        for text in (b'garbage\n', key('genpkey', '-algorithm', 'X25519'),
                     key('genpkey', '-algorithm', 'ED25519', '-aes-256-cbc', '-pass', 'pass:word')):
            with self.subTest(size=len(text)):
                self.half_set(lambda d: self.put(d, 'manifest.key', text),
                              'manifest.key in the release keys folder is not an Ed25519 private key; '
                              'put your backup copy back')

    def test_without_openssl_the_keys_are_not_blamed(self):
        self.make_ok()
        few = self.path('few')
        os.mkdir(few)
        for name in ('sh', 'dirname', 'basename', 'stat', 'id', 'tr', 'grep', 'flock', 'sync'):
            os.symlink(shutil.which(name), os.path.join(few, name))
        self.assert_refused(self.run_script(env=self.env(PATH=few)), 'openssl is not available')

    def test_a_folder_or_a_file_of_another_user_is_refused(self):
        self.make_ok()
        self.program(self.bin, 'stat', '#!/bin/sh\nfor last in "$@"; do :; done\n'
                     'if [ "$2" = %u ] && [ "$last" = "$ODD" ]; then echo 4242; exit 0; fi\n'
                     'exec /usr/bin/stat "$@"\n')
        real = os.path.realpath(self.dir)
        before = self.snapshot(self.dir)
        self.assert_refused(self.run_script(env=self.env(ODD=real)), 'another user owns the release keys folder')
        for name in MODES:
            with self.subTest(name=name):
                self.assert_refused(self.run_script(env=self.env(ODD=os.path.join(real, name))),
                                    'another user owns %s in the release keys folder' % name)
        self.assertEqual(self.snapshot(self.dir), before)
        self.assertEqual(self.run_script().stdout, 'present\n')

    def test_a_set_that_goes_wrong_while_it_is_made_does_not_speak_of_a_backup_copy(self):
        self.program(self.bin, 'emptydocker', STUB.replace(
            'exit 0\n', '[ "$mode" != list ] || : > "$host/keystore.pass"\nexit 0\n'))
        r = self.run_script(['--dir', self.dir, '--docker-bin', 'emptydocker'])
        self.assert_refused(r, 'keystore.pass in the release keys folder is empty')
        self.assertFalse(os.path.lexists(self.dir))

    def test_an_empty_folder_is_refused(self):
        os.mkdir(self.dir, 0o700)
        self.assert_refused(self.run_script(), 'the release keys folder has no keystore.p12; put your backup copy back')
        self.assertEqual(os.listdir(self.dir), [])

    # ---- failing steps: no folder under the final name ----
    def test_a_failing_step_is_refused_and_the_final_name_stays_free(self):
        made = 'the signer image could not make the keystore'
        for flag, reason in (('STUB_FAIL_GEN', made), ('STUB_NO_OUT', made),
                             ('STUB_FAIL_LIST', 'the keystore does not open with its password')):
            with self.subTest(flag=flag):
                r = self.run_script(env=self.env(**{flag: '1'}))
                self.assertEqual((r.returncode, r.stdout), (1, ''))
                self.assertEqual(r.stderr.splitlines()[-1], '%s: refused: %s' % (ME, reason))
                self.assertFalse(os.path.lexists(self.dir))

    def test_a_folder_inside_a_source_checkout_is_refused_with_the_reason(self):
        reason = ('the release keys folder must be outside a source checkout; keep the service key file, and so this '
                  'folder, where no .git is above it, or set BREAKER_APP_RELEASE_BASE=none to publish no app')
        git = os.path.join(self.parent, '.git')
        os.mkdir(git)
        for _ in range(3):
            self.assert_refused(self.run_script(), reason)
        self.assertEqual(os.listdir(self.parent), ['.git'], 'a refused run left files')
        below = os.path.join(self.parent, 'a', 'b')
        os.makedirs(below)
        self.assert_refused(self.run_script(['--dir', os.path.join(below, 'release-keys'), '--docker-bin',
                                             'fakedocker']), reason)
        self.assertEqual(os.listdir(below), [])
        os.rename(git, self.path('moved-git'))
        os.symlink('nowhere', git)
        self.assert_refused(self.run_script(), reason)
        self.assertEqual(self.runs(), [], 'a container started')

    def test_a_set_that_exists_is_used_also_inside_a_source_checkout(self):
        self.make_ok()
        os.mkdir(os.path.join(self.parent, '.git'))
        self.assertEqual(self.run_script().stdout, 'present\n')

    def test_a_missing_docker_program_is_refused_before_anything_is_made(self):
        self.assert_refused(self.run_script(['--dir', self.dir, '--docker-bin', 'no-such-docker']),
                            'docker is not available')
        self.assertEqual(os.listdir(self.parent), [])

    def test_a_missing_parent_folder_is_refused_and_not_made(self):
        self.assert_refused(self.run_script(['--dir', self.path('nope', 'release-keys'), '--docker-bin', 'fakedocker']),
                            'the folder that holds the release keys folder does not exist')
        self.assertFalse(os.path.exists(self.path('nope')))

    def test_a_path_docker_cannot_mount_is_refused(self):
        odd = self.path('a:b')
        os.mkdir(odd)
        self.assert_refused(self.run_script(['--dir', os.path.join(odd, 'release-keys'), '--docker-bin', 'fakedocker']),
                            'the path of the release keys folder is not usable')
        self.assertEqual(os.listdir(odd), [])

    def test_a_folder_name_that_names_no_new_folder_is_refused(self):
        for value in ('/', '.', '..', self.parent + '/..'):
            with self.subTest(value=value):
                self.assert_refused(self.run_script(['--dir', value, '--docker-bin', 'fakedocker']),
                                    'the path of the release keys folder is not usable')

    # ---- usage ----
    def test_each_usage_error_exits_2_with_nothing_made(self):
        d = ['--dir', self.dir]
        cases = [[], ['--dir'], ['--dir', ''], d + d, d + ['--bogus'], d + ['stray'], d + ['--signer-image'],
                 d + ['--signer-image', ''], d + ['--signer-image', '--privileged'], d + ['--docker-bin'],
                 d + ['--docker-bin', '']]
        for args in cases:
            with self.subTest(args=args):
                r = self.run_script(args)
                self.assertEqual((r.returncode, r.stdout), (2, ''), r.stderr)
                self.assertTrue(r.stderr.startswith(ME + ': '), r.stderr)
                self.assertNotIn('refused', r.stderr)
                self.assertEqual(os.listdir(self.parent), [])

    # ---- the script text ----
    def test_the_script_deletes_nothing(self):
        with open(SCRIPT) as fh:
            code = [ln for ln in fh.read().split('\n') if not ln.lstrip().startswith('#')]
        text = '\n'.join(code).replace('run --rm ', 'run ')
        self.assertIsNone(re.search(r'\b(rm|rmdir|unlink|shred|truncate)\b|-delete', text))

    def test_the_key_script_header_names_the_owners_server_as_a_right_place(self):
        with open(os.path.join(SCRIPTS, 'make-manifest-key.sh')) as fh:
            head = fh.read().split('\numask 077\n')[0]
        flat = ' '.join(head.replace('#', ' ').split())
        self.assertIn("Owner's machine only. The owner's own Breaker server is such a machine: "
                      'server-keys.sh runs this script there.', flat)
        self.assertIn('Never run it on a build host or in CI', flat)


if __name__ == '__main__':
    unittest.main()
