"""deploy_publish_own: the app release a server signs with its own keys.

install.sh and update.sh call it when no --apk is given. Here the real
deploy-common.sh, sign-apk.sh, write-manifest.sh, sign-manifest.sh and
serve-release.sh run in temp dirs, with a THROWAWAY Ed25519 key made at run
time. server-keys.sh, fetch-release-apk.sh and docker are stubs that follow the
command lines those two scripts publish and record every call. Nothing real is
started, and nothing leaves the host.

Run: python3 -m pytest tests/unit/server/deploy/test_publish_own.py
"""
import fcntl
import hashlib
import json
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

import test_install
import test_update

REPO_ROOT = Path(__file__).resolve().parents[4]
SCRIPTS = Path(os.environ.get("PUBLISH_OWN_SCRIPTS") or
               REPO_ROOT / "server" / "modules" / "deploy" / "scripts")
ENV_EXAMPLE = REPO_ROOT / "server" / "modules" / "deploy" / ".env.example"

RECIPE = REPO_ROOT / "server" / "modules" / "deploy" / "images" / "apk-signer" / "Dockerfile"
IMAGE = "breaker-apk-signer:" + hashlib.sha256(RECIPE.read_bytes()).hexdigest()[:12]
GITHUB = "https://github.com/owner/repo"
FIRST_ACCOUNT = "install: open %s now and make the first account; it becomes the admin"
GITHUB_BASE = GITHUB + "/releases/download"
BIND = "10.8.0.5"
PORT = "8080"

# server-keys.sh --dir DIR [--signer-image IMG] [--docker-bin NAME]
STUB_KEYS = r"""#!/bin/sh
printf 'server-keys %s\n' "$*" >> "$OWN_LOG"
[ "${OWN_KEYS_RC:-0}" = 0 ] || { echo "server-keys.sh: refused: a set reason" >&2; exit "$OWN_KEYS_RC"; }
dir=$2
if [ -d "$dir" ]; then echo present; exit 0; fi
mkdir -m 700 "$dir"
cp "$OWN_MANIFEST_KEY" "$dir/manifest.key"
printf 'stub keystore\n' > "$dir/keystore.p12"
printf 'stub pass\n' > "$dir/keystore.pass"
printf 'stub public line\n' > "$dir/update_keys.txt"
chmod 600 "$dir/manifest.key" "$dir/keystore.p12" "$dir/keystore.pass"
echo "server-keys.sh: keep a copy of the folder" >&2
echo made
"""

# fetch-release-apk.sh --tag T --release-base URL --keys FILE --out-dir DIR
#                      [--signer-image IMG] [--docker-bin NAME]
STUB_FETCH = r"""#!/bin/sh
printf 'fetch-release-apk %s\n' "$*" >> "$OWN_LOG"
[ "${OWN_FETCH_RC:-0}" = 0 ] || { echo "fetch-release-apk.sh: refused: a set reason" >&2; exit "$OWN_FETCH_RC"; }
case " $* " in *" --probe "*) exit 0 ;; esac
tag=""; keys=""; out=""
while [ $# -gt 0 ]; do
    case "$1" in
        --tag) tag=$2 ;;
        --keys) keys=$2 ;;
        --out-dir) out=$2 ;;
    esac
    shift 2
done
[ -f "$keys" ] || exit 1
mkdir -p "$out"
file="$out/breaker-${tag#app-v}-unsigned.apk"
printf 'PK\003\004app %s' "$tag" > "$file"
printf '%s\n' "$file"
"""

STUB_DOCKER = r"""#!/bin/sh
printf 'docker %s\n' "$*" >> "$OWN_LOG"
case "$1 $2" in
    "image inspect") exit "${OWN_IMAGE_RC:-0}" ;;
    "volume inspect")
        [ -n "${OWN_SITE:-}" ] || exit 1
        printf '%s\n' "$OWN_SITE"; exit 0 ;;
esac
[ "$1" = build ] && exit "${OWN_BUILD_RC:-0}"
io=""; prev=""; mode=""
for a in "$@"; do
    if [ "$prev" = "-v" ]; then
        case "$a" in
            *:/work) io=${a%:/work} ;;
            *:/work:ro) io=${a%:/work:ro} ;;
        esac
    fi
    case "$a" in sign|verify) mode=$a ;; esac
    prev=$a
done
case "$mode" in
    sign)
        [ "${OWN_SIGN_RC:-0}" = 0 ] || exit "$OWN_SIGN_RC"
        cp "$io/in.apk" "$io/out.apk"; printf SIGNED >> "$io/out.apk"; exit 0 ;;
    verify)
        case "$*" in
            *--print-certs*)
                file="$io/${a#/work/}"
                [ "${OWN_CERT_RC:-0}" = 0 ] || exit "$OWN_CERT_RC"
                cert=${OWN_CERT_SERVED:-1}
                case "$file" in "$(cd -P "$OWN_SITE" && pwd -P)"/*) ;; *) cert=1 ;; esac
                printf 'Signer #1 certificate SHA-256 digest: %064d\n' "$cert" ;;
        esac
        exit 0 ;;
esac
exit 9
"""

DRIVER = r"""set -eu
SCRIPT_DIR=$1; ENV_FILE=$2; shift 2
. "$SCRIPT_DIR/deploy-common.sh"
rc=0
if deploy_publish_own "$@"; then rc=0; else rc=$?; fi
echo "the caller goes on"
exit "$rc"
"""

GRADLE = ('android {\n    defaultConfig {\n        versionCode = %s\n'
          '        versionName = "%s"\n    }\n    debug { versionNameSuffix = "x" }\n}\n')


def write(path, text, mode=0o755):
    path.write_text(text, encoding="utf-8")
    os.chmod(str(path), mode)


def snapshot(top):
    out = {}
    for folder, dirs, files in os.walk(str(top)):
        for name in dirs + files:
            path = os.path.join(folder, name)
            rel = os.path.relpath(path, str(top))
            if os.path.islink(path):
                out[rel] = os.readlink(path)
            elif os.path.isfile(path):
                out[rel] = hashlib.sha256(Path(path).read_bytes()).hexdigest()
            else:
                out[rel] = "dir"
    return out


class OwnFixture:
    """The stubs, a throwaway manifest key and a pulled tree under TMP."""

    def __init__(self, tmp):
        self.tmp = tmp
        self.log = tmp / "own.log"
        self.log.write_text("", encoding="utf-8")
        self.key = tmp / "throwaway-manifest.pem"
        subprocess.run(["openssl", "genpkey", "-algorithm", "ED25519", "-out", str(self.key)],
                       check=True, capture_output=True, timeout=30)
        self.site = tmp / "site"
        self.site.mkdir()
        self.env = {"OWN_LOG": str(self.log), "OWN_MANIFEST_KEY": str(self.key),
                    "OWN_SITE": str(self.site)}

    def scripts_into(self, folder):
        write(folder / "server-keys.sh", STUB_KEYS)
        write(folder / "fetch-release-apk.sh", STUB_FETCH)

    def calls(self):
        """The recorded calls, one short word each, in order."""
        words = []
        for line in self.log.read_text(encoding="utf-8").splitlines():
            parts = line.split()
            if parts[0] != "docker":
                words.append(parts[0])
            elif parts[1] in ("image", "volume"):
                words.append(parts[1])
            elif parts[1] == "build":
                words.append("build")
            else:
                words.append("sign" if " sign " in line else "certs" if "--print-certs" in line else "verify")
        return words

    def line(self, start):
        return [text for text in self.log.read_text(encoding="utf-8").splitlines()
                if text.startswith(start)]

    def manifest(self):
        return json.loads((self.site / "current" / "latest.json").read_text(encoding="utf-8"))


class PublishOwnTest(unittest.TestCase):

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="publish-own-test-"))
        self.addCleanup(shutil.rmtree, str(self.tmp), True)
        self.run_dir = self.tmp / "run"
        self.run_dir.mkdir()
        for name in ("deploy-common.sh", "sign-apk.sh", "write-manifest.sh",
                     "sign-manifest.sh", "serve-release.sh"):
            os.symlink(str(SCRIPTS / name), str(self.run_dir / name))
        self.own = OwnFixture(self.tmp)
        self.own.scripts_into(self.run_dir)
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        write(self.bin / "docker", STUB_DOCKER)
        self.stage = self.tmp / "hold" / "stage"
        (self.stage / "android" / "app").mkdir(parents=True)
        recipe = self.stage / RECIPE.relative_to(REPO_ROOT)
        recipe.parent.mkdir(parents=True)
        shutil.copyfile(str(RECIPE), str(recipe))
        self.set_version("1.0.0.0", "100")
        self.env_file = self.tmp / "stack.env"
        self.env_file.write_text("BREAKER_TRAINING=off\n", encoding="utf-8")
        self.key_host = self.tmp / "secrets" / "sync-api-service-key"
        self.key_host.parent.mkdir(mode=0o700)
        self.scratch = self.tmp / "scratch"
        self.scratch.mkdir()

    def set_version(self, name, code):
        (self.stage / "android" / "app" / "build.gradle.kts").write_text(
            GRADLE % (code, name), encoding="utf-8")

    def publish(self, remote=GITHUB, bind=BIND, **extra):
        self.own.log.write_text("", encoding="utf-8")
        env = {"PATH": str(self.bin) + os.pathsep + os.environ["PATH"], "LC_ALL": "C",
               "TMPDIR": str(self.scratch)}
        env.update(self.own.env)
        env.update(extra)
        return subprocess.run(
            ["sh", "-c", DRIVER, "driver", str(self.run_dir), str(self.env_file),
             remote, str(self.stage), str(self.key_host), bind, PORT],
            capture_output=True, text=True, env=env, timeout=60)

    def ok(self, r):
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("the caller goes on", r.stdout)

    def said(self, r):
        """stdout without the driver's own last line."""
        lines = r.stdout.splitlines()
        self.assertEqual(lines[-1], "the caller goes on", r.stderr)
        return lines[:-1]

    # -- the whole way --------------------------------------------------------

    def test_a_release_is_fetched_signed_and_served_in_the_settled_order(self):
        r = self.publish()
        self.ok(r)
        self.assertEqual(self.own.calls(), ["volume", "fetch-release-apk", "image", "server-keys",
                                            "fetch-release-apk", "sign", "verify", "volume"])
        self.assertEqual(self.said(r), ["deploy: app 1.0.0.0 (100) is published"])
        doc = self.own.manifest()
        self.assertEqual((doc["version"], doc["version_code"]), ("1.0.0.0", 100))
        self.assertEqual(doc["apk_url"],
                         "http://%s:%s/releases/1.0.0.0-100/breaker.apk" % (BIND, PORT))
        served = (self.own.site / "current" / "breaker.apk").read_bytes()
        self.assertEqual(served, b"PK\x03\x04app app-v1.0.0.0SIGNED")
        self.assertEqual(doc["sha256"], hashlib.sha256(served).hexdigest())

    def test_the_manifest_is_signed_with_the_key_of_this_server(self):
        self.ok(self.publish())
        doc = self.own.manifest()
        want = subprocess.run(
            ["sh", str(SCRIPTS / "sign-manifest.sh"), "--key-file", str(self.own.key),
             "--version", doc["version"], "--sha256", doc["sha256"]],
            capture_output=True, text=True, timeout=30, check=True).stdout.strip()
        self.assertEqual(doc["signature"], want)

    def test_the_helpers_get_the_settled_command_lines(self):
        self.ok(self.publish())
        keys = self.key_host.parent / "release-keys"
        self.assertEqual(self.own.line("server-keys "),
                         ["server-keys --dir %s --signer-image %s" % (keys, IMAGE)])
        asked, fetch = self.own.line("fetch-release-apk ")
        self.assertEqual(asked, "fetch-release-apk --tag app-v1.0.0.0 --release-base %s --probe" % GITHUB_BASE)
        fetch = fetch.split()
        self.assertEqual(fetch[1:7], ["--tag", "app-v1.0.0.0", "--release-base", GITHUB_BASE,
                                      "--keys", str(keys / "update_keys.txt")])
        self.assertEqual(fetch[7], "--out-dir")
        self.assertEqual(fetch[9:], ["--signer-image", IMAGE])
        sign = [text for text in self.own.line("docker run") if " sign " in text][0]
        self.assertIn(" %s /usr/bin/apksigner sign " % IMAGE, sign)
        self.assertIn(" --ks-key-alias breaker ", sign)

    def test_an_ipv6_bind_address_is_bracketed_in_the_apk_url(self):
        self.ok(self.publish(bind="fd00::5"))
        self.assertEqual(self.own.manifest()["apk_url"],
                         "http://[fd00::5]:8080/releases/1.0.0.0-100/breaker.apk")

    # -- the address of the phones --------------------------------------------

    def test_the_public_address_of_the_env_file_is_in_the_apk_url(self):
        for number, (value, want) in enumerate((
                ("https://breaker.example", "https://breaker.example"),
                ("https://breaker.example:8443/", "https://breaker.example:8443"),
                ("http://[2001:db8::1]:8443", "http://[2001:db8::1]:8443"))):
            with self.subTest(value=value):
                self.set_version("1.0.0.%d" % number, str(100 + number))
                self.env_file.write_text("BREAKER_PUBLIC_URL=%s\n" % value, encoding="utf-8")
                self.ok(self.publish())
                self.assertEqual(self.own.manifest()["apk_url"],
                                 "%s/releases/1.0.0.%d-%d/breaker.apk" % (want, number, 100 + number))

    def test_a_public_address_that_is_no_bare_origin_is_refused_unprinted(self):
        for value in ("https://breaker.example/path", "https://name:word@breaker.example",
                      "ftp://breaker.example", "breaker.example", "https://breaker.example:0"):
            with self.subTest(value=value):
                self.env_file.write_text("BREAKER_PUBLIC_URL=%s\n" % value, encoding="utf-8")
                r = self.publish()
                self.assertEqual(r.returncode, 1)
                self.assertIn("deploy: BREAKER_PUBLIC_URL must be", r.stderr)
                self.assertNotIn(value, r.stdout + r.stderr)
                self.assertEqual(self.own.calls(), [])

    def test_the_served_release_gets_another_address_and_nothing_else_changes(self):
        self.ok(self.publish())
        before = snapshot(self.own.site)
        doc = self.own.manifest()
        self.env_file.write_text("BREAKER_PUBLIC_URL=https://breaker.example\n", encoding="utf-8")
        r = self.publish()
        self.ok(r)
        self.assertEqual(self.said(r), [
            "deploy: app 1.0.0.0 (100) is the release that is served; nothing to publish",
            "deploy: the app that is served has a new address: https://breaker.example"])
        self.assertEqual(self.own.calls(), ["volume"])
        want = dict(doc, apk_url="https://breaker.example/releases/1.0.0.0-100/breaker.apk")
        self.assertEqual(self.own.manifest(), want)
        served = self.own.site / "releases" / "1.0.0.0-100" / "latest.json"
        self.assertEqual(served.stat().st_mode & 0o777, 0o644)
        after = snapshot(self.own.site)
        self.assertEqual({name for name in before if before[name] != after.get(name)},
                         {"releases/1.0.0.0-100/latest.json"})
        self.assertEqual(set(after), set(before))
        # and once more: the address is the same, so one line only
        self.assertEqual(len(self.said(self.publish())), 1)
        self.assertEqual(snapshot(self.own.site), after)

    def test_the_address_of_an_app_from_elsewhere_stays(self):
        self.ok(self.publish())
        keys = self.key_host.parent / "release-keys"
        keys.rename(keys.with_name("elsewhere"))
        before = snapshot(self.own.site)
        self.env_file.write_text("BREAKER_PUBLIC_URL=https://breaker.example\n", encoding="utf-8")
        r = self.publish()
        self.ok(r)
        self.assertEqual(self.said(r)[1:], [
            "deploy: the app that is served names another address than the phones are to use; "
            "it is not signed with the release keys of this server, so it stays"])
        self.assertEqual(snapshot(self.own.site), before)

    def test_a_served_manifest_without_an_address_is_a_failure_and_stays(self):
        self.ok(self.publish())
        served = self.own.site / "releases" / "1.0.0.0-100" / "latest.json"
        served.write_text('{"version_code":100,"apk_url":"x"}', encoding="utf-8")
        r = self.publish()
        self.assertEqual(r.returncode, 1)
        self.assertIn("deploy: the address of the app that is served could not be changed\n", r.stderr)
        self.assertEqual(served.read_text(encoding="utf-8"), '{"version_code":100,"apk_url":"x"}')

    def test_both_ways_of_publishing_make_the_same_app_address(self):
        # deploy_publish_release (--apk) composes the address itself; the two must agree.
        apk = self.tmp / "app.apk"
        apk.write_bytes(b"PK\x03\x04 given bytes\n")
        sig = self.tmp / "app.sig"
        sig.write_text("A" * 86 + "==\n", encoding="utf-8")
        for bind, public in ((BIND, ""), ("fd00::5", ""), (BIND, "https://breaker.example:8443")):
            with self.subTest(bind=bind, public=public):
                found = []
                for own in (True, False):
                    self.own.site = Path(tempfile.mkdtemp(prefix="site-", dir=str(self.tmp)))
                    if own:
                        self.env_file.write_text("BREAKER_PUBLIC_URL=%s\n" % public if public else "A=1\n",
                                                 encoding="utf-8")
                        self.ok(self.publish(bind=bind, OWN_SITE=str(self.own.site), NEW_APP_KEYS="1"))
                    else:
                        env = dict(os.environ, PATH=str(self.bin) + os.pathsep + os.environ["PATH"], LC_ALL="C",
                                   TMPDIR=str(self.scratch), **dict(self.own.env, OWN_SITE=str(self.own.site)))
                        r = subprocess.run(
                            ["sh", "-c", DRIVER.replace("deploy_publish_own", "deploy_publish_release"), "driver",
                             str(self.run_dir), str(self.env_file), str(apk), str(sig), "1.0.0.0", "100", bind, PORT]
                            + ([public] if public else []),
                            capture_output=True, text=True, env=env, timeout=60)
                        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
                    found.append(self.own.manifest()["apk_url"])
                self.assertEqual(found[0], found[1])

    # -- the signer image -----------------------------------------------------

    def test_a_missing_signer_image_is_built_from_the_pulled_tree_first(self):
        r = self.publish(OWN_IMAGE_RC="1")
        self.ok(r)
        self.assertEqual(self.own.calls()[:5], ["volume", "fetch-release-apk", "image", "build", "server-keys"])
        line = self.own.line("docker build")[0]
        self.assertIn("-f %s/server/modules/deploy/images/apk-signer/Dockerfile" % self.stage, line)
        self.assertIn("-t %s" % IMAGE, line)
        self.assertTrue(line.endswith(" " + str(self.stage)), line)

    def test_an_image_that_cannot_be_built_stops_before_the_keys(self):
        r = self.publish(OWN_IMAGE_RC="1", OWN_BUILD_RC="1")
        self.assertEqual(r.returncode, 1)
        self.assertIn("deploy: the signer image could not be built\n", r.stderr)
        self.assertNotIn("server-keys", self.own.calls())

    # -- where the release comes from -----------------------------------------

    def test_no_release_address_is_one_line_and_no_failure(self):
        for remote in ("git@example.invalid/breaker.git", "/srv/git/breaker.git",
                       "https://git.example.invalid/owner/repo.git",
                       "https://github.com.example.invalid/owner/repo",
                       "https://example.invalid/github.com/owner/repo",
                       "https://github.com/owner", "https://github.com/owner/repo/more"):
            with self.subTest(remote=remote):
                r = self.publish(remote=remote)
                self.ok(r)
                self.assertEqual(self.said(r), [])
                said = r.stderr.splitlines()
                self.assertEqual(len(said), 1, said)
                self.assertTrue(said[0].startswith("deploy: no app is published: "), said)
                self.assertIn("BREAKER_APP_RELEASE_BASE", said[0])
                self.assertNotIn(remote, r.stdout + r.stderr)
                self.assertEqual(self.own.calls(), ["volume"])
        self.assertFalse((self.key_host.parent / "release-keys").exists())

    def test_every_github_form_of_the_remote_gives_the_release_address(self):
        for number, remote in enumerate((
                "https://github.com/owner/repo", "https://github.com/owner/repo.git",
                "https://github.com/owner/repo/", "git@github.com:owner/repo.git",
                "ssh://git@github.com/owner/repo.git",
                "https://name:word@github.com/owner/repo.git")):
            with self.subTest(remote=remote):
                self.set_version("1.0.0.%d" % number, str(100 + number))
                r = self.publish(remote=remote)
                self.ok(r)
                fetch = self.own.line("fetch-release-apk ")[1]
                self.assertIn(" --release-base %s --keys " % GITHUB_BASE, fetch)
                self.assertNotIn("word", self.own.log.read_text(encoding="utf-8") + r.stdout + r.stderr)

    def test_the_env_file_line_wins_over_the_remote(self):
        self.env_file.write_text("BREAKER_APP_RELEASE_BASE=http://127.0.0.1:9/rel/\n",
                                 encoding="utf-8")
        for remote in (GITHUB, "/srv/git/breaker.git"):
            with self.subTest(remote=remote):
                site = Path(tempfile.mkdtemp(prefix="site-", dir=str(self.tmp)))
                self.ok(self.publish(remote=remote, OWN_SITE=str(site)))
                self.assertIn(" --release-base http://127.0.0.1:9/rel --keys ",
                              self.own.line("fetch-release-apk ")[1])

    def test_a_release_address_that_is_no_plain_web_address_is_refused_unprinted(self):
        for value in ("file:///srv/rel", "ftp://a.example/rel", "https://name:word@a.example/rel",
                      "https://a.example/rel?x=1", "https://a.example/rel#x", "https://", "word"):
            with self.subTest(value=value):
                self.env_file.write_text("BREAKER_APP_RELEASE_BASE=%s\n" % value, encoding="utf-8")
                r = self.publish()
                self.assertEqual(r.returncode, 1)
                self.assertIn("deploy: BREAKER_APP_RELEASE_BASE must be", r.stderr)
                self.assertNotIn(value + "\n", r.stdout + r.stderr)
                self.assertEqual(self.own.calls(), ["volume"])

    def test_a_tag_without_an_app_release_is_one_line_and_no_failure(self):
        r = self.publish(OWN_FETCH_RC="4")
        self.ok(r)
        self.assertEqual(self.said(r), [])
        self.assertEqual(r.stderr.splitlines()[-1],
                         "deploy: no app is published: the app release app-v1.0.0.0, or one of "
                         "its two files, is not at the release address")
        self.assertEqual(snapshot(self.own.site), {})
        self.assertNotIn("sign", self.own.calls())

    def test_the_word_none_publishes_nothing_in_one_line(self):
        self.env_file.write_text("BREAKER_APP_RELEASE_BASE=none\n", encoding="utf-8")
        r = self.publish()
        self.ok(r)
        self.assertEqual(self.said(r), [])
        self.assertEqual(r.stderr, "deploy: no app is published: BREAKER_APP_RELEASE_BASE is none\n")
        self.assertEqual(self.own.calls(), ["volume"])

    # -- the version ----------------------------------------------------------

    def test_a_tree_without_two_plain_version_literals_is_refused(self):
        for name, code in (("1.0.0", "100"), ("1.0.0.0-x", "100"), ("1.0.0.0", "0"),
                           ("1.0.0.0", "someValue"), ("", "100")):
            with self.subTest(name=name, code=code):
                self.set_version(name, code)
                r = self.publish()
                self.assertEqual(r.returncode, 1)
                self.assertIn("deploy: the app version cannot be read from the checkout\n", r.stderr)
                self.assertEqual(self.own.calls(), ["volume"])
        gradle = self.stage / "android" / "app" / "build.gradle.kts"
        gradle.write_text((GRADLE % ("100", "1.0.0.0")) * 2, encoding="utf-8")
        self.assertEqual(self.publish().returncode, 1)
        gradle.rename(gradle.with_suffix(".aside"))
        self.assertEqual(self.publish().returncode, 1)

    def test_the_same_version_again_does_nothing(self):
        self.ok(self.publish())
        before = snapshot(self.own.site)
        r = self.publish()
        self.ok(r)
        self.assertEqual(self.said(r), ["deploy: app 1.0.0.0 (100) is the release that is served; "
                                        "nothing to publish"])
        self.assertEqual(self.own.calls(), ["volume"])
        self.assertEqual(snapshot(self.own.site), before)

    def test_a_higher_version_replaces_the_served_one_and_keeps_its_folder(self):
        self.ok(self.publish())
        first = snapshot(self.own.site / "releases" / "1.0.0.0-100")
        self.set_version("1.0.0.1", "101")
        self.ok(self.publish())
        self.assertEqual(os.readlink(str(self.own.site / "current")), "releases/1.0.0.1-101")
        self.assertEqual(snapshot(self.own.site / "releases" / "1.0.0.0-100"), first)

    def test_a_newer_served_app_stays_with_one_line_and_no_failure(self):
        self.set_version("1.0.0.1", "101")
        self.ok(self.publish())
        before = snapshot(self.own.site)
        self.set_version("1.0.0.0", "100")
        r = self.publish()
        self.ok(r)
        self.assertEqual(self.said(r), [])
        self.assertEqual(r.stderr, "deploy: no new app is published: the app that is served is newer than "
                                   "the one of this tag; the app that is served stays\n")
        self.assertEqual(self.own.calls(), ["volume"])
        self.assertEqual(snapshot(self.own.site), before)

    def test_a_release_folder_that_is_not_served_is_moved_aside(self):
        self.ok(self.publish())
        self.set_version("1.0.0.1", "101")
        for number in (1, 2):
            with self.subTest(number=number):
                left = self.own.site / "releases" / "1.0.0.1-101"
                left.mkdir()
                (left / "breaker.apk").write_text("left %d" % number, encoding="utf-8")
                if number == 2:
                    os.replace(str(self.own.site / "aside"), str(self.own.site / "current"))
                r = self.publish()
                self.ok(r)
                name = ".unfinished-1.0.0.1-101.%d" % number
                self.assertIn("deploy: a release folder of this version is there and not served; "
                              "it is kept as releases/%s\n" % name, r.stderr)
                kept = self.own.site / "releases" / name / "breaker.apk"
                self.assertEqual(kept.read_text(encoding="utf-8"), "left %d" % number)
                self.assertEqual(self.own.manifest()["version_code"], 101)
                # back to the state before: the older release is served
                left.rename(self.own.site / ("done%d" % number))
                os.symlink("releases/1.0.0.0-100", str(self.own.site / "aside"))
                self.assertEqual(self.own.site.joinpath("aside").resolve().name, "1.0.0.0-100")

    def test_a_served_manifest_that_cannot_be_read_is_refused(self):
        self.ok(self.publish())
        served = self.own.site / "releases" / "1.0.0.0-100" / "latest.json"
        self.set_version("1.0.0.1", "101")
        for text in ("", "{}", "[]", '{"version_code":"100"}', '{"version_code":true}'):
            with self.subTest(text=text):
                served.write_text(text, encoding="utf-8")
                r = self.publish()
                self.assertEqual(r.returncode, 1)
                self.assertIn("deploy: the manifest that is served cannot be read: %s/current/latest.json; make the link "
                              "%s/current name a whole folder below %s/releases, or, " % ((self.own.site,) * 3), r.stderr)
                self.assertEqual(self.own.calls(), ["volume"])
        served.rename(served.with_suffix(".aside"))
        self.assertEqual(self.publish().returncode, 1)

    def test_an_unknown_release_volume_is_refused(self):
        r = self.publish(OWN_SITE="")
        self.assertEqual(r.returncode, 1)
        self.assertIn("deploy: the release volume could not be read\n", r.stderr)
        self.assertEqual(self.own.calls(), ["volume"])

    # -- a served release without the keys --------------------------------------

    def lose_the_keys(self):
        self.ok(self.publish())
        keys = self.key_host.parent / "release-keys"
        keys.rename(keys.with_name("lost"))
        self.set_version("1.0.0.1", "101")
        return keys

    def test_a_served_release_without_the_key_folder_stops_and_makes_no_keys(self):
        keys = self.lose_the_keys()
        before = snapshot(self.own.site)
        for extra in ({}, {"NEW_APP_KEYS": "0"}, {"NEW_APP_KEYS": ""}):
            with self.subTest(extra=extra):
                r = self.publish(**extra)
                self.assertEqual(r.returncode, 1)
                self.assertEqual(self.said(r), [])
                self.assertEqual(r.stderr, (
                    "deploy: an app is served, but this server has no release keys at %s; put your backup "
                    "copy back. With new keys every phone must install the app again; to make them, run "
                    "this again with --new-app-keys\n") % keys)
                self.assertEqual(self.own.calls(), ["volume", "fetch-release-apk"])
                self.assertFalse(keys.exists())
                self.assertEqual(snapshot(self.own.site), before)

    def test_without_the_key_folder_a_tag_without_an_app_release_is_no_failure(self):
        keys = self.lose_the_keys()
        r = self.publish(OWN_FETCH_RC="4")
        self.ok(r)
        self.assertIn("deploy: no new app is published: the app release app-v1.0.0.1", r.stderr)
        self.assertNotIn("no release keys", r.stderr)
        self.assertEqual(self.own.line("fetch-release-apk "), [
            "fetch-release-apk --tag app-v1.0.0.1 --release-base %s --probe" % GITHUB_BASE])
        self.assertFalse(keys.exists())
        r = self.publish(OWN_FETCH_RC="1")
        self.assertEqual(r.returncode, 1)
        self.assertIn("deploy: the app release could not be fetched and checked\n", r.stderr)

    def test_new_keys_are_made_beside_a_served_release_when_they_are_asked_for(self):
        keys = self.lose_the_keys()
        self.ok(self.publish(NEW_APP_KEYS="1"))
        self.assertTrue(keys.is_dir())
        self.assertEqual(self.own.manifest()["version_code"], 101)

    def test_a_served_release_of_the_same_version_needs_no_keys(self):
        keys = self.lose_the_keys()
        self.set_version("1.0.0.0", "100")
        r = self.publish()
        self.ok(r)
        self.assertIn("nothing to publish", r.stdout)
        self.assertFalse(keys.exists())

    def test_a_key_folder_that_is_there_is_left_to_the_key_script(self):
        keys = self.lose_the_keys()
        os.symlink("nowhere", str(keys))
        r = self.publish(OWN_KEYS_RC="1")
        self.assertEqual(r.returncode, 1)
        self.assertEqual(self.own.calls()[-1], "server-keys")
        self.assertIn("deploy: the release keys of this server could not be used\n", r.stderr)

    def test_a_key_folder_of_another_app_stops_and_the_served_release_stays(self):
        keys = self.lose_the_keys()
        (self.tmp / "other").mkdir()
        other = OwnFixture(self.tmp / "other")
        self.own.env["OWN_MANIFEST_KEY"] = other.env["OWN_MANIFEST_KEY"]
        self.own_set(keys)
        before = snapshot(self.own.site)
        r = self.publish()
        self.assertEqual(r.returncode, 1)
        self.assertEqual(self.said(r), [])
        self.assertEqual(r.stderr, (
            "deploy: the app that is served is not signed with the release keys at %s; put the keys of that app "
            "back. With other keys every phone must install the app again; to go on with the keys that are there, "
            "run this again with --new-app-keys\n") % keys)
        self.assertNotIn("sign", self.own.calls())
        self.assertEqual(snapshot(self.own.site), before)
        r = self.publish(NEW_APP_KEYS="1")
        self.ok(r)
        self.assertEqual(self.own.manifest()["version_code"], 101)
        self.assertNotIn("certs", self.own.calls())

    def own_set(self, keys):
        made = subprocess.run(["sh", str(self.run_dir / "server-keys.sh"), "--dir", str(keys)],
                              env=dict(os.environ, **self.own.env), capture_output=True, text=True, timeout=30)
        self.assertEqual(made.stdout, "made\n", made.stderr)

    def test_a_keystore_of_another_app_stops_and_the_served_release_stays(self):
        self.ok(self.publish())
        before = snapshot(self.own.site)
        self.set_version("1.0.0.1", "101")
        r = self.publish(OWN_CERT_SERVED="2")
        self.assertEqual(r.returncode, 1)
        self.assertIn("deploy: the app that is served is not signed with keystore.p12 at ", r.stderr)
        self.assertEqual(snapshot(self.own.site), before)
        self.ok(self.publish(OWN_CERT_SERVED="2", NEW_APP_KEYS="1"))
        self.assertEqual(self.own.manifest()["version_code"], 101)

    def test_without_an_app_release_no_image_and_no_keys_are_made(self):
        self.ok(self.publish(OWN_FETCH_RC="4", OWN_IMAGE_RC="1"))
        self.assertEqual(self.own.calls(), ["volume", "fetch-release-apk"])
        self.assertFalse((self.key_host.parent / "release-keys").exists())

    def test_every_run_that_publishes_nothing_says_the_app_stays_and_sets_the_address(self):
        self.ok(self.publish())
        cases = (("1.0.0.1", "101", GITHUB, "BREAKER_APP_RELEASE_BASE=none\n", {}),
                 ("1.0.0.1", "101", "/srv/git/breaker.git", "", {}),
                 ("1.0.0.1", "101", GITHUB, "", {"OWN_FETCH_RC": "4"}),
                 ("0.9.0.0", "90", GITHUB, "", {}))
        for number, (name, code, remote, line, extra) in enumerate(cases):
            with self.subTest(number=number):
                self.set_version(name, code)
                want = "https://b%d.example" % number
                self.env_file.write_text(line + "BREAKER_PUBLIC_URL=%s\n" % want, encoding="utf-8")
                r = self.publish(remote=remote, **extra)
                self.ok(r)
                self.assertIn("deploy: no new app is published: ", r.stderr)
                self.assertIn("; the app that is served stays\n", r.stderr)
                self.assertEqual(self.said(r), ["deploy: the app that is served has a new address: " + want])
                self.assertEqual(self.own.manifest()["apk_url"], want + "/releases/1.0.0.0-100/breaker.apk")

    def test_the_address_of_an_app_of_other_keys_stays_beside_a_key_folder(self):
        self.ok(self.publish())
        served = self.own.site / "releases" / "1.0.0.0-100" / "latest.json"
        served.write_text(json.dumps(dict(self.own.manifest(), signature="A" * 86 + "==")), encoding="utf-8")
        before = snapshot(self.own.site)
        self.env_file.write_text("BREAKER_PUBLIC_URL=https://breaker.example\n", encoding="utf-8")
        r = self.publish()
        self.ok(r)
        self.assertIn("it is not signed with the release keys of this server, so it stays", r.stdout)
        self.assertEqual(snapshot(self.own.site), before)

    def test_new_app_keys_without_a_newer_app_says_that_no_keys_were_made(self):
        keys = self.lose_the_keys()
        self.set_version("1.0.0.0", "100")
        r = self.publish(NEW_APP_KEYS="1")
        self.ok(r)
        self.assertEqual(r.stderr.count("deploy: --new-app-keys changed nothing: "), 1)
        self.assertFalse(keys.exists())
        self.assertNotIn("--new-app-keys", self.publish().stderr)

    def test_a_second_run_at_the_same_time_is_refused(self):
        folder = os.open(str(self.own.site), os.O_RDONLY)
        self.addCleanup(os.close, folder)
        fcntl.flock(folder, fcntl.LOCK_EX | fcntl.LOCK_NB)
        r = self.publish()
        self.assertEqual(r.returncode, 1)
        self.assertEqual(r.stderr, "deploy: another run is publishing the app; run this again when it has ended\n")
        self.assertEqual(snapshot(self.own.site), {})
        fcntl.flock(folder, fcntl.LOCK_UN)
        self.ok(self.publish())

    def test_a_release_folder_stays_in_its_place_until_the_new_one_is_ready(self):
        self.ok(self.publish())
        self.set_version("1.0.0.1", "101")
        (self.own.site / "releases" / "1.0.0.1-101").mkdir()
        before = snapshot(self.own.site)
        for extra in ({"OWN_FETCH_RC": "4"}, {"OWN_SIGN_RC": "1"}):
            with self.subTest(extra=extra):
                self.publish(**extra)
                self.assertEqual(snapshot(self.own.site), before)

    # -- each failure keeps the served release --------------------------------

    def test_each_failure_is_a_plain_line_and_the_served_release_stays(self):
        self.ok(self.publish())
        before = snapshot(self.own.site)
        self.set_version("1.0.0.1", "101")
        cases = (({"OWN_KEYS_RC": "1"}, "the release keys of this server could not be used", "server-keys"),
                 ({"OWN_CERT_RC": "1"}, "the signer of the app that is served and of the new one could not be compared",
                  "certs"),
                 ({"OWN_FETCH_RC": "1"}, "the app release could not be fetched and checked", "fetch-release-apk"),
                 ({"OWN_FETCH_RC": "2"}, "the app release could not be fetched and checked", "fetch-release-apk"),
                 ({"OWN_SIGN_RC": "1"}, "the app could not be signed", "sign"))
        for extra, sentence, last in cases:
            with self.subTest(extra=extra):
                r = self.publish(**extra)
                self.assertEqual(r.returncode, 1)
                self.assertIn("deploy: %s\n" % sentence, r.stderr)
                self.assertEqual(self.said(r), [])
                self.assertEqual(self.own.calls()[-1], last)
                self.assertEqual(snapshot(self.own.site), before)

    def test_a_signed_app_over_the_limit_of_the_phone_is_not_served(self):
        # In place of a file of that size: wc gives its size.
        write(self.bin / "wc", '#!/bin/sh\n[ "$1" = -c ] && [ -n "$OWN_SIZE" ] && { echo "$OWN_SIZE"; exit 0; }\n'
              'exec %s "$@"\n' % shutil.which("wc"))
        # sign-manifest.sh counts with wc too and runs only when the size is taken.
        r = self.publish(OWN_SIZE="268435457")
        self.assertEqual(r.returncode, 1)
        self.assertIn("deploy: the signed app is larger than a phone downloads (268435456 bytes)\n", r.stderr)
        self.assertEqual(snapshot(self.own.site), {})
        r = self.publish(OWN_SIZE="268435456")
        self.assertNotIn("larger than a phone downloads", r.stderr)

    def test_a_release_that_cannot_be_served_is_a_failure(self):
        self.ok(self.publish())
        before = snapshot(self.own.site)
        self.set_version("1.0.0.1", "101")
        failing = self.run_dir / "failing.sh"
        write(failing, "#!/bin/sh\nexit 1\n")
        os.replace(str(failing), str(self.run_dir / "serve-release.sh"))
        r = self.publish()
        self.assertEqual(r.returncode, 1)
        self.assertIn("deploy: the release could not be served\n", r.stderr)
        self.assertEqual(snapshot(self.own.site), before)

    def test_the_backup_note_of_new_keys_reaches_the_owner(self):
        self.assertIn("keep a copy of the folder", self.publish().stderr)

    def test_the_work_folder_is_private_and_beside_the_checkout_without_a_key(self):
        failing = self.run_dir / "failing.sh"
        write(failing, "#!/bin/sh\nexit 1\n")
        os.replace(str(failing), str(self.run_dir / "serve-release.sh"))
        self.assertEqual(self.publish().returncode, 1)
        made = [path for path in self.stage.parent.iterdir() if path != self.stage]
        self.assertEqual(len(made), 1, made)
        self.assertEqual(made[0].stat().st_mode & 0o777, 0o700)
        names = {path.name for path in made[0].rglob("*") if path.is_file()}
        self.assertEqual(names, {"breaker-1.0.0.0-unsigned.apk", "breaker-1.0.0.0.apk",
                                 "notes.txt", "latest.json"})
        self.assertEqual(list(self.scratch.iterdir()), [])


class EnvExampleTest(unittest.TestCase):
    def test_the_release_address_is_a_commented_optional_line(self):
        lines = ENV_EXAMPLE.read_text(encoding="utf-8").splitlines()
        self.assertEqual([text for text in lines if text.startswith("BREAKER_APP_RELEASE_BASE")], [])
        self.assertEqual(len([text for text in lines
                              if text.startswith("# BREAKER_APP_RELEASE_BASE=")]), 1)


    def test_the_public_address_is_a_commented_optional_line(self):
        lines = ENV_EXAMPLE.read_text(encoding="utf-8").splitlines()
        self.assertEqual([text for text in lines if text.startswith("BREAKER_PUBLIC_URL")], [])
        self.assertEqual(len([text for text in lines
                              if text.startswith("# BREAKER_PUBLIC_URL=")]), 1)


class KeepPublicUrlTest(unittest.TestCase):
    """deploy_public_url_keep: the one line of the env file, the others as they are."""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="keep-url-test-"))
        self.addCleanup(shutil.rmtree, str(self.tmp), True)
        self.env_file = self.tmp / "stack.env"

    def keep(self, text, url="https://new.example", path=None):
        self.env_file.write_text(text, encoding="utf-8")
        os.chmod(str(self.env_file), 0o600)
        env = dict(os.environ)
        if path:
            env["PATH"] = str(path) + os.pathsep + env["PATH"]
        return subprocess.run(
            ["sh", "-c", 'set -eu; umask 022; SCRIPT_DIR=$1; ENV_FILE=$2; . "$1/deploy-common.sh"; '
             'deploy_public_url_keep "$3"', "sh", str(SCRIPTS), str(self.env_file), url],
            capture_output=True, text=True, env=env, timeout=30)

    def test_the_line_is_added_or_replaced_and_every_other_line_stays(self):
        line = "BREAKER_PUBLIC_URL=https://new.example\n"
        cases = (("A=1\n# BREAKER_PUBLIC_URL=x\nB=a b\\n&\n", "A=1\n# BREAKER_PUBLIC_URL=x\nB=a b\\n&\n" + line),
                 ("A=1", "A=1\n" + line),
                 ("A=1\nBREAKER_PUBLIC_URL=https://one.example\nB=2\n", "A=1\n" + line + "B=2\n"),
                 ("BREAKER_PUBLIC_URL=\nA=1\nBREAKER_PUBLIC_URL=https://two.example\n", line + "A=1\n"))
        for text, want in cases:
            with self.subTest(text=text):
                r = self.keep(text)
                self.assertEqual(r.returncode, 0, r.stderr)
                self.assertEqual(self.env_file.read_text(encoding="utf-8"), want)
                self.assertEqual(self.env_file.stat().st_mode & 0o777, 0o600)
                self.assertEqual(r.stdout, "deploy: BREAKER_PUBLIC_URL is set in the env file\n")
                self.assertEqual([p.name for p in self.tmp.iterdir()], ["stack.env"])

    def test_the_same_address_again_writes_nothing(self):
        text = "BREAKER_PUBLIC_URL=https://new.example\nA=1\n"
        self.env_file.write_text(text, encoding="utf-8")
        inode = self.env_file.stat().st_ino
        r = self.keep(text)
        self.assertEqual((r.returncode, r.stdout), (0, ""), r.stderr)
        self.assertEqual(self.env_file.stat().st_ino, inode)

    def test_a_file_that_cannot_be_replaced_stays_and_no_copy_holds_its_content(self):
        stubs = self.tmp / "stubs"
        stubs.mkdir()
        write(stubs / "mv", "#!/bin/sh\nexit 1\n")
        text = "SECRET_NAME=word\n"
        r = self.keep(text, path=stubs)
        self.assertEqual(r.returncode, 1)
        self.assertEqual(r.stderr, "deploy: BREAKER_PUBLIC_URL cannot be kept in the env file\n")
        self.assertEqual(self.env_file.read_text(encoding="utf-8"), text)
        left = [p for p in self.tmp.iterdir() if p.is_file() and p != self.env_file]
        self.assertEqual([p.read_text(encoding="utf-8") for p in left], [""] * len(left))


class WiringBase:
    """The real install.sh or update.sh through its own fixture, plus the stubs above."""

    word = ""

    def prepare(self, base, tree):
        self.base = base
        base.setUp()
        self.addCleanup(base.tearDown)
        self.own = OwnFixture(base.tmp)
        self.own.scripts_into(base.run_dir)
        for name in ("sign-apk.sh", "sign-manifest.sh"):
            os.symlink(str(SCRIPTS / name), str(base.run_dir / name))
        for tool in ("od", "dd", "id", "rmdir", "base64", "head", "cmp", "flock", "basename", "sort", "tr"):
            if not (base.bin / tool).exists():
                os.symlink(shutil.which(tool), str(base.bin / tool))
        # The stack's docker stub answers everything but the publish calls.
        os.rename(str(base.bin / "docker"), str(base.bin / "docker-stack"))
        write(base.bin / "docker-own", STUB_DOCKER)
        write(base.bin / "docker", '#!/bin/sh\ncase "$*" in\n'
              '    "image inspect breaker-apk"*|"run "*apksigner*|"volume inspect "*breaker_releases)\n'
              '        exec docker-own "$@" ;;\nesac\nexec docker-stack "$@"\n')
        gradle = tree / "android" / "app"
        gradle.mkdir(parents=True)
        self.gradle = gradle / "build.gradle.kts"
        self.gradle.write_text(GRADLE % ("100", "1.0.0.0"), encoding="utf-8")
        recipe = tree / "server" / "modules" / "deploy" / "images" / "apk-signer"
        recipe.mkdir(parents=True)
        shutil.copyfile(str(RECIPE), str(recipe / "Dockerfile"))

    def test_without_an_apk_the_release_of_the_tree_is_published_after_the_health_check(self):
        r = self.go(GITHUB)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        lines = r.stdout.splitlines()
        done = lines.index("deploy: app 1.0.0.0 (100) is published")
        self.assertGreater(done, lines.index("%s: vpn-bind" % self.word))
        tail = (["install: ok", FIRST_ACCOUNT % self.app_address()]
                if self.word == "install" else ["update: ok"])
        self.assertEqual(lines[-len(tail):], tail)
        self.assertEqual(self.own.manifest()["version_code"], 100)
        keys = self.base.key_file.parent / "release-keys"
        self.assertIn("--dir %s " % keys, self.own.line("server-keys ")[0])

    def test_a_failed_publish_is_exit_1_and_the_stack_keeps_running(self):
        r = self.go(GITHUB, OWN_FETCH_RC="1")
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("deploy: the app release could not be published\n%s: the server is running, and an app that is "
                      "served stays; run update.sh again to publish the app\n" % self.word, r.stderr)
        self.assertNotIn("%s: ok" % self.word, r.stdout)
        self.assertNotIn(" stop", self.base.log_text())
        self.assertEqual(snapshot(self.own.site), {})

    def test_no_release_and_no_address_keep_exit_0(self):
        for remote, extra in ((GITHUB, {"OWN_FETCH_RC": "4"}), ("/srv/git/breaker.git", {})):
            with self.subTest(remote=remote):
                r = self.go(remote, **extra)
                self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
                self.assertEqual(r.stderr.count("deploy: no app is published: "), 1)
                self.assertIn("%s: ok" % self.word, r.stdout)

    def test_nothing_is_published_when_the_health_check_fails(self):
        r = self.go(GITHUB, STUB_CURL_RC="1")
        self.assertEqual(r.returncode, 1)
        self.assertEqual(self.own.calls(), [])

    def app_address(self):
        return self.own.manifest()["apk_url"].split("/releases/")[0]

    def next_version(self):
        for path in self.base.tmp.rglob("build.gradle.kts"):
            path.write_text(GRADLE % ("101", "1.0.0.1"), encoding="utf-8")

    def test_a_public_address_without_an_apk_is_used_and_kept_for_later_runs(self):
        r = self.go(GITHUB, args=["--public-url", "https://breaker.example:8443/"])
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.app_address(), "https://breaker.example:8443")
        kept = [text for text in self.base.env_file.read_text(encoding="utf-8").splitlines()
                if text.startswith("BREAKER_PUBLIC_URL")]
        self.assertEqual(kept, ["BREAKER_PUBLIC_URL=https://breaker.example:8443"])
        self.assertEqual(self.base.env_file.stat().st_mode & 0o777, 0o600)
        self.next_version()
        r = self.go(GITHUB)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.own.manifest()["version_code"], 101)
        self.assertEqual(self.app_address(), "https://breaker.example:8443")

    def test_without_a_public_address_the_app_names_the_bind_address(self):
        r = self.go(GITHUB)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertRegex(self.app_address(), r"^http://[0-9.]+:[0-9]+$")
        self.assertNotIn("BREAKER_PUBLIC_URL=", self.base.env_file.read_text(encoding="utf-8"))

    def test_a_bad_public_address_in_the_env_file_stops_before_anything_is_built(self):
        with open(str(self.base.env_file), "a", encoding="utf-8") as handle:
            handle.write("BREAKER_PUBLIC_URL=https://breaker.example/path\n")
        r = self.go(GITHUB)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("deploy: BREAKER_PUBLIC_URL must be", r.stderr)
        self.assertNotIn("breaker.example", r.stdout + r.stderr)
        self.assertNotIn("%s: build" % self.word, r.stdout)
        self.assertNotIn("up -d", self.base.log_text())

    def test_a_given_apk_with_a_public_address_keeps_no_line(self):
        apk = self.base.tmp / "app.apk"
        apk.write_bytes(b"PK\x03\x04 given bytes\n")
        sig = self.base.tmp / "app.sig"
        sig.write_text("A" * 86 + "==\n", encoding="utf-8")
        r = self.go(GITHUB, args=["--apk", str(apk), "--apk-signature", str(sig),
                                  "--version-name", "1.2.3.4", "--version-code", "5",
                                  "--public-url", "https://breaker.example"])
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.app_address(), "https://breaker.example")
        self.assertNotIn("BREAKER_PUBLIC_URL=", self.base.env_file.read_text(encoding="utf-8"))
        self.assertNotIn("the phones", r.stdout)

    def test_new_keys_beside_a_served_release_need_the_option(self):
        self.assertEqual(self.go(GITHUB).returncode, 0)
        before = snapshot(self.own.site)
        keys = self.base.key_file.parent / "release-keys"
        keys.rename(keys.with_name("lost"))
        self.gradle.write_text(GRADLE % ("101", "1.0.0.1"), encoding="utf-8")
        # a word in the environment is not the option
        r = self.go(GITHUB, NEW_APP_KEYS="1")
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("run this again with --new-app-keys\n", r.stderr)
        self.assertNotIn(" stop", self.base.log_text())
        self.assertFalse(keys.exists())
        self.assertEqual(snapshot(self.own.site), before)
        r = self.go(GITHUB, args=["--new-app-keys"])
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertTrue(keys.is_dir())
        self.assertEqual(self.own.manifest()["version_code"], 101)

    def test_new_app_keys_does_not_go_with_a_given_apk(self):
        r = self.go(GITHUB, args=["--new-app-keys", "--apk", "a", "--apk-signature", "b",
                                  "--version-name", "1.2.3.4", "--version-code", "5"])
        self.assertEqual(r.returncode, 2, r.stdout + r.stderr)
        self.assertIn("--new-app-keys does not go with --apk", r.stderr)
        self.assertEqual(self.own.calls(), [])

    def test_a_given_apk_takes_the_given_way_alone(self):
        apk = self.base.tmp / "app.apk"
        apk.write_bytes(b"PK\x03\x04 given bytes\n")
        sig = self.base.tmp / "app.sig"
        sig.write_text("A" * 86 + "==\n", encoding="utf-8")
        r = self.go(GITHUB, args=["--apk", str(apk), "--apk-signature", str(sig),
                                  "--version-name", "1.2.3.4", "--version-code", "5"])
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("%s: publish" % self.word, r.stdout)
        self.assertEqual(self.own.calls(), ["volume"])
        self.assertEqual((self.own.site / "current" / "breaker.apk").read_bytes(), apk.read_bytes())


class InstallWiringTest(WiringBase, unittest.TestCase):
    word = "install"

    def setUp(self):
        base = test_install.InstallTest()
        self.prepare(base, _Later(base))

    def go(self, remote, args=(), **extra):
        env = dict(self.own.env, STUB_HAS_DATA_RC="3")
        env.update(extra)
        return self.base.run_default(
            args=["--remote", remote, "--env-file", str(self.base.env_file),
                  "--staging", str(self.base.staging)] + list(args), extra=env)

    def test_the_final_lines_name_the_address_the_phones_must_use(self):
        said = "install: the phones and the browser must use exactly this address: %s"
        r = self.go(GITHUB)
        lines = r.stdout.splitlines()
        self.assertEqual(lines[lines.index("install: vpn-bind") + 1], said % self.app_address())
        self.assertLess(lines.index("deploy: app 1.0.0.0 (100) is published"),
                        len(lines) - 1 - lines[::-1].index(FIRST_ACCOUNT % self.app_address()))
        self.assertEqual(r.stdout.count("this address: "), 1)
        # Also when no app is published: the phones need the address all the same.
        r = self.go("/srv/git/breaker.git", args=["--public-url", "https://breaker.example"])
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        lines = r.stdout.splitlines()
        self.assertEqual(lines[lines.index("install: vpn-bind") + 1], said % "https://breaker.example")


class UpdateWiringTest(WiringBase, unittest.TestCase):
    word = "update"

    def setUp(self):
        base = test_update.UpdateTest()
        self.prepare(base, _Later(base))
        # The clone stub copies single files: give the checkout the app's build file too.
        git = base.bin / "git"
        text = git.read_text(encoding="utf-8")
        mark = 'cp "$STUB_BIN/gradlew" "$dest/gradlew"\n'
        self.assertEqual(text.count(mark), 1)
        write(git, text.replace(mark, mark + '    mkdir -p "$dest/android/app"\n'
              '    cp "$STUB_BIN/android/app/build.gradle.kts" "$dest/android/app/build.gradle.kts"\n'
              '    mkdir -p "$dest/server/modules/deploy/images/apk-signer"\n'
              '    cp "$STUB_BIN/server/modules/deploy/images/apk-signer/Dockerfile" '
              '"$dest/server/modules/deploy/images/apk-signer/Dockerfile"\n'))

    def go(self, remote, args=(), **extra):
        # Each run pulls into its own folder: git-pull.sh refuses one that is not empty.
        self.base.staging = Path(tempfile.mkdtemp(prefix="pull-", dir=str(self.base.tmp))) / "stage"
        env = dict(self.own.env)
        env.update(extra)
        # One stamp per test, so a second run in the same test takes no backup.
        argv = self.base.base_args() + ["--no-backup"]
        argv[argv.index("--remote") + 1] = remote
        return self.base.invoke(argv + list(args), env)


class _Later:
    """The folder the fixture's clone comes from; it exists once the fixture is set up."""

    def __init__(self, base):
        self.base = base

    def __truediv__(self, name):
        return getattr(self.base, "fixture", self.base.bin) / name


if __name__ == "__main__":
    unittest.main()
