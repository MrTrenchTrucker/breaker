"""Every unpack limit of `parakeet` and `small` leaves at least 20 percent room
over the measured archive, so a re-upload that grows a little still unpacks.

The measured figures come from the two committed listings (the name and size
columns of the real archives), never from a number typed here:

* the largest entry of the archive, one the app does not use included, because
  the extractor holds every entry to that limit;
* the four files the app writes;
* the decompressed tar stream: a 512 byte header per entry, each file filled up
  to 512 bytes, 1024 bytes of end mark, the whole filled up to 10240 bytes;
* the number of entries, and the deepest name.

Run: python3 -m unittest discover -s tests/unit/shared/model-registry
"""
import os
import unittest

import model_registry_support as ts
from test_parakeet_archive_members import FILE_KEYS, read_listing

FIXTURES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "fixtures")


def with_room(measured):
    """measured x 1.2, rounded up, in whole numbers."""
    return -(-measured * 12 // 10)


def stream_bytes(rows):
    """The length of the tar stream that holds `rows`."""
    blocks = sum(1 + -(-size // 512) for _, size in rows) + 2
    return -(-blocks // 20) * 10240


def measured(entry, rows):
    top = rows[0][0]
    sizes = dict(rows)
    return {"limit_entry_bytes": max(sizes.values()),
            "limit_written_bytes": sum(sizes[top + entry["files"][k]] for k in FILE_KEYS),
            "limit_stream_bytes": stream_bytes(rows),
            "limit_entries": len(rows),
            "limit_depth": max(len(name.rstrip("/").split("/")) for name, _ in rows)}


class LimitHeadroomTest(unittest.TestCase):
    def check(self, eid):
        entry = ts.entry(eid)
        found = measured(entry, read_listing(os.path.join(FIXTURES, f"{eid}-archive-listing.txt")))
        tight = {k: f"{entry['limits'][k]}, needs {with_room(v)}" for k, v in found.items()
                 if entry["limits"][k] < with_room(v)}
        self.assertEqual({}, tight, f"model-registry: {eid} limits without 20 percent room")
        return found

    def test_every_parakeet_limit_has_twenty_percent_room(self):
        found = self.check("parakeet")
        self.assertEqual((653312901, 671607391, 672501760, 12, 3), tuple(found.values()))

    def test_every_small_limit_has_twenty_percent_room(self):
        found = self.check("small")
        self.assertEqual((276577303, 113562408, 390983680, 13, 3), tuple(found.values()))

    def test_the_room_is_rounded_up(self):
        self.assertEqual([0, 2, 12, 14, 783975482],
                         [with_room(n) for n in (0, 1, 10, 11, 653312901)])


if __name__ == "__main__":
    unittest.main()
