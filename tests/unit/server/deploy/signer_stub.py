#!/usr/bin/env python3
"""signer_stub.py - a test's stand-in for docker that does the work of the signer image.

Installed as a program named docker (install() below), it takes these command lines:

    docker image inspect [--format F] IMAGE
    docker build [OPTION...] -f DOCKERFILE -t IMAGE CONTEXT
    docker run [OPTION...] IMAGE keytool -genkeypair|-list ...
    docker run [OPTION...] IMAGE zipalign [-f] [-p] [-v] 4 IN OUT
    docker run [OPTION...] IMAGE zipalign -c [-p] [-v] 4 FILE
    docker run [OPTION...] IMAGE apksigner sign|verify ...

and does in Python what a test can see of the tools. The keystore is a text file, not
PKCS12; the signature is a marker entry, not an APK signature. The alignment is real.
It starts no container and no other program, except the one SIGNER_STUB_NEXT names.

Environment:
    SIGNER_STUB_REC     required: a folder; each call writes NNN.json into it
    SIGNER_STUB_IMAGES  images that are there from the start, comma separated; build adds one
    SIGNER_STUB_FAIL    faults, comma separated STEP=HOW. STEP: inspect, build, keytool-genkeypair,
                        keytool-list, zipalign, zipalign-c, apksigner-sign, apksigner-verify, all.
                        HOW: an exit code from 1 to 255; silent (exit 0, nothing done);
                        half (exit 0, the output file is cut in the middle)
    SIGNER_STUB_NEXT    another stub (a script, absolute path) that gets every other call
Exit: the exit code of the tool; 125 docker itself refuses; 127 no such tool in the image;
64 a call the stub does not know.
"""
import hashlib
import json
import os
import re
import secrets
import struct
import sys
import zlib

SIGNER = "breaker-apk-signer"
BUILDER = "breaker-android-builder"
IMAGE_UID = {SIGNER: 10001}
MARK = b"META-INF/STUBSIGN.RSA"
SIGNATURE_NAME = re.compile(rb"META-INF/[^/]*\.(RSA|DSA|EC|SF)", re.IGNORECASE)
KEYSTORE_HEAD = "STUB KEYSTORE\n"
PAGE = 4096
RUN_VALUE = {"--network", "--memory", "--memory-swap", "--pids-limit", "--user", "-u", "--pull",
             "--entrypoint", "--cap-drop", "--security-opt", "--tmpfs", "--name", "--cpus",
             "-w", "--workdir", "-v", "--volume", "-e", "--env"}
RUN_FLAG = {"--rm", "--read-only", "--init", "-i", "--interactive"}
BUILD_VALUE = {"-f", "--file", "-t", "--tag", "--build-arg", "--network", "--platform", "--label", "--progress"}
BUILD_FLAG = {"--no-cache", "--pull", "-q", "--quiet"}


class Stop(Exception):
    """The call ends with this exit code; the text goes to stderr."""

    def __init__(self, code, text):
        super().__init__(text)
        self.code = code


def install(folder, name="docker", python=None):
    """Puts the stub into folder as the program NAME and returns its path."""
    with open(os.path.abspath(__file__), encoding="utf-8") as fh:
        body = fh.read().split("\n", 1)[1]
    path = os.path.join(folder, name)
    with open(path, "x", encoding="utf-8") as fh:
        fh.write("#!%s -I\n%s" % (python or sys.executable, body))
    os.chmod(path, 0o755)
    return path


def records(folder):
    """The records of folder in the order of the calls."""
    found = []
    names = [n for n in os.listdir(folder) if re.fullmatch(r"\d{3,}\.json", n)]
    for name in sorted(names, key=lambda n: int(n[:-5])):
        with open(os.path.join(folder, name), encoding="utf-8") as fh:
            text = fh.read()
        try:
            found.append(json.loads(text))
        except ValueError:
            # a call that runs beside this one is writing its record
            continue
    return found


# ---- option lists -----------------------------------------------------------
def options(args, with_value, flags, refuse):
    """(pairs, rest): the options before the first argument that is not one."""
    pairs = []
    at = 0
    while at < len(args) and args[at].startswith("-") and args[at] != "-":
        name, eq, value = args[at].partition("=")
        at += 1
        if eq and name.startswith("--") and (name in with_value or name in flags):
            pairs.append((name, value))
        elif not eq and name in flags:
            pairs.append((name, "true"))
        elif not eq and name in with_value:
            if at == len(args):
                raise refuse("flag needs an argument: %s" % name)
            pairs.append((name, args[at]))
            at += 1
        else:
            raise refuse("unknown flag: %s" % name)
    return pairs, args[at:]


def last(pairs, *names, default=None):
    found = [value for name, value in pairs if name in names]
    return found[-1] if found else default


# ---- the images -------------------------------------------------------------
def tagged(image):
    return image if ":" in image.rsplit("/", 1)[-1] or "@" in image else image + ":latest"


def images(rec):
    have = {tagged(i) for i in os.environ.get("SIGNER_STUB_IMAGES", "").split(",") if i}
    for record in records(rec):
        if record.get("built"):
            have.add(record["built"])
    return have


def ours(image, rec):
    return image.rsplit("/", 1)[-1].partition(":")[0] in (SIGNER, BUILDER) or tagged(image) in images(rec)


# ---- the inside of a container ------------------------------------------------
class Box:
    """The mounts, the user and the environment one tool sees."""

    def __init__(self, image, pairs):
        self.kind = image.rsplit("/", 1)[-1].partition(":")[0]
        self.mounts = {}
        self.env = {}
        for name, value in pairs:
            if name in ("-v", "--volume"):
                self.mount(value)
            elif name in ("-e", "--env"):
                key, eq, text = value.partition("=")
                if eq or key in os.environ:
                    self.env[key] = text if eq else os.environ[key]
        user = last(pairs, "-u", "--user")
        uid = user.partition(":")[0] if user is not None else str(IMAGE_UID.get(self.kind, 0))
        if not uid.isdigit():
            raise Stop(125, "docker: unable to find user %s" % uid)
        self.uid = int(uid)

    def mount(self, text):
        parts = text.split(":")
        if (len(parts) not in (2, 3) or not parts[0].startswith("/") or not parts[1].startswith("/")
                or parts[2:] not in ([], ["ro"], ["rw"])):
            raise Stop(125, "docker: invalid volume specification")
        # docker makes a missing host folder itself, as root; for these scripts that is a fault
        if not os.path.exists(parts[0]):
            raise Stop(125, "docker: the stub refuses a mount of a path that does not exist")
        if parts[1] in self.mounts:
            raise Stop(125, "docker: Duplicate mount point: %s" % parts[1])
        self.mounts[parts[1]] = (parts[0], parts[2:] == ["ro"])

    def host(self, path, write=False):
        """The host path of a path in the container."""
        clean = os.path.normpath(path)
        for point in sorted(self.mounts, key=len, reverse=True):
            if clean == point or clean.startswith(point.rstrip("/") + "/"):
                source, read_only = self.mounts[point]
                if write and read_only:
                    raise Stop(1, "%s: Read-only file system" % path)
                if self.uid not in (0, os.getuid()):
                    raise Stop(1, "%s: Permission denied" % path)
                return os.path.normpath(source + "/" + clean[len(point.rstrip("/")):])
        raise Stop(1, "%s: No such file or directory" % path)

    def read(self, path):
        try:
            with open(self.host(path), "rb") as fh:
                return fh.read()
        except OSError as err:
            raise Stop(1, "%s: %s" % (path, err.strerror)) from None

    def write(self, path, data, how):
        if how == "half":
            data = data[:len(data) // 2]
        # a container has its own umask; the caller's does not reach it
        os.umask(0o022)
        try:
            with open(self.host(path, write=True), "wb") as fh:
                fh.write(data)
        except OSError as err:
            raise Stop(1, "%s: %s" % (path, err.strerror)) from None

    def secret(self, text, record):
        """The password a pass:, file: or env: value names; notes where its text can be seen."""
        kind, _, value = text.partition(":")
        if kind == "pass":
            word = value
        elif kind == "env" and value in self.env:
            word = self.env[value]
        elif kind == "file":
            word = self.read(value).decode("utf-8", "replace").split("\n")[0].rstrip("\r")
        else:
            raise Stop(1, "the password cannot be read")
        if word:
            seen = record["password_seen"]
            if any(word in a for a in record["argv"]) and "argv" not in seen:
                seen.append("argv")
            for source in (os.environ, self.env):
                seen.extend("env " + k for k, v in source.items() if word in v and "env " + k not in seen)
        return word

    def has(self, tool):
        """The name of the tool that a path or a bare name means in this image, or None."""
        if self.kind == BUILDER:
            match = re.fullmatch(r"/opt/android-sdk/build-tools/[^/]+/(zipalign|apksigner)|(keytool)", tool)
        else:
            match = re.fullmatch(r"(?:/usr/bin/)?(keytool|zipalign|apksigner)", tool)
        return next((g for g in match.groups() if g), None) if match else None


# ---- the keystore ---------------------------------------------------------------
def lock(salt, password):
    return hashlib.sha256((salt + password).encode()).hexdigest()


def open_keystore(data, password):
    text = data.decode("utf-8", "replace")
    if not text.startswith(KEYSTORE_HEAD):
        raise Stop(1, "java.io.IOException: not a keystore")
    try:
        store = json.loads(text[len(KEYSTORE_HEAD):])
    except ValueError:
        raise Stop(1, "java.io.IOException: not a keystore") from None
    if lock(store["salt"], password) != store["lock"]:
        raise Stop(1, "java.io.IOException: incorrect keystore password")
    return store


def keytool(args, box, record, how):
    command, rest = args[0] if args else "", args[1:]
    if command not in ("-genkeypair", "-list"):
        raise Stop(64, "signer_stub: keytool command %s is not known to the stub" % command)
    taken = {}
    while rest:
        name = rest.pop(0)
        if name in ("-noprompt", "-v", "-rfc"):
            continue
        if name not in ("-keystore", "-storetype", "-storepass", "-storepass:file", "-storepass:env", "-alias",
                        "-keyalg", "-keysize", "-sigalg", "-validity", "-dname") or not rest:
            raise Stop(1, "keytool error: Illegal option: %s" % name)
        taken[name] = rest.pop(0)
    words = [n for n in taken if n.startswith("-storepass")]
    if len(words) != 1 or "-keystore" not in taken:
        raise Stop(1, "keytool error: no keystore or no password, and nobody to ask")
    if taken.get("-storetype", "PKCS12").upper() != "PKCS12":
        raise Stop(64, "signer_stub: only the PKCS12 store type is known to the stub")
    kind = words[0].partition(":")[2] or "pass"
    password = box.secret(kind + ":" + taken[words[0]], record)
    path, alias = taken["-keystore"], taken.get("-alias", "mykey").lower()
    if command == "-list":
        store = open_keystore(box.read(path), password)
        if "-alias" in taken and alias not in store["keys"]:
            raise Stop(1, "keytool error: Alias <%s> does not exist" % alias)
        return "Your keystore contains %d entry\n" % len(store["keys"])
    for name in ("-keyalg", "-dname"):
        if name not in taken:
            raise Stop(1, "keytool error: the %s option is missing, and nobody to ask" % name)
    if len(password) < 6:
        raise Stop(1, "keytool error: Keystore password must be at least 6 characters")
    host = box.host(path, write=True)
    if os.path.exists(host):
        store = open_keystore(box.read(path), password)
    else:
        salt = secrets.token_hex(8)
        store = {"salt": salt, "lock": lock(salt, password), "keys": {}}
    if alias in store["keys"]:
        raise Stop(1, "keytool error: Key pair not generated, alias <%s> exists" % alias)
    store["keys"][alias] = {"id": secrets.token_hex(16), "keyalg": taken["-keyalg"],
                            "keysize": taken.get("-keysize", ""), "validity": taken.get("-validity", "90"),
                            "dname": taken["-dname"]}
    box.write(path, (KEYSTORE_HEAD + json.dumps(store, sort_keys=True) + "\n").encode(), how)
    return ""


# ---- the zip ----------------------------------------------------------------------
class Entry:
    """One entry: its line in the listing and its raw bytes."""

    def __init__(self, line, name, method, start, data, end):
        self.line, self.name, self.method = line, name, method
        # where the local header, the data and the next thing after the data begin
        self.start, self.data, self.end = start, data, end


class Zip:
    def __init__(self, data):
        self.data = data
        bad = Stop(1, "the file is not a zip archive the stub can read")
        end = data.rfind(b"PK\x05\x06")
        if data[:4] != b"PK\x03\x04" or end < 0 or len(data) < end + 22:
            raise bad
        count, size, self.listing_start, note = struct.unpack("<H2LH", data[end + 10:end + 22])
        self.comment = data[end + 22:]
        if self.listing_start + size != end or len(self.comment) != note or count == 0xFFFF:
            raise bad
        self.entries = []
        at = self.listing_start
        try:
            for _ in range(count):
                flags, method = struct.unpack("<2H", data[at + 8:at + 12])
                packed, _, names, extras, notes = struct.unpack("<2L3H", data[at + 20:at + 34])
                start = struct.unpack("<L", data[at + 42:at + 46])[0]
                name = data[at + 46:at + 46 + names]
                line = data[at:at + 46 + names + extras + notes]
                body = start + 30 + sum(struct.unpack("<2H", data[start + 26:start + 30]))
                stop = body + packed
                if flags & 8:
                    stop += 16 if data[stop:stop + 4] == b"PK\x07\x08" else 12
                if line[:4] != b"PK\x01\x02" or data[start:start + 4] != b"PK\x03\x04" or stop > self.listing_start:
                    raise bad
                self.entries.append(Entry(line, name, method, start, body, stop))
                at += len(line)
        except struct.error:
            raise bad from None
        if at != end:
            raise bad

    def names(self):
        return [e.name for e in self.entries]


def closing(listing, count, start, comment):
    return listing + b"PK\x05\x06" + struct.pack("<4H2LH", 0, 0, count, count, len(listing), start,
                                                 len(comment)) + comment


def step_of(entry, page):
    return PAGE if page and entry.name.endswith(b".so") else 4


def align(archive, page):
    """The archive with every stored entry on its place; entries that sit right do not move."""
    out = bytearray()
    listing = b""
    for entry in archive.entries:
        head = archive.data[entry.start:entry.data]
        pad = 0
        if entry.method == 0:
            pad = -(len(out) + len(head)) % step_of(entry, page)
        extra = struct.unpack("<H", head[28:30])[0] + pad
        listing += entry.line[:42] + struct.pack("<L", len(out)) + entry.line[46:]
        out += head[:28] + struct.pack("<H", extra) + head[30:] + b"\0" * pad
        out += archive.data[entry.data:entry.end]
    return bytes(out) + closing(listing, len(archive.entries), len(out), archive.comment)


def zipalign(args, box, record, how):
    letters = set()
    while args and args[0].startswith("-"):
        letters |= set(args.pop(0)[1:])
    if letters - set("cfpv") or not args or args.pop(0) != "4" or len(args) != (1 if "c" in letters else 2):
        raise Stop(2, "zipalign: usage; the stub knows -c -f -p -v and an alignment of 4")
    archive = Zip(box.read(args[0]))
    if "c" in letters:
        wrong = [e.name.decode("utf-8", "replace") for e in archive.entries
                 if e.method == 0 and e.data % step_of(e, "p" in letters)]
        if wrong:
            raise Stop(1, "zipalign: not aligned: %s" % " ".join(wrong))
        return "Verification succesful\n" if "v" in letters else ""
    source, target = box.host(args[0]), box.host(args[1], write=True)
    if os.path.realpath(source) == os.path.realpath(target):
        raise Stop(1, "zipalign: input and output can't be same file")
    if os.path.exists(target) and "f" not in letters:
        raise Stop(1, "zipalign: output file exists")
    box.write(args[1], align(archive, "p" in letters), how)
    return ""


# ---- the signature ------------------------------------------------------------------
def content_digest(data, entries, comment):
    """Over the bytes before the marker, the listing without the marker and the comment."""
    digest = hashlib.sha256(data)
    for entry in entries:
        digest.update(entry.line)
    digest.update(comment)
    return digest.hexdigest()


def signature(signer, digest):
    return hashlib.sha256((signer + digest).encode()).hexdigest()


def sign(args, box, record, how):
    taken, rest = tool_options(args, ("--ks", "--ks-type", "--ks-key-alias", "--ks-pass", "--out", "--in",
                                      "--min-sdk-version"), ())
    source = taken.get("--in") or (rest.pop(0) if rest else None)
    if source is None or rest or "--ks" not in taken or "--ks-pass" not in taken:
        raise Stop(2, "apksigner: the input, --ks or --ks-pass is missing, or there is one argument too many")
    store = open_keystore(box.read(taken["--ks"]), box.secret(taken["--ks-pass"], record))
    alias = taken.get("--ks-key-alias", "").lower()
    if not alias and len(store["keys"]) == 1:
        alias = next(iter(store["keys"]))
    if alias not in store["keys"]:
        raise Stop(2, "apksigner: the keystore has no key of that name")
    archive = Zip(box.read(source))
    entries = [e for e in archive.entries if e.name != MARK]
    if len(set(e.name for e in entries)) != len(entries):
        raise Stop(1, "apksigner: a name is in the APK twice")
    if b"AndroidManifest.xml" not in archive.names() and "--min-sdk-version" not in taken:
        raise Stop(1, "apksigner: Missing AndroidManifest.xml")
    if any(SIGNATURE_NAME.fullmatch(e.name) for e in entries):
        raise Stop(64, "signer_stub: the stub does not take another tool's signature out")
    body = archive.data[:archive.listing_start]
    if len(entries) != len(archive.entries):
        body = body[:next(e.start for e in archive.entries if e.name == MARK)]
    signer = hashlib.sha256(store["keys"][alias]["id"].encode()).hexdigest()
    digest = content_digest(body, entries, archive.comment)
    text = json.dumps({"signer": signer, "digest": digest, "signature": signature(signer, digest)},
                      sort_keys=True).encode()
    common = struct.pack("<5H3LH", 10, 0, 0, 0, 0x21, zlib.crc32(text), len(text), len(text), len(MARK))
    pad = -(len(body) + 30 + len(MARK)) % 4
    line = b"PK\x01\x02" + struct.pack("<H", 10) + common + struct.pack("<4H2L", 0, 0, 0, 0, 0, len(body)) + MARK
    marker = b"PK\x03\x04" + common + struct.pack("<H", pad) + MARK + b"\0" * pad + text
    listing = b"".join(e.line for e in entries) + line
    box.write(taken.get("--out", source), body + marker
              + closing(listing, len(entries) + 1, len(body) + len(marker), archive.comment), how)
    return ""


def signer_of(data):
    """The signer digest of a file the stub signed; Stop when it is unsigned or changed."""
    archive = Zip(data)
    if archive.names().count(MARK) != 1 or archive.entries[-1].name != MARK:
        raise Stop(1, "DOES NOT VERIFY: Missing the signature of the stub")
    marker = archive.entries[-1]
    try:
        said = json.loads(data[marker.data:marker.end])
        digest = content_digest(data[:marker.start], archive.entries[:-1], archive.comment)
        good = said["digest"] == digest and said["signature"] == signature(said["signer"], digest)
    except (ValueError, KeyError, TypeError):
        good = False
    if not good or marker.end != archive.listing_start:
        raise Stop(1, "DOES NOT VERIFY: the content is not the signed content")
    return said["signer"]


def verify(args, box, record, how):
    taken, rest = tool_options(args, ("--in", "--min-sdk-version", "--max-sdk-version"),
                               ("-v", "--verbose", "--print-certs"))
    source = taken.get("--in") or (rest.pop(0) if rest else None)
    if source is None or rest:
        raise Stop(2, "apksigner: one input is needed")
    signer = signer_of(box.read(source))
    text = "Verifies\n" if "-v" in taken or "--verbose" in taken else ""
    if "--print-certs" in taken:
        text += "Signer #1 certificate SHA-256 digest: %s\n" % signer
    return text


def tool_options(args, with_value, flags):
    taken, rest = {}, []
    args = list(args)
    while args:
        name = args.pop(0)
        if name in flags:
            taken[name] = "true"
        elif name in with_value and args:
            taken[name] = args.pop(0)
        elif name.startswith("-"):
            raise Stop(2, "apksigner: Unsupported option: %s" % name)
        else:
            rest.append(name)
    return taken, rest


def apksigner(args, box, record, how):
    return {"sign": sign, "verify": verify}[args[0]](args[1:], box, record, how)


# ---- docker ----------------------------------------------------------------------------
def fault(step):
    """None, silent or half; an exit code ends the call."""
    how = None
    for item in filter(None, os.environ.get("SIGNER_STUB_FAIL", "").split(",")):
        name, _, value = item.partition("=")
        if value not in ("silent", "half") and not (value.isdigit() and 0 < int(value) < 256):
            raise Stop(64, "signer_stub: a fault of SIGNER_STUB_FAIL has no such form")
        if name in (step, "all"):
            how = value
    if how is not None and how.isdigit():
        raise Stop(int(how), "signer_stub: the fault the test asked for")
    return how


def do_run(args, rec, record):
    pairs, rest = options(args, RUN_VALUE, RUN_FLAG, lambda text: Stop(125, text))
    if not rest:
        raise Stop(125, "docker: 'docker run' requires at least 1 argument")
    image, command = rest[0], rest[1:]
    if not ours(image, rec):
        return None
    record["image"] = image
    if tagged(image) not in images(rec):
        raise Stop(125, "docker: Error response from daemon: No such image: %s (the stub pulls nothing)" % image)
    if last(pairs, "--entrypoint"):
        command = [last(pairs, "--entrypoint")] + command
    box = Box(image, pairs)
    record["uid"] = box.uid
    tool = box.has(command[0]) if command else None
    if tool is None:
        raise Stop(127, "docker: exec: %s: not found in the image" % (command[0] if command else "no command"))
    args = command[1:]
    step = tool
    if tool == "keytool" and args:
        step += args[0]
    elif tool == "zipalign" and any(a.startswith("-") and "c" in a for a in args):
        step += "-c"
    elif tool == "apksigner":
        if not args or args[0] not in ("sign", "verify"):
            raise Stop(64, "signer_stub: only apksigner sign and verify are known to the stub")
        step += "-" + args[0]
    record["step"] = step
    how = fault(step)
    if how == "silent":
        return ""
    return {"keytool": keytool, "zipalign": zipalign, "apksigner": apksigner}[tool](args, box, record, how)


def do_build(args, rec, record):
    # docker takes the context before, between or after the options
    pairs, rest = options(args, BUILD_VALUE, BUILD_FLAG, lambda text: Stop(125, text))
    context, more = (rest[0], rest[1:]) if rest else (None, [])
    late, extra = options(more, BUILD_VALUE, BUILD_FLAG, lambda text: Stop(125, text))
    pairs += late
    tag = last(pairs, "-t", "--tag")
    if tag is None or not ours(tag, rec):
        return None
    record["step"], record["image"] = "build", tag
    if context is None or extra:
        raise Stop(1, "docker: 'docker build' requires 1 argument")
    recipe = last(pairs, "-f", "--file", default=os.path.join(context, "Dockerfile"))
    if not os.path.isdir(context) or not os.path.isfile(recipe):
        raise Stop(1, "ERROR: failed to read the recipe or the context")
    if fault("build") is None:
        record["built"] = tagged(tag)
    return ""


def do_inspect(args, rec, record):
    pairs, rest = options(args, {"-f", "--format"}, (), lambda text: Stop(125, text))
    if len(rest) != 1 or not ours(rest[0], rec):
        return None
    record["step"], record["image"] = "inspect", rest[0]
    fault("inspect")
    if tagged(rest[0]) not in images(rec):
        raise Stop(1, "Error response from daemon: No such image: %s" % rest[0])
    name = "sha256:" + hashlib.sha256(tagged(rest[0]).encode()).hexdigest()
    return name + "\n" if pairs else json.dumps([{"Id": name, "RepoTags": [tagged(rest[0])]}]) + "\n"


def hand_on(argv, record):
    """Gives a call that is not the signer's to the next stub; never to a real docker."""
    path = os.environ.get("SIGNER_STUB_NEXT", "")
    if not path:
        raise Stop(64, "signer_stub: this docker call is not known to the stub")
    try:
        with open(path, "rb") as fh:
            script = fh.read(2) == b"#!"
    except OSError:
        script = False
    if not os.path.isabs(path) or not script or os.path.samefile(path, sys.argv[0]):
        raise Stop(64, "signer_stub: SIGNER_STUB_NEXT is not another script with an absolute path")
    record["next"] = True


def main(argv):
    rec = os.environ.get("SIGNER_STUB_REC", "")
    if not os.path.isdir(rec):
        print("signer_stub: SIGNER_STUB_REC is not a folder", file=sys.stderr)
        return 64
    record = {"argv": argv, "step": None, "image": None, "password_seen": [], "rc": None}
    count = 1
    while True:
        path = os.path.join(rec, "%03d.json" % count)
        try:
            with open(path, "x", encoding="utf-8") as fh:
                json.dump(record, fh)
            break
        except FileExistsError:
            count += 1
    out, code, text = None, 0, ""
    try:
        if argv[:1] == ["run"]:
            out = do_run(argv[1:], rec, record)
        elif argv[:1] == ["build"]:
            out = do_build(argv[1:], rec, record)
        elif argv[:2] == ["image", "inspect"]:
            out = do_inspect(argv[2:], rec, record)
        if out is None:
            hand_on(argv, record)
    except Stop as err:
        code, text = err.code, str(err)
    record["rc"] = None if record.get("next") else code
    with open(path, "w", encoding="utf-8") as fh:
        json.dump(record, fh)
    if record.get("next"):
        sys.stdout.flush()
        os.execv(os.environ["SIGNER_STUB_NEXT"], [os.environ["SIGNER_STUB_NEXT"]] + argv)
    sys.stdout.write(out or "")
    if text:
        print(text, file=sys.stderr)
    return code


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
