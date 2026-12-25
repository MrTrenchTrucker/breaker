"""tools/model_registry_fields.py - the pin and presentation fields of the model
registry, split out of tools/gen_model_registry.py (ADR-016, ADR-050).

Standard library only. Four jobs:

* check the fields every entry now carries: `size_bytes` and `asset_id` (our
  own pin: the byte size and the release-asset id of the archive) and `release`
  (the tag of the upstream release that holds the archive), and, for the
  speech list only, `kind` (streaming | offline), `offered`, the `label`,
  `rating` and `credit` (the model's own name and maker) the screens show, all
  three required in an offered entry, and the engine fields of
  tools/model_registry_engine.py;
* check that an asset url names the same release asset as `asset_id`, so the
  entry cannot hold two answers for one fact (a commit url has no asset id to
  compare); the MiB rounding of `size_bytes` against `size_mb` is a unit test,
  not a generator rule;
* refuse an archive name that two entries share, because the server copy and the
  GitHub asset of an entry are found by it;
* render those fields as Kotlin lines, and decide whether an archive may have
  no line in the upstream checksum fixture.

Not built here: the first-run and settings screens that show `label`, `rating`
and `credit`, and the recogniser that `kind` selects, are other modules' work.
"""
import re
from urllib.parse import urlsplit

import model_registry_engine as engine

DIGITS = re.compile(r"^[1-9][0-9]*$")
ASSET_PATH = re.compile(r"^/.+/releases/assets/([0-9]+)$")
RATING_SHAPE = re.compile(r"^[0-3]$")
RELEASE_SHAPE = re.compile(r"[a-z0-9][a-z0-9._-]{0,63}")  # used with fullmatch
CREDIT_MAX = 80  # characters; the screens draw the credit on one short line
KINDS = ("streaming", "offline")

# Fields only a speech entry may carry; a keyword entry holding one is refused
# as an unknown field (a keyword spotter has no kind, label, rating, offer or
# credit).
SPEECH_ONLY_FIELDS = (("kind", "label", "rating", "offered", "credit")
                      + engine.SPEECH_ENGINE_FIELDS)
# Present in every entry of both lists.
PIN_FIELDS = ("size_bytes", "asset_id")
# Required in a speech entry on top of PIN_FIELDS; label, rating and credit are
# optional unless the entry is offered, and the other engine fields are checked
# in tools/model_registry_engine.py.
SPEECH_REQUIRED = ("kind", "offered", "model_type")

# Archives that upstream's checksum.txt does not list. Such an archive may have
# no fixture line; our own pin is the only check on it. This is an allow-list of
# names, and it stops applying the moment the fixture does carry a line for the
# name: then the line must pair like any other.
NO_UPSTREAM_LINE = frozenset({
    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
})


class RegistryError(ValueError):
    """A models.yaml entry the generator refuses to ship."""


def archive_pair_ok(archive, sha, pairs):
    """True when (archive, sha) may ship against the fixture `pairs`: it is a
    fixture line, or the archive is on NO_UPSTREAM_LINE and the fixture holds
    no line at all for that name."""
    if (archive, sha) in pairs:
        return True
    return archive in NO_UPSTREAM_LINE and not any(a == archive for a, _ in pairs)


def check_unique_archive(entry, line, seen):
    """Refuse an archive name another entry of either list already has. `line`
    is the line of the name, `seen` maps each earlier name to its entry id and
    line and gains this one. Raises RegistryError."""
    name = entry["archive_name"]
    if name in seen:
        first, first_line = seen[name]
        raise RegistryError(
            f"entry '{entry['id']}' line {line}: archive_name '{name}' is also "
            f"the archive of entry '{first}' (line {first_line}); it must be "
            f"unique over both lists")
    seen[name] = (entry["id"], line)


def _check_engine(rule, raw, out, label, line_of):
    """Run one rule of the engine module; its refusal becomes a RegistryError."""
    try:
        rule(raw, out, label, line_of)
    except engine.EngineFieldError as err:
        raise RegistryError(str(err)) from None


def check_credit(raw, offered, label, line_of, value):
    """The `credit` of one speech entry, or None when it carries none; the
    arguments are those of check_pin_fields. Raises RegistryError."""
    if "credit" not in raw:
        if offered:
            raise RegistryError(
                f"{label}line {line_of('offered')}: an offered entry needs a "
                f"credit")
        return None
    prefix = f"{label}line {line_of('credit')}: "
    # An empty value is a blank credit, so it gets that reason and not the
    # shared reader's one.
    text = "" if raw["credit"] in (None, "") else value("credit")
    if not text or text != text.strip():
        raise RegistryError(
            f"{prefix}credit must not be blank or carry leading or trailing "
            f"white space")
    if len(text) > CREDIT_MAX:
        raise RegistryError(
            f"{prefix}credit is {len(text)} characters long; at most "
            f"{CREDIT_MAX} are allowed")
    for char in text:
        if not " " <= char <= "~":
            raise RegistryError(
                f"{prefix}credit holds U+{ord(char):04X}; it must be one line "
                f"of printable ASCII (0x20 to 0x7E)")
    return text


def check_pin_fields(raw, keyword, label, line_of, value, url):
    """Validate the new fields of one entry; return their converted values.

    `raw` is the parsed entry, `label` the `entry '<id>' ` refusal prefix,
    `line_of(field)` the line a field sits on, `value(field)` the generator's
    non-empty-scalar reader, and `url` the already-checked url.
    Raises RegistryError."""
    out = {}
    if keyword:
        for f in SPEECH_ONLY_FIELDS:
            if f in raw:
                raise RegistryError(
                    f"{label}line {line_of(f)}: field '{f}' belongs to a "
                    f"speech entry only (a keyword entry has no {f})")
    size_bytes = value("size_bytes")
    if not DIGITS.match(size_bytes):
        raise RegistryError(
            f"{label}line {line_of('size_bytes')}: size_bytes '{size_bytes}' "
            f"must be a positive integer (the archive's byte count)")
    out["size_bytes"] = int(size_bytes)
    asset_id = value("asset_id")
    if not DIGITS.match(asset_id):
        raise RegistryError(
            f"{label}line {line_of('asset_id')}: asset_id '{asset_id}' must "
            f"be a positive integer (the release-asset id)")
    out["asset_id"] = int(asset_id)
    m = ASSET_PATH.match(urlsplit(url).path)
    # A commit url names no release asset, so there is no asset id in it to
    # compare; only an asset url is held to asset_id.
    if m is not None and m.group(1) != asset_id:
        raise RegistryError(
            f"{label}line {line_of('asset_id')}: asset_id {asset_id} differs "
            f"from the asset the url names ({m.group(1)})")
    out["release"] = release = value("release")
    if not RELEASE_SHAPE.fullmatch(release):
        raise RegistryError(
            f"{label}line {line_of('release')}: release '{release}' must be a "
            f"release tag: 1 to 64 lowercase letters, digits, dots, underscores "
            f"or hyphens, the first a letter or a digit")
    if keyword:
        _check_engine(engine.check_keyword_fields, raw, out, label, line_of)
        return out
    kind = value("kind")
    if kind not in KINDS:
        raise RegistryError(
            f"{label}line {line_of('kind')}: kind '{kind}' is not one of "
            f"{', '.join(KINDS)}")
    out["kind"] = kind
    offered = value("offered")
    if offered not in ("true", "false"):
        raise RegistryError(
            f"{label}line {line_of('offered')}: field 'offered' must be "
            f"exactly true or false (got '{offered}')")
    out["offered"] = offered == "true"
    out["label"] = None
    if "label" in raw:
        text = value("label")
        if not text.strip() or text != text.strip():
            raise RegistryError(
                f"{label}line {line_of('label')}: label must not be empty or "
                f"carry leading or trailing spaces")
        out["label"] = text
    out["rating"] = None
    if "rating" in raw:
        rating = value("rating")
        if not RATING_SHAPE.match(rating):
            raise RegistryError(
                f"{label}line {line_of('rating')}: rating '{rating}' must be "
                f"a whole number from 0 to 3")
        out["rating"] = int(rating)
    if out["offered"] and out["label"] is None:
        raise RegistryError(
            f"{label}line {line_of('offered')}: an offered entry needs a label")
    if out["offered"] and out["rating"] is None:
        raise RegistryError(
            f"{label}line {line_of('offered')}: an offered entry needs a rating")
    _check_engine(engine.check_engine_fields, raw, out, label, line_of)
    # After the engine checks: an entry the engine cannot run is refused for
    # that reason first.
    out["credit"] = check_credit(raw, out["offered"], label, line_of, value)
    return out


def render_fields(e, kotlin_str):
    """The Kotlin argument lines for the new fields of one converted entry
    (8 spaces of indent, trailing comma). A keyword entry carries the pin, its
    file names and its limits."""
    lines = []
    if "kind" in e:
        lines.append(f"        kind = ModelKind.{e['kind'].upper()},")
    lines.append(f"        sizeBytes = {e['size_bytes']}L,")
    lines.append(f"        assetId = {e['asset_id']}L,")
    if e.get("label") is not None:
        lines.append(f"        label = {kotlin_str(e['label'])},")
    if e.get("rating") is not None:
        lines.append(f"        rating = {e['rating']},")
    if "offered" in e:
        lines.append(f"        offered = {str(e['offered']).lower()},")
    lines += engine.render_engine_fields(e, kotlin_str)
    if e.get("credit") is not None:
        lines.append(f"        credit = {kotlin_str(e['credit'])},")
    return lines
