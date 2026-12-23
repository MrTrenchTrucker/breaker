"""Attack tests for scripts/server-keys.sh and the make-manifest-key.sh it runs.

They try to lose, change, read or replace a release key: a kill or a failure at
each command, runs at the same time, a full disk, planted names, umasks, a set
put back from a backup, another owner, odd file times.

A small stand-in sits in front of every program the scripts call. A stub takes
the place of docker and keytool. Real openssl makes throwaway keys. The stand-ins
for rm and rmdir only record: this file and its runs remove nothing.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_server_keys_attacks.py
"""
import base64
import hashlib
import os
import resource
import shutil
import signal
import stat
import subprocess
import tempfile
import time
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, '..', '..', '..', '..'))
SCRIPTS = os.path.join(ROOT, 'server', 'modules', 'deploy', 'scripts')
SCRIPT = os.path.join(SCRIPTS, 'server-keys.sh')
KEY_SCRIPT = os.path.join(SCRIPTS, 'make-manifest-key.sh')

MODES = {'keystore.p12': 0o600, 'keystore.pass': 0o600, 'manifest.key': 0o600, 'update_keys.txt': 0o644}
PROGRAMS = ('dirname', 'basename', 'stat', 'chmod', 'openssl', 'flock', 'sync', 'mv', 'mkdir', 'wc', 'tr', 'cat',
            'mktemp', 'head', 'grep', 'tail', 'id', 'sh', 'date')

# In front of one program. It counts its own calls; at call HIT_CALL of program
# HIT_NAME it does HIT_DO: fail (the program does not run), kill (it runs, then the
# script alone gets SIGKILL and its children go on), or a shell line, run first.
# A program that is called without end has its whole process group stopped.
FRONT = r'''#!/bin/sh
echo "%(name)s $*" >> "$REC/calls"
n=1
# mkdir takes each number once, also when two calls run side by side in a pipe
while ! /usr/bin/mkdir "$REC/%(name)s.$n" 2>/dev/null; do
    n=$((n + 1))
    [ "$n" -lt 150 ] || kill -KILL 0
done
if [ "$HIT_NAME" = "%(name)s" ] && [ "$n" -eq "$HIT_CALL" ]; then
    case "$HIT_DO" in
        fail) exit 1 ;;
        kill)
            %(real)s "$@"
            rc=$?
            read -r _ _ _ _ group _ < /proc/$$/stat
            kill -KILL "$group"
            exit $rc ;;
        *) eval "$HIT_DO" ;;
    esac
fi
exec %(real)s "$@"
'''

RECORD_ONLY = r'''#!/bin/sh
{ printf '%%s\n' "$@" >> "$REC/%(name)s.args"; } 2>/dev/null
exit 0
'''

# docker and keytool. It enters the mounted folder first, so it follows the folder
# and not its name, as a mount does. With HOLD set it waits, for a bounded time,
# until that file is there, and writes the keystore after that.
DOCKER = r'''#!/bin/sh
mode=""; vol=""; prev=""
for a in "$@"; do
    case "$a" in -genkeypair) mode=gen ;; -list) mode=list ;; esac
    [ "$prev" = "-v" ] && vol="$a"
    prev="$a"
done
cd "${vol%%:*}" || exit 8
sum=$(/usr/bin/sha256sum < keystore.pass)
if [ "$mode" = gen ]; then
    if [ -n "$HOLD" ]; then
        : > "$HOLD.waiting"
        n=0
        while [ ! -e "$HOLD" ] && [ $n -lt 200 ]; do n=$((n+1)); /usr/bin/sleep 0.1; done
    fi
    echo "P12 $sum" > keystore.p12 || exit 7
    [ -z "$HOLD" ] || : > "$HOLD.done"
    exit 0
fi
[ "$(/usr/bin/cat keystore.p12)" = "P12 $sum" ]
'''


class Attack(unittest.TestCase):
    def setUp(self):
        self.root = tempfile.mkdtemp(prefix='server-keys-attack-')
        self.bin = self.path('bin')
        self.plain = self.path('plain')
        for d in (self.bin, self.plain):
            os.mkdir(d)
            for name in ('rm', 'rmdir'):
                self.program(d, name, RECORD_ONLY % {'name': name})
            self.program(d, 'fakedocker', DOCKER)
        for name in PROGRAMS:
            self.program(self.bin, name, FRONT % {'name': name, 'real': shutil.which(name)})
        self.fresh(0)

    def path(self, *parts):
        return os.path.join(self.root, *parts)

    def program(self, folder, name, text):
        p = os.path.join(folder, name)
        with open(p, 'w') as fh:
            fh.write(text)
        os.chmod(p, 0o755)

    def fresh(self, n):
        """A new parent folder, record folder and temp folder for one case."""
        self.case = self.path('case%s' % n)
        self.parent = os.path.join(self.case, 'etc-breaker')
        self.rec = os.path.join(self.case, 'rec')
        self.tmp = os.path.join(self.case, 'tmp')
        for d in (self.case, self.parent, self.rec, self.tmp):
            os.mkdir(d)
        self.dir = os.path.join(self.parent, 'release-keys')
        self.part = self.dir + '.part'

    def env(self, folder=None, **extra):
        e = {'PATH': (folder or self.bin) + ':/usr/bin:/bin', 'TMPDIR': self.tmp, 'REC': self.rec, 'LC_ALL': 'C'}
        e.update(extra)
        return e

    def start(self, argv=None, env=None, **kw):
        return subprocess.Popen(argv or ['/bin/sh', SCRIPT, '--dir', self.dir, '--docker-bin', 'fakedocker'],
                                env=env or self.env(), stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE, text=True, start_new_session=True, **kw)

    def run_script(self, argv=None, env=None, **kw):
        """Ends only when the children of the run are gone too."""
        p = self.start(argv, env, **kw)
        try:
            out, err = p.communicate(timeout=60)
        except subprocess.TimeoutExpired:
            os.killpg(p.pid, signal.SIGKILL)
            raise
        self.wait_until_gone(p)
        return subprocess.CompletedProcess(p.args, p.returncode, out, err)

    def wait_until_gone(self, p):
        """A key script whose caller got a kill holds none of the pipes: ask for the process group."""
        for _ in range(400):
            try:
                os.killpg(p.pid, 0)
            except ProcessLookupError:
                return
            time.sleep(0.05)
        os.killpg(p.pid, signal.SIGKILL)
        self.fail('a process of the run did not end')

    def wait_for(self, path):
        for _ in range(200):
            if os.path.exists(path):
                return
            time.sleep(0.05)
        self.fail('not there in time: ' + os.path.basename(path))

    def read(self, *parts):
        with open(os.path.join(*parts), 'rb') as fh:
            return fh.read()

    def write(self, path, text):
        with open(path, 'w') as fh:
            fh.write(text)

    def snapshot(self, folder):
        snap = {'.': oct(os.lstat(folder).st_mode)}
        for name in sorted(os.listdir(folder)):
            st = os.lstat(os.path.join(folder, name))
            snap[name] = (oct(st.st_mode), st.st_ino, st.st_mtime_ns, self.read(folder, name))
        return snap

    def public_line(self, key):
        der = subprocess.run(['/usr/bin/openssl', 'pkey', '-in', key, '-pubout', '-outform', 'DER'],
                             capture_output=True, timeout=60).stdout
        self.assertEqual(len(der), 44, 'not a whole key')
        return base64.b64encode(der[12:]) + b'\n'

    def assert_whole(self, folder):
        self.assertEqual(stat.S_IMODE(os.lstat(folder).st_mode), 0o700)
        self.assertEqual({n: stat.S_IMODE(os.lstat(os.path.join(folder, n)).st_mode) for n in os.listdir(folder)}, MODES)
        password = self.read(folder, 'keystore.pass')
        self.assertEqual(len(password), 65)
        self.assertIn(hashlib.sha256(password).hexdigest().encode(), self.read(folder, 'keystore.p12'))
        self.assertTrue(self.read(folder, 'update_keys.txt') == self.public_line(os.path.join(folder, 'manifest.key')),
                        'the public line belongs to another key')

    def make(self, **kw):
        r = self.run_script(**kw)
        self.assertEqual((r.returncode, r.stdout), (0, 'made\n'), r.stderr)
        self.assert_whole(self.dir)
        return r

    def assert_refused(self, r):
        self.assertEqual((r.returncode, r.stdout), (1, ''), r.stderr)
        self.assertIn(': refused: ', r.stderr)

    def calls_of_a_good_run(self):
        """(program, number of its call), without the walk up the folders: it has a test of its own."""
        self.make()
        out = []
        for line in self.read(self.rec, 'calls').decode().splitlines():
            name = line.split(' ')[0]
            # echo in the stand-in writes the \\r and \\v of tr as line ends
            if name not in PROGRAMS:
                continue
            out.append((name, 1 + sum(n == name for n, _ in out)))
        out = [(name, call) for name, call in out if name != 'dirname' or call <= 3]
        self.assertTrue(30 < len(out) < 60, len(out))
        return out


class AttacksThatMustFail(Attack):
    # ---- a kill and a failure at each command ----
    def test_a_kill_of_the_script_alone_after_any_command_loses_and_mixes_nothing(self):
        for i, (name, call) in enumerate(self.calls_of_a_good_run(), 1):
            with self.subTest(name=name, call=call):
                self.fresh(i)
                r = self.run_script(env=self.env(HIT_NAME=name, HIT_CALL=str(call), HIT_DO='kill'))
                self.assertEqual((r.returncode, r.stdout), (-9, ''), r.stderr)
                if os.path.lexists(self.dir):
                    self.assert_whole(self.dir)
                    before = self.snapshot(self.dir)
                    self.assertEqual(self.run_script().stdout, 'present\n')
                    self.assertEqual(self.snapshot(self.dir), before)
                    continue
                left = self.snapshot(self.part) if os.path.exists(self.part) else None
                self.make()
                if left is None:
                    self.assertEqual(os.listdir(self.parent), ['release-keys'])
                    continue
                self.assertEqual(self.snapshot(self.part + '.1'), left)
                for key in {'keystore.pass', 'manifest.key'} & set(left):
                    self.assertFalse(self.read(self.dir, key) == left[key][3], 'a leftover key is in use: ' + key)

    def test_a_failure_of_any_command_never_gives_a_half_set_its_name(self):
        for i, (name, call) in enumerate(self.calls_of_a_good_run(), 1):
            with self.subTest(name=name, call=call):
                self.fresh(i)
                r = self.run_script(env=self.env(HIT_NAME=name, HIT_CALL=str(call), HIT_DO='fail'))
                if r.returncode == 0:
                    self.assertEqual(r.stdout, 'made\n')
                    self.assert_whole(self.dir)
                else:
                    self.assert_refused(r)
                    # the last step, the name on the disk, fails after the rename: a whole set
                    if os.path.lexists(self.dir):
                        self.assertEqual(name, 'sync')
                        self.assert_whole(self.dir)

    def test_a_signal_while_the_keystore_is_made_leaves_the_final_name_free(self):
        signals = (signal.SIGTERM, signal.SIGHUP, signal.SIGINT)

        def default():
            for one in signals:
                signal.signal(one, signal.SIG_DFL)
        for sig in signals:
            with self.subTest(sig=sig.name):
                self.fresh(sig.name)
                hold = os.path.join(self.case, 'go')
                p = self.start(env=self.env(HOLD=hold), preexec_fn=default)
                self.wait_for(hold + '.waiting')
                os.killpg(p.pid, sig)
                out, _ = p.communicate(timeout=60)
                self.wait_until_gone(p)
                self.assertNotEqual(p.returncode, 0)
                self.assertEqual(out, '')
                self.assertFalse(os.path.lexists(self.dir))
                self.make()

    # ---- two runs ----
    def test_a_run_beside_a_working_run_is_refused_under_each_name_of_the_folder(self):
        os.symlink(self.parent, os.path.join(self.case, 'other-name'))
        hold = os.path.join(self.case, 'go')
        first = self.start(env=self.env(HOLD=hold))
        self.wait_for(hold + '.waiting')
        before = self.snapshot(self.part)
        for d in (self.dir, os.path.join(self.case, 'other-name', 'release-keys')):
            r = self.run_script(['/bin/sh', SCRIPT, '--dir', d, '--docker-bin', 'fakedocker'])
            self.assert_refused(r)
            self.assertIn('another run is making the release keys', r.stderr)
        self.assertEqual(self.snapshot(self.part), before)
        self.write(hold, '')
        self.assertEqual(first.communicate(timeout=60)[0], 'made\n')
        self.assert_whole(self.dir)
        self.assertEqual(self.run_script().stdout, 'present\n')
        self.assertEqual(os.listdir(self.parent), ['release-keys'])

    def test_a_container_that_outlives_its_killed_run_writes_only_into_the_leftover(self):
        hold = os.path.join(self.case, 'go')
        first = self.start(env=self.env(HOLD=hold))
        self.wait_for(hold + '.waiting')
        os.kill(first.pid, signal.SIGKILL)
        first.wait(timeout=60)
        self.make()
        before = self.snapshot(self.dir)
        self.write(hold, '')
        self.wait_for(hold + '.done')
        first.communicate(timeout=60)
        self.wait_until_gone(first)
        self.assertEqual(self.snapshot(self.dir), before)
        self.assertEqual(sorted(os.listdir(self.part + '.1')), ['keystore.p12', 'keystore.pass'])

    def test_a_key_script_that_outlives_its_killed_run_keeps_the_lock(self):
        go = os.path.join(self.case, 'go')
        wait = ': > "%s.waiting"; n=0; while [ ! -e "%s" ] && [ $n -lt 200 ]; do n=$((n+1)); /usr/bin/sleep 0.1; done'
        first = self.start(env=self.env(HIT_NAME='mktemp', HIT_CALL='1', HIT_DO=wait % (go, go)))
        self.wait_for(go + '.waiting')
        os.kill(first.pid, signal.SIGKILL)
        first.wait(timeout=60)
        r = self.run_script()
        self.assert_refused(r)
        self.assertIn('another run is making the release keys', r.stderr)
        self.write(go, '')
        first.communicate(timeout=60)
        self.wait_until_gone(first)
        self.make()

    # ---- a full disk ----
    def test_a_disk_that_fills_up_at_any_file_is_refused_and_the_next_run_is_whole(self):
        def limit(size):
            def apply():
                signal.signal(signal.SIGXFSZ, signal.SIG_IGN)
                resource.setrlimit(resource.RLIMIT_FSIZE, (size, size))
            return apply
        # a password is 65 bytes, the stub's keystore 72, a manifest key 119
        for size in (0, 1, 64, 65, 71, 72, 118):
            with self.subTest(size=size):
                self.fresh(size + 1)
                self.assert_refused(self.run_script(env=self.env(self.plain), preexec_fn=limit(size)))
                self.assertFalse(os.path.lexists(self.dir))
                self.make()
        self.fresh('enough')
        self.make(env=self.env(self.plain), preexec_fn=limit(1024))

    # ---- planted names ----
    def test_a_planted_link_to_nothing_is_not_followed(self):
        nowhere = os.path.join(self.case, 'nowhere')
        os.symlink(nowhere, self.dir)
        self.assert_refused(self.run_script())
        self.assertFalse(os.path.lexists(nowhere))
        self.assertEqual(os.listdir(self.parent), ['release-keys'])

    def test_a_name_that_appears_while_the_keys_are_made_is_kept(self):
        outside = os.path.join(self.case, 'outside')
        os.mkdir(outside)
        plants = {'a full folder': 'mkdir "$KEYS"; echo x > "$KEYS/mine"',
                  'a file': 'echo x > "$KEYS"',
                  'a link to a folder': 'ln -s "%s" "$KEYS"' % outside,
                  'a link to nothing': 'ln -s nowhere "$KEYS"'}
        for what, line in plants.items():
            with self.subTest(what=what):
                self.fresh(what.replace(' ', '-'))
                line = 'PATH=/usr/bin; KEYS="%s"; %s' % (self.dir, line)
                self.assert_refused(self.run_script(env=self.env(HIT_NAME='sync', HIT_CALL='1', HIT_DO=line)))
                st = os.lstat(self.dir)
                if what == 'a full folder':
                    self.assertEqual(os.listdir(self.dir), ['mine'])
                elif what == 'a file':
                    self.assertEqual(self.read(self.dir), b'x\n')
                else:
                    self.assertTrue(stat.S_ISLNK(st.st_mode))
                self.assertEqual(os.listdir(outside), [])
                self.assertEqual(sorted(os.listdir(self.part)), sorted(MODES))

    def test_a_link_planted_at_the_key_path_while_the_key_is_made_is_not_written_through(self):
        for there in (False, True):
            with self.subTest(there=there):
                self.fresh('link-%s' % there)
                out = os.path.join(self.parent, 'manifest.key')
                outside = os.path.join(self.case, 'outside')
                if there:
                    self.write(outside, 'mine')
                plant = '/usr/bin/ln -s "%s" "%s"' % (outside, out)
                r = self.run_script(['/bin/sh', KEY_SCRIPT, '--out', out],
                                    self.env(HIT_NAME='mktemp', HIT_CALL='1', HIT_DO=plant))
                self.assert_refused(r)
                self.assertEqual(os.path.exists(outside), there)
                if there:
                    self.assertEqual(self.read(outside), b'mine')

    def test_a_folder_or_a_pipe_in_the_place_of_a_file_is_refused(self):
        for make in (os.mkdir, os.mkfifo):
            for name in MODES:
                with self.subTest(make=make.__name__, name=name):
                    self.fresh(make.__name__ + name)
                    self.make()
                    os.rename(os.path.join(self.dir, name), os.path.join(self.case, 'kept'))
                    make(os.path.join(self.dir, name))
                    r = self.run_script()
                    self.assert_refused(r)
                    self.assertIn(name + ' in the release keys folder is not a regular file', r.stderr)

    # ---- umask, backups, time ----
    def test_no_umask_changes_a_mode(self):
        for mask in ('000', '022', '0777'):
            with self.subTest(mask=mask):
                self.fresh(mask)
                self.make(argv=['/bin/sh', '-c', 'umask %s; exec /bin/sh "$@"' % mask, 'sh', SCRIPT, '--dir', self.dir,
                                '--docker-bin', 'fakedocker'])

    def test_a_set_put_back_beside_a_leftover_is_used_and_the_leftover_is_not(self):
        self.make()
        backup = os.path.join(self.case, 'backup')
        os.rename(self.dir, backup)
        before = self.snapshot(backup)
        # the good run before it made two of the calls
        self.assert_refused(self.run_script(env=self.env(HIT_NAME='sync', HIT_CALL='3', HIT_DO='fail')))
        left = self.snapshot(self.part)
        os.rename(backup, self.dir)
        self.assertEqual(self.run_script().stdout, 'present\n')
        self.assertEqual(self.snapshot(self.dir), before)
        self.assertEqual(self.snapshot(self.part), left)

    def test_a_backup_put_back_one_folder_too_deep_is_refused_and_makes_no_new_keys(self):
        self.make()
        os.rename(self.dir, os.path.join(self.case, 'backup'))
        os.mkdir(self.dir, 0o700)
        os.rename(os.path.join(self.case, 'backup'), os.path.join(self.dir, 'release-keys'))
        self.assert_refused(self.run_script())
        self.assert_whole(os.path.join(self.dir, 'release-keys'))
        self.assertEqual(os.listdir(self.parent), ['release-keys'])

    def test_the_time_decides_nothing(self):
        self.make()
        calls = self.read(self.rec, 'calls').decode()
        self.assertNotIn('\ndate ', '\n' + calls)
        for when in (1, 4102444800):
            for p in [self.dir] + [os.path.join(self.dir, n) for n in MODES]:
                os.utime(p, (when, when))
            before = self.snapshot(self.dir)
            self.assertEqual(self.run_script().stdout, 'present\n')
            self.assertEqual(self.snapshot(self.dir), before)

    # ---- the copy of the key in the temp folder ----
    def test_the_temp_copy_of_the_manifest_key_is_handed_to_rm(self):
        self.make()
        copies = [os.path.join(d, n) for d, _, names in os.walk(self.tmp) for n in names if n == 'key.pem']
        self.assertEqual(len(copies), 1)
        self.assertTrue(self.read(copies[0]) == self.read(self.dir, 'manifest.key'))
        self.assertIn(copies[0], self.read(self.rec, 'rm.args').decode().splitlines())


class WhatAKeySetMustProve(Attack):
    def test_a_public_line_of_another_key_is_refused(self):
        self.make()
        first = self.dir
        self.fresh('second')
        self.make()
        for name in ('update_keys.txt', 'manifest.key'):
            with self.subTest(name=name):
                mine = self.read(self.dir, name)
                with open(os.path.join(self.dir, name), 'wb') as fh:
                    fh.write(self.read(first, name))
                r = self.run_script()
                with open(os.path.join(self.dir, name), 'wb') as fh:
                    fh.write(mine)
                self.assert_refused(r)
                self.assertIn('update_keys.txt', r.stderr)
        self.assertEqual(self.run_script().stdout, 'present\n')

    def test_a_set_of_another_owner_is_refused(self):
        self.make()
        self.assertEqual(self.run_script().stdout, 'present\n')
        self.program(self.bin, 'id', '#!/bin/sh\necho %d\n' % (os.getuid() + 1))
        self.assert_refused(self.run_script())

    def test_the_new_name_reaches_the_disk_too(self):
        self.make()
        calls = self.read(self.rec, 'calls').decode().splitlines()
        renamed = max(i for i, c in enumerate(calls) if c.startswith('mv '))
        self.assertIn('sync -- ' + os.path.realpath(self.parent), calls[renamed:])

    def test_a_walk_up_the_folders_that_fails_ends(self):
        for call in ('4', '5'):
            with self.subTest(call=call):
                self.fresh('walk' + call)
                r = self.run_script(env=self.env(HIT_NAME='dirname', HIT_CALL=call, HIT_DO='fail'))
                self.assert_refused(r)

    def test_a_public_line_that_cannot_be_written_is_a_refusal(self):
        with open('/dev/full', 'w') as full:
            p = subprocess.run(['/bin/sh', KEY_SCRIPT, '--out', os.path.join(self.parent, 'manifest.key')],
                               env=self.env(), stdin=subprocess.DEVNULL, stdout=full, stderr=subprocess.PIPE, timeout=60)
        self.assertEqual(p.returncode, 1, p.stderr)


if __name__ == '__main__':
    unittest.main()
