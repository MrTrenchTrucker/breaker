"""The sync checks, in their set order, and the runner that gives each a verdict.

A check returns None for PASS, ("SKIP", reason) for SKIP, or raises Stop for FAIL.
Where a later check needs state from an earlier one, the state is set before the
assertions run, so one failure does not take the later checks down with it.
"""

from collections import Counter

from prove_sync_lib import (CURSOR_ANY, CURSOR_THREE, CURSOR_TWO, LIVE_KEYS, PAGE_KEYS,
                            PAGE_SIZE, TOMB_KEYS, Stop, delete, expect, final_next,
                            full_walk, ids_of, items_of, live_ids, pull, push, uid)
from prove_sync_refusals import check_9

WALK_RECORDS = PAGE_SIZE + 1


def check_1(s):
    s.id1 = uid()
    expect(push(s, s.tokens["A"], s.id1, s.version), 204, "push")


def check_2(s):
    expect(push(s, s.tokens["A"], s.id1, s.version), 204, "repeat push")
    pages = full_walk(s, s.tokens["A"], since=s.a_cursor)
    live = [it for it in items_of(pages)
            if it.get("client_id") == s.id1 and it.get("deleted") is False]
    if len(live) != 1:
        raise Stop("the incremental walk does not hold the record live exactly once")


def check_3(s):
    if s.version < 1:
        raise Stop("the key version is below 1")
    low = uid()
    s.never_ids.append(low)
    expect(push(s, s.tokens["A"], low, s.version - 1), 409, "lower push")


def check_4(s):
    high = uid()
    s.never_ids.append(high)
    expect(push(s, s.tokens["A"], high, s.version + 1), 409, "above push")


def check_5(s):
    status, body = pull(s, s.tokens["A"])
    expect(status, 200, "pull")
    if not isinstance(body, dict) or set(body) != PAGE_KEYS:
        raise Stop("the page members are not items, next and more")
    items = body["items"]
    if not isinstance(items, list) or len(items) > PAGE_SIZE or not isinstance(body["more"], bool):
        raise Stop("the page items or more are malformed")
    if any(not isinstance(it, dict) or set(it) != LIVE_KEYS or it["deleted"] is not False for it in items):
        raise Stop("a live item does not have the live members")
    nxt = body["next"]
    if not isinstance(nxt, str) or not CURSOR_ANY.fullmatch(nxt) or not nxt.startswith("%d-" % s.account_id):
        raise Stop("the next cursor has the wrong form")
    if s.id1 not in live_ids(full_walk(s, s.tokens["A"])):
        raise Stop("the full walk does not hold the record live")


def check_6(s):
    problems = []
    pages = full_walk(s, s.tokens["B"], since=s.b_cursor)
    if not any(it.get("client_id") == s.id1 and it.get("deleted") is False
               and it.get("key_version") == s.version for it in items_of(pages)):
        problems.append("the second device does not see the push as live")
    if set(ids_of(pages)) & set(s.never_ids):
        problems.append("a refused id is stored")
    s.b_cursor2 = final_next(pages)
    s.id2 = uid()
    expect(push(s, s.tokens["B"], s.id2, s.version), 204, "device B push")
    if s.id2 not in live_ids(full_walk(s, s.tokens["A"], since=s.a_cursor)):
        problems.append("device A does not see the second push as live")
    if problems:
        raise Stop(problems[0])


def check_7(s):
    s.id_del = uid()
    expect(push(s, s.tokens["A"], s.id_del, s.version), 204, "push")
    expect(delete(s, s.tokens["A"], s.id_del), 204, "delete")
    problems = []
    pages = full_walk(s, s.tokens["B"], since=s.b_cursor2)
    tomb = [it for it in items_of(pages) if it.get("client_id") == s.id_del]
    if len(tomb) != 1 or tomb[0].get("deleted") is not True or set(tomb[0]) != TOMB_KEYS:
        problems.append("the second device does not see the tombstone")
    s.b_cursor3 = final_next(pages)
    if s.id_del in live_ids(full_walk(s, s.tokens["A"])):
        problems.append("the probe account still holds the deleted record live")
    if problems:
        raise Stop(problems[0])


def check_8(s):
    expect(delete(s, s.tokens["A"], s.id_del), 204, "repeat delete")
    s.unknown = uid()
    expect(delete(s, s.tokens["A"], s.unknown), 204, "unknown delete")
    ids = ids_of(full_walk(s, s.tokens["B"], since=s.b_cursor3))
    if s.id_del in ids or s.unknown in ids:
        raise Stop("a repeat or unknown delete left an item in the feed")


def page_problems(pages):
    """Shape of a full no-cursor walk: several pages, cursor forms, more flags, no repeats."""
    out = []
    if len(pages) < 2:
        out.append("the full walk has one page only")
    for page in pages[:-1]:
        if page.get("more") is not True or not CURSOR_THREE.fullmatch(str(page.get("next"))):
            out.append("a page before the last has the wrong more or next")
    last = pages[-1]
    if last.get("more") is not False or not CURSOR_TWO.fullmatch(str(last.get("next"))):
        out.append("the last page has the wrong more or next")
    nexts = [str(page.get("next")) for page in pages]
    if len(set(nexts)) != len(nexts):
        out.append("a cursor repeats")
    if any(len(page["items"]) > PAGE_SIZE for page in pages):
        out.append("a page holds more than the page size")
    return out


def check_10(s):
    for number in range(1, WALK_RECORDS + 1):
        cid = uid()
        expect(push(s, s.tokens["A"], cid, s.version), 204, "walk push %d" % number)
        s.bulk_ids.append(cid)
    bulk = set(s.bulk_ids)
    problems = []
    pages = full_walk(s, s.tokens["A"])
    counts = Counter(ids_of(pages))
    if any(counts[cid] != 1 for cid in bulk):
        problems.append("the full walk does not hold every walked record exactly once")
    problems += page_problems(pages)
    b_pages = full_walk(s, s.tokens["B"], since=s.b_cursor3)
    b_counts = Counter(ids_of(b_pages))
    if any(b_counts[cid] != 1 for cid in bulk) or any(
            it.get("deleted") is not False for it in items_of(b_pages) if it.get("client_id") in bulk):
        problems.append("the second device does not see every walked record live once")
    if len(b_pages) < 2 or any(len(page["items"]) > PAGE_SIZE for page in b_pages):
        problems.append("the second device walk has the wrong page shape")
    if problems:
        raise Stop(problems[0])


def check_11(s):
    problems = []
    pages_c = full_walk(s, s.tokens["C"])
    set_c = live_ids(pages_c)
    set_a = live_ids(full_walk(s, s.tokens["A"]))
    if set_c != set_a:
        problems.append("the third device live set differs from the probe account")
    if not ({s.id1, s.id2} | set(s.bulk_ids)) <= set_c:
        problems.append("the third device lacks a live record")
    if (set(s.never_ids) | {s.id_del, s.unknown}) & set_c:
        problems.append("a refused or deleted id is live for the third device")
    if any(it.get("deleted") is not False for it in items_of(pages_c)):
        problems.append("the third device walk holds a tombstone")
    if problems:
        raise Stop(problems[0])


CHECKS = (check_1, check_2, check_3, check_4, check_5, check_6, check_7, check_8,
          check_9, check_10, check_11)


def run_checks(s, tally):
    """Run the checks in order; every one gets exactly one verdict line."""
    for number, check in enumerate(CHECKS, 1):
        try:
            outcome = check(s)
        except Stop as stop:
            outcome = ("FAIL", stop.reason)
        except Exception as exc:
            outcome = ("FAIL", "check error: " + type(exc).__name__)
        if outcome is None:
            outcome = ("PASS", "")
        tally.add(number, outcome[0], outcome[1])
