"""Constant reader of the refusals proof: values of Kotlin constants read from the source.

Standard library only. A declaration is read by its exact name, so a longer name that
starts the same way never satisfies it. The reader gives the number of an Int or Long
declaration (underscore separators and a Long suffix allowed) and None for anything it
cannot read as a plain number. Nothing here prints a value.
"""

import os


def _find_kotlin_file(root, name):
    for dirpath, _dirnames, filenames in os.walk(root):
        if name in filenames:
            return os.path.join(dirpath, name)
    return None


def _number(text):
    digits = text.strip()
    if digits[-1:] in ("L", "l"):
        digits = digits[:-1]
    try:
        return int(digits.replace("_", ""))
    except ValueError:
        return None


def _read_int_constant(path, name):
    """Read an Int/Long constant declaration by exact name; None when absent.

    The name is matched exactly: the character after it must be a space, ':' or '=',
    so a planted LOGIN_PER_ADDRESS_X does not satisfy LOGIN_PER_ADDRESS.
    """
    if not path or not os.path.isfile(path):
        return None
    needle = "const val " + name
    with open(path, "r", encoding="utf-8") as handle:
        for line in handle:
            stripped = line.strip()
            start = stripped.find(needle)
            if start < 0:
                continue
            after = start + len(needle)
            if after < len(stripped) and stripped[after] not in (" ", ":", "="):
                continue
            if "=" not in stripped:
                continue
            return _number(stripped.split("=", 1)[1])
    return None


def read_rate_limits(repo_root):
    """Read the login caps and the fixed window from the source constants.
    Returns (login_per_address, login_global, window_seconds); missing is None.
    """
    login_route = _find_kotlin_file(repo_root, "AuthLoginRoute.kt")
    counter_store = _find_kotlin_file(repo_root, "RateLimitCounterStore.kt")
    window_ms = _read_int_constant(counter_store, "WINDOW_MS")
    window_seconds = window_ms // 1000 if window_ms is not None else None
    return (_read_int_constant(login_route, "LOGIN_PER_ADDRESS"),
            _read_int_constant(login_route, "LOGIN_GLOBAL"),
            window_seconds)
