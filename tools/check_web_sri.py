#!/usr/bin/env python3
"""Build check: every served module the pages load carries an integrity hash that matches its bytes.

Fails when a served module is missing from a page's import map or its hash does not match the file,
when an entry script tag has no integrity or its hash does not match the file it loads, or when the
import map's own sha256 is not the hash the page's CSP script-src allows. The served tree comes from
tools/assemble_weblibs_test_tree.py, so the bytes checked here are the bytes the build copies,
including the noble-curves import rewrites.

Run: python3 tools/check_web_sri.py
"""
import base64
import hashlib
import importlib.util
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WEB = os.path.join("server", "modules", "web-fe", "src", "main", "resources", "web")
HELPER = os.path.join(ROOT, "tools", "assemble_weblibs_test_tree.py")
PAGES = ("index.html", "signin.html")

IMPORTMAP_RE = re.compile(r'<script type="importmap">(.*?)</script>', re.S)
ENTRY_RE = re.compile(r'<script type="module" src="([^"]+)" integrity="([^"]+)"></script>')
SCRIPT_SRC_RE = re.compile(r"script-src\s+([^;]*)")
# Well-formed is exactly sha256-<43 base64 chars>=, sha384-<64 base64 chars> or sha512-<86>==.
HASH_BODY = (r"sha256-[A-Za-z0-9+/]{43}="
             r"|sha384-[A-Za-z0-9+/]{64}"
             r"|sha512-[A-Za-z0-9+/]{86}==")
HASH_SOURCE_RE = re.compile(r"(" + HASH_BODY + r")")


def _helper():
    spec = importlib.util.spec_from_file_location("assemble_weblibs_test_tree", HELPER)
    if spec is None or spec.loader is None:
        raise AssertionError("cannot load the served-tree tables from " + HELPER)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def served_files():
    """[(url_path, bytes)] for every .js the pages can load, in served order."""
    helper = _helper()
    web_js = os.path.join(helper.WEB_SRC, "js")
    out = []
    for dirpath, dirnames, filenames in os.walk(web_js):
        dirnames.sort()
        for name in sorted(filenames):
            if not name.endswith(".js"):
                continue
            full = os.path.join(dirpath, name)
            rel = os.path.relpath(full, web_js).replace(os.sep, "/")
            with open(full, "rb") as fh:
                out.append(("/js/" + rel, fh.read()))
    for sub_module, vendor_lib in helper.COPY_MAPPING:
        src = os.path.join(helper.WEBLIBS, sub_module)
        rewritten = {}
        if sub_module == helper.REWRITE_LIB:
            named = sorted({path for path, _old, _new in helper.REWRITES})
            rewritten = helper.apply_rewrites(
                {path: helper._read_text(os.path.join(src, *path.split("/"))) for path in named})
        for rel in helper._vendor_files(sub_module):
            if not rel.endswith(".js"):
                continue  # a LICENSE rides along in the served tree but is not a module
            url = "/js/vendor/" + vendor_lib + "/" + rel
            if rel in rewritten:
                out.append((url, rewritten[rel].encode("utf-8")))
            else:
                with open(os.path.join(src, *rel.split("/")), "rb") as fh:
                    out.append((url, fh.read()))
    for path, source in helper.served_info_pages():
        if path.endswith(".js"):
            with open(source, "rb") as fh:
                out.append(("/" + path, fh.read()))
    return sorted(out)


def served_paths():
    """The served module paths, the membership list a map key must equal to be a real module."""
    return [url for url, _ in served_files()]


def integrity(data):
    return "sha256-" + base64.b64encode(hashlib.sha256(data).digest()).decode("ascii")


def map_text(entries):
    """The inline import map's text: one entry per line, sorted by URL."""
    lines = ['{"integrity": {']
    for index, (url, _) in enumerate(entries):
        comma = "," if index < len(entries) - 1 else ""
        lines.append('  "%s": "%s"%s' % (url, integrity(_), comma))
    lines.append("}}")
    return "\n".join(lines)


def map_block(entries):
    """The whole inline import map script element, including the newline after its start tag. The text a
    browser hashes for the CSP source is what sits between the two tags. The end tag stands on the last line
    of the map, because every line of index.html counts for the line cap of the pages."""
    return '<script type="importmap">\n' + map_text(entries) + "</script>\n"


def map_content(html):
    """The text of the page's import map, exactly as the browser sees it, or None."""
    found = IMPORTMAP_RE.search(html)
    return found.group(1) if found else None


def map_entries(html):
    """The integrity object of the page's import map, or None when there is no map or no object."""
    content = map_content(html)
    if content is None:
        return None
    try:
        parsed = json.loads(content)
    except ValueError:
        return None
    section = parsed.get("integrity")
    return section if isinstance(section, dict) else None


def _csp_sources(html):
    found = SCRIPT_SRC_RE.search(html)
    if found is None:
        return []
    return HASH_SOURCE_RE.findall(found.group(1))


def check_page(name, html, served):
    """The problems in one page, or [] when the page is sound."""
    if html is None:
        return [name + ": missing file"]
    problems = []
    entries = map_entries(html)
    if entries is None:
        return [name + ": no import map with an integrity object"]

    by_path = dict(served)
    for path in by_path:
        if path not in entries:
            problems.append(name + ": served module " + path + " is missing from the import map")
        elif entries[path] != integrity(by_path[path]):
            problems.append(name + ": import map hash for " + path + " does not match the served file")
    for path in sorted(set(entries) - set(by_path)):
        problems.append(name + ": import map names " + path + ", which is not a served module")

    entry = ENTRY_RE.search(html)
    if entry is None:
        problems.append(name + ": the entry script tag has no integrity attribute")
    else:
        src, want = entry.group(1), entry.group(2)
        url = "/js/" + src.removeprefix("js/")
        if url not in by_path:
            problems.append(name + ": entry script " + src + " is not a served module")
        elif want != integrity(by_path[url]):
            problems.append(name + ": entry script " + src + " integrity does not match the served file")

    content = map_content(html)
    if content is not None and integrity(content.encode("utf-8")) not in _csp_sources(html):
        problems.append(name + ": the import map hash is not allowed by the CSP script-src")
    if "unsafe-inline" in html:
        problems.append(name + ": the CSP allows unsafe-inline")
    return problems


def check(root=ROOT):
    """The problems across both pages, or [] when the served tree and the pages agree."""
    served = served_files()
    problems = []
    for name in PAGES:
        path = os.path.join(root, WEB, name)
        try:
            with open(path, encoding="utf-8") as fh:
                html = fh.read()
        except (OSError, UnicodeDecodeError):
            html = None
        problems += check_page(name, html, served)
    return problems


def main():
    problems = check()
    for problem in problems:
        print("FAIL " + problem)
    print("%d served modules checked, %d problems" % (len(served_paths()), len(problems)))
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
