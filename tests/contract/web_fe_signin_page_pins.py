"""Source pins for the web FE sign-in page shell.

Covers the html, the css, the crypto module, the two page modules and the new
test-side files. Not a `test_*.py` file on purpose: the contract-file
bijection counts every `tests/contract/test_*.py` as one module's contract
test. Collected through `test_web_fe_contract.py`.

Each rule takes a dict of texts (key to text, None when the file is missing).
Each rule has a real-tree test and a firing control: a good text must pass,
and the same text with one edit must fail.
"""

import importlib.util
import os
import re
import unittest

import contract_support

WEB = os.path.join("server", "modules", "web-fe", "src", "main", "resources", "web")
TEST_DIR = os.path.join("server", "modules", "web-fe", "src", "test", "js")
TOKENS_PATH = os.path.join("shared", "modules", "ui-tokens", "src", "main", "resources", "tokens.css")
HTML, CSS, CRYPTO = "signin.html", "css/signin.css", "js/signin-crypto.js"
PAGE, NET, SIGNIN, TOKENS = "js/signin-page.js", "js/signin-net.js", "js/signin.js", "tokens.css"
CONTROLS = "css/controls.css"
WEB_FILES = [HTML, CSS, CRYPTO, PAGE, NET, SIGNIN]
NEW_TESTS = ["signin-page.test.mjs", "signin-wire.test.mjs", "signin-net.test.mjs",
             "signin-logout.test.mjs", "signin-page-fixtures.mjs"]
SCAN = WEB_FILES + NEW_TESTS
JS_KEYS = [CRYPTO, PAGE, NET, SIGNIN] + NEW_TESTS
MARKUP_KEYS = [HTML, CSS]
NOT_AVAILABLE = ("Signing in through the website is not available yet, so this page "
                 "cannot hand your sign-in to the app.")
# The import map's own sha256, the source its inline script needs in script-src, and the integrity
# of the entry script it loads. Both come from the served tree, so tools/check_web_sri.py is the
# gate that notices when a module changes and the page must be regenerated.
MAP_SOURCE = "sha256-/oqCQ/ZLNmrQXD6jiv9H0LYZrbomUhRks37vgYRS4Pg="
ENTRY_INTEGRITY = "sha256-q3QIF4VDMF4QIepNN+AjNpTXHVLX0iEK+Qgmv9IMohk="
CSP_VALUE = ("default-src 'none'; script-src 'self' '" + MAP_SOURCE + "'; style-src 'self'; connect-src 'self'; "
             "img-src 'self'; base-uri 'none'; form-action 'none'")
CSP_META = '<meta http-equiv="Content-Security-Policy" content="' + CSP_VALUE + '">'
HTML_EXACT = ["<!doctype html>", '<html lang="en">', '<meta charset="utf-8">',
              '<meta name="viewport" content="width=device-width, initial-scale=1">', CSP_META,
              '<link rel="stylesheet" href="css/tokens.css">', '<link rel="stylesheet" href="css/controls.css">',
              '<link rel="stylesheet" href="css/signin.css">',
              '<script type="module" src="js/signin-page.js" integrity="' + ENTRY_INTEGRITY + '"></script>']
FORBIDDEN = ["innerHTML", "outerHTML", "insertAdjacentHTML", "document.write", "eval", "new Function",
             "localStorage", "sessionStorage", "indexedDB", "document.cookie", "import("]
URL_PATHS = ["/v1/auth/salt", "/v1/auth/login", "/v1/auth/handoff/start", "/v1/auth/logout"]
BANNED = ["it" "em", "ro" "und", "ga" "te", "verd" "ict", "rul" "ed", "rul" "ing", "sli" "ce",
          "sub" "-agent", "plan" " file", "read" "back", "review" "er", "le" "ad"]
BANNED_RE = re.compile(r"\b(?:" + "|".join(re.escape(w) for w in BANNED) + r")\b", re.I)
LABEL_RE = re.compile(r"\b[A-Z][0-9]{1,2}\b")
DIGIT_RE = re.compile(r"[0-9]{7,}")
HEX_RE = re.compile(r"[0-9A-Fa-f]{8,}")
LITERAL_RE = re.compile("['\"`]([A-Za-z0-9+/_=-]{17,})['\"`]")
ALPHABET_RE = re.compile(r"[A-Z]{26}|[a-z]{26}")
MARKUP_RUN_RE = re.compile(r"[A-Za-z0-9+/=]{17,}")
DATA_RE = re.compile(r"data:", re.IGNORECASE)
# A 44-character run of the base64 alphabet. The controls use it to prove the exemption is by
# shape and position, not by region: the same run still fires wherever it is not a served path.
RUN44 = "A" * 42 + "=="

# The served tree, the map text and the integrity helpers come from the build check, so the page
# pin and the build gate read the same list of served module paths and the same hashes.
SRI_HELPER = os.path.join(contract_support.ROOT, "tools", "check_web_sri.py")


def _sri():
    spec = importlib.util.spec_from_file_location("check_web_sri", SRI_HELPER)
    if spec is None or spec.loader is None:
        raise AssertionError("cannot load the integrity helpers from " + SRI_HELPER)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


SRI = _sri()
# A map key is exempt from the secret scans only when it is EXACTLY one of these served module
# paths: membership, not shape. A key shaped like a served path but not in the list still fires.
SERVED_PATHS = frozenset(SRI.served_paths())
# Well-formed is exactly sha256-<43 base64 chars>=, sha384-<64 base64 chars> or sha512-<86>==, and
# nothing else on the token: the fixed lengths are what keep a longer run from matching.
_HASH_BODY = (r"sha256-[A-Za-z0-9+/]{43}="
              r"|sha384-[A-Za-z0-9+/]{64}"
              r"|sha512-[A-Za-z0-9+/]{86}==")
MAP_ENTRY_RE = re.compile(r'^(\s*)"([^"]+)":\s*("(?:' + _HASH_BODY + r')")(,?)$', re.M)
IMPORTMAP_RE = re.compile(r'(<script type="importmap">)(.*?)(</script>)', re.S)
SCRIPT_TAG_RE = re.compile(r"<script\b[^>]*>")
# SCRIPT_TAG_RE captures the open tag only, so this matches that same open tag.
MODULE_TAG_RE = re.compile(r'<script type="module" src="[^"]+" integrity="[^"]+">')


def _read(path):
    try:
        with open(path, encoding="utf-8") as fh:
            return fh.read()
    except (OSError, UnicodeDecodeError):
        return None


def load_inputs(root):
    texts = {name: _read(os.path.join(root, WEB, name)) for name in WEB_FILES}
    texts[TOKENS] = _read(os.path.join(root, TOKENS_PATH))
    texts[CONTROLS] = _read(os.path.join(root, WEB, CONTROLS))
    texts.update({name: _read(os.path.join(root, TEST_DIR, name)) for name in NEW_TESTS})
    return texts


def _tag(text, element_id):
    found = re.search(rf'<(\w+)\b[^>]*\bid="{element_id}"[^>]*>', text)
    return found.group(0) if found else ""


def _file(key, check):
    def rule(texts):
        text = texts.get(key)
        return [key + ": missing file"] if text is None else check(key, text)
    return rule


def _scan(check, keys=SCAN):
    def rule(texts):
        out = []
        for key in keys:
            text = texts.get(key)
            out += [key + ": missing file"] if text is None else check(key, text)
        return out
    return rule


def html_exact_tags(key, text):
    return [key + ": missing " + tag for tag in HTML_EXACT if tag not in text]


def html_title(key, text):
    return [] if re.search(r"<title>[^<]*\S[^<]*</title>", text) else [key + ": no title text"]


def html_refs(key, text):
    refs = re.findall(r'\b(?:src|href)="([^"]*)"', text)
    # The page links its styles and script, the favicon and the logo images, and nothing else.
    want = ["css/tokens.css", "css/controls.css", "css/signin.css", "css/screen-scale.css", "img/breaker-icon.svg", "js/signin-page.js",
            "img/breaker-logo-light.svg", "img/breaker-logo-dark.svg"]
    return [] if refs == want else [key + ": local references " + ", ".join(refs)]


def html_no_inline_script(key, text):
    """Exactly one inline import map with no src, and exactly one module script with src and integrity."""
    tags = SCRIPT_TAG_RE.findall(text)
    maps = [tag for tag in tags if 'type="importmap"' in tag]
    modules = [tag for tag in tags if 'type="module"' in tag]
    problems = []
    if len(tags) != 2:
        problems.append(key + ": script tags " + str(len(tags)))
    if len(maps) != 1 or "src=" in maps[0]:
        problems.append(key + ": the import map must be one inline script with no src")
    if len(modules) != 1 or MODULE_TAG_RE.fullmatch(modules[0]) is None:
        problems.append(key + ": the module script must carry src and integrity")
    return problems + ([key + ": style element"] if re.search(r"<style\b", text) else [])


def html_sri(key, text):
    """The import map's own sha256 is the hash the page's CSP allows, and nothing is inline-unsafe."""
    problems = []
    content = SRI.map_content(text)
    if content is None:
        problems.append(key + ": no import map")
    else:
        source = SRI.integrity(content.encode("utf-8"))
        found = SRI.SCRIPT_SRC_RE.search(text)
        if found is None or source not in SRI.HASH_SOURCE_RE.findall(found.group(1)):
            problems.append(key + ": the import map hash is not the hash the CSP script-src allows")
    if "unsafe-inline" in text:
        problems.append(key + ": the CSP allows unsafe-inline")
    return problems


def html_no_attributes(key, text):
    return [key + ": attribute " + m.group(0).strip()
            for m in re.finditer(r"\s(?:style|action|on[a-z]+)\s*=", text, re.I)]


def html_no_http(key, text):
    return [key + ": http or https text"] if re.search(r"https?(?!-equiv)", text, re.I) else []


def html_password(key, text):
    tag = _tag(text, "signin-password")
    return [key + ": signin-password lacks " + need
            for need in ('type="password"', 'autocomplete="current-password"', " required") if need not in tag]


def html_submit(key, text):
    tag = _tag(text, "signin-submit")
    ok = 'type="submit"' in tag and re.search(r"\sdisabled\b", tag)
    return [] if ok else [key + ": signin-submit is not a disabled submit"]


def html_status(key, text):
    tag = _tag(text, "signin-status")
    return [key + ": signin-status lacks " + need for need in ('role="status"', 'aria-live="polite"')
            if need not in tag]


def html_ids(key, text):
    return [key + ": no id " + name for name in ("signin-form", "signin-username", "signin-password",
                                                  "signin-submit", "signin-status") if 'id="%s"' % name not in text]


def html_status_text(texts):
    html, page = texts.get(HTML), texts.get(PAGE)
    if html is None or page is None:
        return [name + ": missing file" for name, text in ((HTML, html), (PAGE, page)) if text is None]
    if NOT_AVAILABLE not in page:
        return [PAGE + ": not_available sentence missing"]
    shown = re.search(r'<(\w+)\b[^>]*\bid="signin-status"[^>]*>(.*?)</\1>', html, re.S)
    if shown is None:
        return [HTML + ": no signin-status text"]
    return [] if not shown.group(2).strip() else [HTML + ": signin-status carries static text"]


def css_no_url_or_import(key, text):
    return [key + ": url( or @import in css"] if re.search(r"url\(|@import", text, re.I) else []


def css_colours(key, text):
    literal = re.search(r"#[0-9A-Fa-f]{3,8}\b|\b(?:rgba?|hsla?)\(", text, re.I)
    return [key + ": colour literal"] if literal else []


def _small(value):
    found = re.fullmatch(r"(\d+)px", value)
    return found is not None and int(found.group(1)) <= 4


def css_radius(key, text):
    values = [v.strip() for v in re.findall(r"\bborder(?:-[a-z]+)*-radius\s*:\s*([^;}]+)", text)]
    return [key + ": radius " + v for v in values if v not in ("var(--radius)", "0") and not _small(v)]


def css_breakpoints(key, text):
    return [key + ": missing " + q for q in ("@media (min-width: 640px)", "@media (min-width: 1024px)")
            if q not in text]


def css_vars(texts):
    css, tokens = texts.get(CSS), texts.get(TOKENS)
    if css is None or tokens is None:
        return [name + ": missing file" for name, text in ((CSS, css), (TOKENS, tokens)) if text is None]
    declared = set(re.findall(r"(--[a-z0-9-]+)\s*:", tokens))
    used = re.findall(r"var\(\s*(--[a-z0-9-]+)", css)
    problems = [CSS + ": " + name + " not declared in tokens.css" for name in sorted(set(used) - declared)]
    if len(re.findall(r"var\(", css)) != len(used):
        problems.append(CSS + ": var( that is not a custom property")
    return problems


def css_hidden(key, text):
    return [] if re.search(r"\[hidden\]\s*\{\s*display:\s*none;\s*\}", text) else [key + ": no [hidden] rule"]


def css_focus_and_touch(key, text):
    ring = ":focus-visible" in text and "outline: 3px solid var(--color-primary)" in text
    # The sign-in submit's layout rule carries the touch-target height; the text fields take theirs from css/controls.css.
    touch = re.search(r"\.signin button \{[^}]*min-height: var\(--touch-target-min\);", text) is not None
    return ([] if ring else [key + ": no focus ring"]) + ([] if touch else [key + ": touch targets"])


def text_field_touch(key, text):
    # The sign-in text fields take their touch-target height from the input rule in css/controls.css.
    bare = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    for selectors, body in re.findall(r"([^{}]+)\{([^{}]*)\}", bare):
        names = [name.strip() for name in selectors.split(",")]
        if 'input[type="text"]' in names and 'input[type="password"]' in names:
            if re.search(r"min-height:\s*var\(--touch-target-min\);", body):
                return []
    return [key + ": the sign-in text fields have no touch-target min-height"]


def crypto_lines(key, text):
    return [] if len(text.splitlines()) <= 30 else [key + ": more than 30 lines"]


def no_import(key, text):
    return [key + ": import statement"] if re.search(r"^\s*import\b|\bfrom\s*['\"]|\bimport\s*\(", text, re.M) else []


def crypto_import(key, text):
    paths = re.findall(r"^\s*import\b[^'\"]*['\"]([^'\"]+)['\"]", text, re.M)
    statements = len(re.findall(r"^\s*import\b", text, re.M))
    dynamic = re.search(r"\bimport\s*\(", text)
    ok = statements == 3 and paths == ["./signin-kdf.js", "./vendor/noble-curves/ed25519.js", "./signin-seal.js"] and not dynamic
    return [] if ok else [key + ": %d import statements, paths %s" % (statements, ", ".join(paths) or "none")]


def crypto_available(key, text):
    ok = "available = true" in text and not re.search(r"\bavailable\s*=\s*false", text)
    return [] if ok else [key + ": available is not true"]


def crypto_exports(key, text):
    names = sorted(re.findall(r"^export\s+(?:async\s+)?(?:function\*?|const|let|var|class)\s+(\w+)", text, re.M))
    bad = names != sorted(["available", "derive", "boxPublicKey", "seal"]) or re.search(
        r"^export\s*(?:\{|default\b)", text, re.M)
    return [key + ": exports are " + ", ".join(names)] if bad else []


def crypto_throws(key, text):
    count = text.count("new Error('not available')")
    return [] if count == 0 else [key + ": %d not available throws, expected none, seal is the facade" % count]


def forbidden(key, text):
    return [key + ": forbidden " + token for token in FORBIDDEN if token in text]


# The run flag is the only sessionStorage use the page may make. The page can be closed while a sign-in run is
# open, so a flag holding the text '1' under a constant key lets the next load say the run stopped early.
# The flag holds no name, code or token. Lines that start as comments are not code and are not scanned here.
STORAGE_TOKEN = "sessionStorage"
STORAGE_CALL_RE = re.compile(r"window\.sessionStorage\.(?:getItem|setItem|removeItem)\(")
STORAGE_ARGS_RE = re.compile(r"window\.sessionStorage\.(getItem|removeItem|setItem)\(([^)]*)\)")
RUN_FLAG_DEF_RE = re.compile(r"^\s*(?:export\s+)?const\s+RUN_FLAG_KEY\s*=\s*'([^'\\`$\n]*)';", re.M)
RUN_FLAG_ASSIGN_RE = re.compile(r"\bRUN_FLAG_KEY\s*=(?!=)")


def _code_text(text):
    return "\n".join(line for line in text.split("\n") if not line.lstrip().startswith(("//", "/*")))


def _run_flag_problems(key, text):
    code = _code_text(text)
    out = []
    if len(re.findall(STORAGE_TOKEN, code)) != len(STORAGE_CALL_RE.findall(code)):
        out.append(key + ": sessionStorage is used other than as window.sessionStorage.getItem, setItem or removeItem(")
    for method, raw in STORAGE_ARGS_RE.findall(code):
        args = raw.strip()
        if method == "setItem":
            if re.fullmatch(r"RUN_FLAG_KEY\s*,\s*'1'", args) is None:
                out.append(key + ": sessionStorage.setItem must be setItem(RUN_FLAG_KEY, '1'), found setItem(" + args + ")")
        elif args != "RUN_FLAG_KEY":
            out.append(key + ": sessionStorage." + method + " must take RUN_FLAG_KEY, found " + method + "(" + args + ")")
    if len(RUN_FLAG_DEF_RE.findall(code)) != 1 or len(RUN_FLAG_ASSIGN_RE.findall(code)) != 1:
        out.append(key + ": RUN_FLAG_KEY must be defined once as a plain string literal")
    return out


def page_forbidden_rule(key, text):
    out = [key + ": forbidden " + token for token in FORBIDDEN if token != STORAGE_TOKEN and token in text]
    return out + _run_flag_problems(key, text)


def page_imports(key, text):
    paths = sorted(re.findall(r"^\s*import\b[^'\"]*['\"]([^'\"]+)['\"]", text, re.M))
    statements = len(re.findall(r"^\s*import\b", text, re.M))
    # The page wires the first-login keys upload and the pending-sealed conversion, so it also builds the
    # bootstrap crypto/net modules, the cipher, the unseal, the encrypt/upload adapters and the conversion.
    ok = statements == 11 and paths == sorted([
        "./signin.js", "./signin-crypto.js", "./signin-net.js",
        "./bootstrap-crypto.js", "./bootstrap-net.js",
        "./aesgcm.js", "./unseal.js", "./conversion-encrypt.js", "./conversion-upload.js",
        "./pending-sealed.js", "./pending-sealed-net.js",
    ])
    return [] if ok else [key + ": imports " + ", ".join(paths)]


def net_no_document_or_window(key, text):
    return [key + ": contains " + word for word in ("document", "window.") if word in text]


def net_urls(key, text):
    return [key + ": no url " + path for path in URL_PATHS if not re.search(r"['\"]" + re.escape(path) + r"['\"]", text)]


def _lines(key, text, regex, message):
    return [f"{key} line {n}: {message}" for n, line in enumerate(text.splitlines(), 1) if regex.search(line)]


def _scan_text(text):
    """The page with the tokens the import map and the CSP are allowed to hold removed.

    Exempt by shape and position, not by region. A well-formed hash source is removed only where it
    sits: a value of the map's integrity object, the entry tag's integrity attribute, or a source
    inside the CSP script-src. A map key is removed only when it is EXACTLY one of the served module
    paths, so a key that merely looks like a served path still fires. Everything else stays scanned.
    """
    def map_block(match):
        def entry(line_match):
            indent, key, _value, comma = line_match.groups()
            return '%s"%s": ""%s' % (indent, key if key not in SERVED_PATHS else "", comma)

        return match.group(1) + re.sub(MAP_ENTRY_RE, entry, match.group(2)) + match.group(3)

    out = IMPORTMAP_RE.sub(map_block, text)
    # The entry tag's integrity attribute.
    out = re.sub(r'(integrity=")(?:' + _HASH_BODY + r')"', lambda m: m.group(1) + '""', out)
    # The map's own hash source inside the CSP script-src.
    out = re.sub(r"(script-src[^;]*?)(?:'" + _HASH_BODY + r")'", lambda m: m.group(1) + "''", out)
    return out


def scan_ascii(key, text):
    return [f"{key} line {n}: not ASCII" for n, line in enumerate(text.splitlines(), 1) if not line.isascii()]


def scan_banned(key, text):
    return _lines(key, text, BANNED_RE, "banned word")


def scan_labels(key, text):
    return _lines(key, _scan_text(text), LABEL_RE, "review label")


def scan_digit_runs(key, text):
    return _lines(key, text, DIGIT_RE, "digit run of 7 or more")


def scan_hex_runs(key, text):
    return _lines(key, _scan_text(text), HEX_RE, "hex run of 8 or more")


def _base64_looking(literal):
    # Root-relative routes (/v1/...) and the 26-letter alphabet lines are the only exemptions.
    return not (literal.startswith("/v1/") or ALPHABET_RE.fullmatch(literal))


def scan_literals(key, text):
    return [f"{key} line {n}: base64-looking literal" for n, line in enumerate(text.splitlines(), 1)
            for found in LITERAL_RE.finditer(line) if _base64_looking(found.group(1))]


def scan_data_text(key, text):
    return _lines(key, text, DATA_RE, "data: text")


def scan_markup_base64(key, text):
    return _lines(key, _scan_text(text), MARKUP_RUN_RE, "base64 text of 17 or more characters")


def scan_line_cap(key, text):
    count = len(text.splitlines())
    return [f"{key}: {count} lines, the cap is 300"] if count >= 300 else []


RULES = [
    ("html_exact_tags", _file(HTML, html_exact_tags), HTML, "style-src 'self'", "style-src 'none'"),
    ("html_title", _file(HTML, html_title), HTML, "<title>Sign in</title>", "<title> </title>"),
    ("html_refs", _file(HTML, html_refs), HTML, '<link rel="stylesheet" href="css/signin.css">',
     '<link rel="stylesheet" href="css/signin.css">\n<link rel="stylesheet" href="css/extra.css">'),
    ("html_refs_extra_image", _file(HTML, html_refs), HTML, 'src="img/breaker-logo-dark.svg"',
     'src="img/other.svg"'),
    ("html_no_inline_script", _file(HTML, html_no_inline_script), HTML, "</head>",
     "<script>void 0;</script></head>"),
    ("html_sri", _file(HTML, html_sri), HTML, "'" + MAP_SOURCE + "'",
     "'" + MAP_SOURCE + "' 'unsafe-inline'"),
    ("html_no_attributes", _file(HTML, html_no_attributes), HTML, '<form id="signin-form">',
     '<form id="signin-form" style="margin: 0">'),
    ("html_no_http", _file(HTML, html_no_http), HTML, "<title>Sign in</title>", "<title>See http://x</title>"),
    ("html_password", _file(HTML, html_password), HTML, 'type="password" autocomplete="current-password"',
     'type="text" autocomplete="current-password"'),
    ("html_submit", _file(HTML, html_submit), HTML, 'type="submit" disabled', 'type="submit"'),
    ("html_status", _file(HTML, html_status), HTML, 'role="status" aria-live="polite"', 'role="status"'),
    ("html_ids", _file(HTML, html_ids), HTML, 'id="signin-status"', 'id="signin-state"'),
    ("html_status_text", html_status_text, HTML, '<p id="signin-status" role="status" aria-live="polite"></p>', '<p id="signin-status" role="status" aria-live="polite">SIGNAL</p>'),
    ("css_no_url_or_import", _file(CSS, css_no_url_or_import), CSS, "font-family: var(--font-body);",
     "background-image: url(x.png);"),
    ("css_colours", _file(CSS, css_colours), CSS, "color: var(--color-text);", "color: " + "#" + "fff;"),
    ("css_radius", _file(CSS, css_radius), CSS, "border-radius: var(--radius);", "border-radius: 5px;"),
    ("css_breakpoints", _file(CSS, css_breakpoints), CSS, "@media (min-width: 640px)",
     "@media (min-width: 641px)"),
    ("css_vars", css_vars, CSS, "color: var(--color-text);", "color: var(--color-missing);"),
    ("css_hidden", _file(CSS, css_hidden), CSS, "[hidden] { display: none; }", "[hidden] { display: block; }"),
    ("css_focus_and_touch", _file(CSS, css_focus_and_touch), CSS, ":focus-visible", ":focus-within"),
    ("css_text_field_touch", _file(CONTROLS, text_field_touch), CONTROLS, "min-height: var(--touch-target-min);",
     "min-height: auto;"),
    ("crypto_lines", _file(CRYPTO, crypto_lines), CRYPTO, "export const available = true;",
     "export const available = true;" + "\n//" * 30),
    ("crypto_no_import", _file(CRYPTO, crypto_import), CRYPTO, "export const available = true;",
     "import { x } from './x.js';\nexport const available = true;"),
    ("crypto_available", _file(CRYPTO, crypto_available), CRYPTO, "export const available = true;",
     "export const available = false;"),
    ("crypto_exports", _file(CRYPTO, crypto_exports), CRYPTO, "export const available = true;",
     "export const available = true;\nexport const extra = 1;"),
    ("crypto_throws", _file(CRYPTO, crypto_throws), CRYPTO,
     "export function seal(plaintext, recipientPublic, ephemeralPrivate) { return sealBox(plaintext, recipientPublic, ephemeralPrivate); }",
     "export function seal() { throw new Error('not available'); }"),
    ("crypto_forbidden", _file(CRYPTO, forbidden), CRYPTO, "export const available = true;",
     "export const available = true;\nexport const probe = eval;"),
    ("page_forbidden", _file(PAGE, page_forbidden_rule), PAGE, "export const PAGE_MESSAGES",
     "x.innerHTML = 1;\nexport const PAGE_MESSAGES"),
    ("page_imports", _file(PAGE, page_imports), PAGE,
     "import * as cryptoModule from './signin-crypto.js';\n"
     "import { createSignin } from './signin.js';\n"
     "import { createNet } from './signin-net.js';\n"
     "import { createBootstrapCrypto } from './bootstrap-crypto.js';\n"
     "import { createBootstrapNet } from './bootstrap-net.js';",
     "import * as cryptoModule from './signin-crypto.js';\n"
     "import { createSignin } from './signin.js';\n"
     "import { createNet } from './signin-net.js';\n"
     "import { createBootstrapCrypto } from './bootstrap-crypto.js';\n"
     "import { createBootstrapNet } from './bootstrap-net.js';\n"
     "import './extra.js';"),
    ("net_forbidden", _file(NET, forbidden), NET, "return { urls: URLS, fetchFn };",
     "return { urls: URLS, fetchFn, html: x.innerHTML };"),
    ("net_no_document_or_window", _file(NET, net_no_document_or_window), NET,
     "return { urls: URLS, fetchFn };", "return { urls: URLS, fetchFn, doc: document };"),
    ("net_no_import", _file(NET, no_import), NET, "const URLS = {", "import { x } from './x.js';\nconst URLS = {"),
    ("net_urls", _file(NET, net_urls), NET, "'/v1/auth/logout'", "'/v1/auth/logouts'"),
    ("scan_ascii", _scan(scan_ascii), HTML, "<title>Sign in</title>", "<title>Sign in\u00e9</title>"),
    ("scan_banned", _scan(scan_banned), HTML, "<title>Sign in</title>", "<title>Sign in " + "it" + "em</title>"),
    ("scan_labels", _scan(scan_labels), HTML, "<title>Sign in</title>", "<title>Sign in " + "K" + "1</title>"),
    ("scan_digit_runs", _scan(scan_digit_runs), HTML, "<title>Sign in</title>",
     "<title>Sign in " + "1234" + "567</title>"),
    ("scan_hex_runs", _scan(scan_hex_runs), HTML, "<title>Sign in</title>",
     "<title>Sign in " + "dead" + "beef0</title>"),
    ("scan_literals", _scan(scan_literals, JS_KEYS), PAGE, "export const PAGE_MESSAGES",
     "const x = 'abcdefghij" + "klmnopqrst';\nexport const PAGE_MESSAGES"),
    ("scan_data_text", _scan(scan_data_text, MARKUP_KEYS), HTML, "<title>Sign in</title>",
     "<title>" + "data:" + "x</title>"),
    ("scan_markup_base64", _scan(scan_markup_base64, MARKUP_KEYS), HTML, "<title>Sign in</title>",
     "<title>" + "Zm9vYmFy" + "YmF6cXV4MTIz" + "</title>"),
    ("scan_line_cap", _scan(scan_line_cap), HTML, "<title>Sign in</title>", "<title>Sign in</title>" + "\n" * 300),
]
ALL_RULES = [rule for _name, rule, _key, _old, _new in RULES]


def check_signin_page_sources(root):
    texts = load_inputs(root)
    return [problem for rule in ALL_RULES for problem in rule(texts)]


GOOD_HTML = "\n".join([
    "<!doctype html>",
    '<html lang="en"><head><meta charset="utf-8">',
    '<meta name="viewport" content="width=device-width, initial-scale=1">' + CSP_META,
    "<title>Sign in</title>",
    '<link rel="stylesheet" href="css/tokens.css"><link rel="stylesheet" href="css/controls.css"><link rel="stylesheet" href="css/signin.css"><link rel="stylesheet" href="css/screen-scale.css">',
    '<link rel="icon" type="image/svg+xml" href="img/breaker-icon.svg">',
    # The real map from signin.html, so the control baseline holds the same served keys and the same hash the CSP
    # source names. The secret scans are exempt on it exactly as they are on the real page.
    '<script type="importmap">' + SRI.map_content(_read(os.path.join(contract_support.ROOT, WEB, HTML))) + '</script>',
    '<script type="module" src="js/signin-page.js" integrity="' + ENTRY_INTEGRITY + '"></script></head><body>',
    '<img src="img/breaker-logo-light.svg" alt="Breaker"><img src="img/breaker-logo-dark.svg" alt="Breaker">',
    '<form id="signin-form">',
    '<input id="signin-username" name="username" type="text" autocomplete="username" required>',
    '<input id="signin-password" name="password" type="password" autocomplete="current-password" required>',
    '<button id="signin-submit" type="submit" disabled>Sign in</button></form>',
    '<p id="signin-status" role="status" aria-live="polite"></p></body></html>',
]) + "\n"
GOOD_CSS = "\n".join([
    "[hidden] { display: none; }",
    "body { color: var(--color-text); background: var(--color-bg); font-family: var(--font-body); }",
    "input { min-height: var(--touch-target-min); border: 1px solid var(--color-trim); "
    "border-radius: var(--radius); }",
    "button { min-height: var(--touch-target-min); border: 2px solid var(--color-primary); "
    "border-radius: var(--radius); color: var(--color-primary); background: var(--color-bg); }",
    ".signin button { width: 100%; min-height: var(--touch-target-min); }",
    "button:disabled { color: var(--color-text-muted); background: var(--color-surface); }",
    ":focus-visible { outline: 3px solid var(--color-primary); }",
    "@media (min-width: 640px) { body { margin: 0; } }",
    "@media (min-width: 1024px) { body { margin: 0; } }",
]) + "\n"
GOOD_CONTROLS = "\n".join([
    "input:not([type]),",
    'input[type="text"],',
    'input[type="password"] {',
    "  min-height: var(--touch-target-min);",
    "}",
]) + "\n"
GOOD_TOKENS = ":root {\n" + "\n".join(
    "  --%s: none;" % name for name in ("color-bg", "color-surface", "color-text", "color-text-muted",
                                        "color-primary", "color-trim", "font-body", "radius",
                                        "touch-target-min")) + "\n}\n"
GOOD_CRYPTO = "\n".join([
    "import { stretch } from './signin-kdf.js';",
    "import { x25519 } from './vendor/noble-curves/ed25519.js';",
    "import { seal as sealBox } from './signin-seal.js';",
    "export const available = true;",
    "export async function derive(password, salt, kdf) { try { return await stretch(password, salt, kdf); } catch { return null; } }",
    "export function boxPublicKey(boxKey) {",
    "  try {",
    "    if (!(boxKey instanceof Uint8Array) || boxKey.length !== 32) return null;",
    "    return x25519.getPublicKey(boxKey);",
    "  } catch { return null; }",
    "}",
    "export function seal(plaintext, recipientPublic, ephemeralPrivate) { return sealBox(plaintext, recipientPublic, ephemeralPrivate); }",
]) + "\n"
GOOD_PAGE = "\n".join([
    "import * as cryptoModule from './signin-crypto.js';",
    "import { createSignin } from './signin.js';",
    "import { createNet } from './signin-net.js';",
    "import { createBootstrapCrypto } from './bootstrap-crypto.js';",
    "import { createBootstrapNet } from './bootstrap-net.js';",
    "import { createCipher } from './aesgcm.js';",
    "import { unseal } from './unseal.js';",
    "import { createRecordEncrypt } from './conversion-encrypt.js';",
    "import { createRecordUpload } from './conversion-upload.js';",
    "import { createPendingSealed } from './pending-sealed.js';",
    "import { createPendingSealedNet } from './pending-sealed-net.js';",
    "export const PAGE_MESSAGES = Object.freeze({",
    "  not_available: '" + NOT_AVAILABLE + "',",
    "});",
    "export const RUN_FLAG_KEY = 'signin_run_open';",
    "function setRunFlag(on) {",
    "  if (on) window.sessionStorage.setItem(RUN_FLAG_KEY, '1');",
    "  else window.sessionStorage.removeItem(RUN_FLAG_KEY);",
    "}",
    "function takeRunFlag() {",
    "  const open = window.sessionStorage.getItem(RUN_FLAG_KEY) === '1';",
    "  if (open) window.sessionStorage.removeItem(RUN_FLAG_KEY);",
    "  return open;",
    "}",
]) + "\n"
GOOD_NET = "\n".join([
    "const URLS = { salt: '/v1/auth/salt', login: '/v1/auth/login', "
    "start: '/v1/auth/handoff/start', logout: '/v1/auth/logout' };",
    "export function createNet(fetchFn) { return { urls: URLS, fetchFn }; }",
]) + "\n"
GOOD = dict.fromkeys(SCAN, "")
GOOD.update({HTML: GOOD_HTML, CSS: GOOD_CSS, CRYPTO: GOOD_CRYPTO, PAGE: GOOD_PAGE, NET: GOOD_NET,
             TOKENS: GOOD_TOKENS, CONTROLS: GOOD_CONTROLS})


class WebFeSigninPagePinsTest(unittest.TestCase):

    def setUp(self):
        self.texts = load_inputs(contract_support.ROOT)

    def test_real_tree_is_clean(self):
        self.assertEqual(check_signin_page_sources(contract_support.ROOT), [])


def _real_test(rule):
    def test(self):
        self.assertEqual(rule(self.texts), [])
    return test


def _control_test(rule, key, old, new):
    def test(self):
        self.assertIn(old, GOOD[key], "control edit did not land")
        bad = dict(GOOD)
        bad[key] = GOOD[key].replace(old, new, 1)
        self.assertEqual(rule(GOOD), [], "the good text fails the rule")
        self.assertTrue(rule(bad), "the edited text does not fire the rule")
    return test


# Controls that are not rules of their own: the exemption must still fire on a token that is neither
# a served path nor a well-formed hash source, and the four mutants must each go red.
EXTRA_CONTROLS = [
    ("exempt_import_key", _scan(scan_markup_base64, MARKUP_KEYS), HTML, '{"integrity": {',
     '{"imports": {"' + RUN44 + '": "/js/x.js"}, "integrity": {'),
    ("exempt_extra_field", _scan(scan_markup_base64, MARKUP_KEYS), HTML, '{"integrity": {',
     '{"extra": "' + RUN44 + '", "integrity": {'),
    ("exempt_malformed_value", _scan(scan_markup_base64, MARKUP_KEYS), HTML, ENTRY_INTEGRITY,
     ENTRY_INTEGRITY + "A"),
    ("exempt_hex_text_node", _scan(scan_hex_runs, MARKUP_KEYS), HTML, "<title>Sign in</title>",
     "<title>Sign in deadbeef0</title>"),
    ("exempt_csp_run", _scan(scan_markup_base64, MARKUP_KEYS), HTML, "style-src 'self'",
     "style-src 'self' " + RUN44),
    ("exempt_key_not_served", _scan(scan_markup_base64, MARKUP_KEYS), HTML, '{"integrity": {',
     '{"integrity": {"/js/' + RUN44 + '.js": "' + ENTRY_INTEGRITY + '",'),
    ("mutant_second_inline_script", _file(HTML, html_no_inline_script), HTML, "</head>",
     "<script>void 0;</script></head>"),
    ("mutant_map_byte_changed", _file(HTML, html_sri), HTML, '{"integrity": {', '{"integrity ": {'),
    ("mutant_unsafe_inline", _file(HTML, html_sri), HTML, "'" + MAP_SOURCE + "'",
     "'" + MAP_SOURCE + "' 'unsafe-inline'"),
    ("mutant_entry_integrity_removed", _file(HTML, html_no_inline_script), HTML,
     ' integrity="' + ENTRY_INTEGRITY + '"', ""),
]

for _name, _rule, _key, _old, _new in RULES:
    setattr(WebFeSigninPagePinsTest, "test_" + _name, _real_test(_rule))
    setattr(WebFeSigninPagePinsTest, "test_control_" + _name, _control_test(_rule, _key, _old, _new))

for _name, _rule, _key, _old, _new in EXTRA_CONTROLS:
    setattr(WebFeSigninPagePinsTest, "test_control_" + _name, _control_test(_rule, _key, _old, _new))


# Controls for the run-flag rule of page_forbidden, and for the sessionStorage ban of net_forbidden and crypto_forbidden.
_page_storage = _file(PAGE, page_forbidden_rule)
STORAGE_CONTROLS = [
    ("crypto_session_storage", _file(CRYPTO, forbidden), CRYPTO, "export const available = true;",
     "export const available = true;\nwindow.sessionStorage.getItem('x');"),
    ("storage_second_key", _page_storage, PAGE, "getItem(RUN_FLAG_KEY) === '1'", "getItem(OTHER_FLAG_KEY) === '1'"),
    ("storage_get_other_literal", _page_storage, PAGE, "getItem(RUN_FLAG_KEY) === '1'",
     "getItem('signin_other') === '1'"),
    ("storage_set_value_not_one", _page_storage, PAGE, "setItem(RUN_FLAG_KEY, '1')", "setItem(RUN_FLAG_KEY, '2')"),
    ("storage_set_variable_value", _page_storage, PAGE, "setItem(RUN_FLAG_KEY, '1')", "setItem(RUN_FLAG_KEY, open)"),
    ("storage_set_template_key", _page_storage, PAGE, "setItem(RUN_FLAG_KEY, '1')",
     "setItem(`${RUN_FLAG_KEY}`, '1')"),
    ("storage_remove_other_key", _page_storage, PAGE, "else window.sessionStorage.removeItem(RUN_FLAG_KEY);",
     "else window.sessionStorage.removeItem('signin_other');"),
    ("storage_bare_name", _page_storage, PAGE, "if (open) window.sessionStorage.removeItem(RUN_FLAG_KEY);",
     "if (open) sessionStorage.removeItem(RUN_FLAG_KEY);"),
    ("storage_local_storage", _page_storage, PAGE, "export const PAGE_MESSAGES",
     "const saved = localStorage;\nexport const PAGE_MESSAGES"),
    ("storage_net_session_storage", _file(NET, forbidden), NET, "return { urls: URLS, fetchFn };",
     "return { urls: URLS, fetchFn, saved: sessionStorage };"),
    ("html_status_text_no_not_available", html_status_text, PAGE,
     "not_available: '" + NOT_AVAILABLE + "'", "not_available: ''"),
]
for _name, _rule, _key, _old, _new in STORAGE_CONTROLS:
    setattr(WebFeSigninPagePinsTest, "test_control_" + _name, _control_test(_rule, _key, _old, _new))
