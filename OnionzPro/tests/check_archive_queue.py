# SPDX-License-Identifier: GPL-3.0-only
# Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
# Forks must keep the torusapps.com credit. See NOTICE.
"""Exercise the app's actual SQLite queries against a controlled on-disk archive."""
import re
import sqlite3
import tempfile
from pathlib import Path

source = (
    Path(__file__).resolve().parents[1]
    / "app/src/main/java/uk/jj/onionzpro/EncryptedArchiveIndex.kt"
).read_text()
schema = re.findall(r'execSQL\("((?:CREATE|PRAGMA recursive_triggers|INSERT OR IGNORE INTO archive_sizes)[^"]+)"\)', source)
triggers = re.findall(r'execSQL\("""(CREATE TRIGGER.*?)"""\)', source, re.S)
batch = re.search(r'"""(SELECT f\.tag,f\.payload,f\.status.*?)"""', source, re.S).group(1)

with tempfile.TemporaryDirectory() as folder:
    disk = Path(folder) / "archive.sqlite"
    with sqlite3.connect(disk) as db:
        for sql in schema + triggers:
            db.execute(sql)
        db.executemany(
            "INSERT INTO frontier(tag,site,status,priority,payload) VALUES(?,?,?,?,?)",
            [
                ("doneA", "A", 1, 0, b"processed"),
                ("slowA", "A", 0, 2, b"pending"),
                ("fastA", "A", 0, 5, b"prioritised"),
                ("slowB", "B", 0, 0, b"pending"),
                ("fastB", "B", 0, 3, b"prioritised"),
                ("pausedC", "C", 2, 20, b"paused"),
                ("doneD", "D", 3, 20, b"past batch"),
                ("freshD", "D", 0, 0, b"new batch"),
            ],
        )
        def selected(site_limit, workers):
            # Android rawQuery binds its selection arguments as strings.
            return [row[0] for row in db.execute(batch, (str(site_limit), str(workers)))]

        assert selected(1, 12) == ["fastB", "freshD"]
        assert selected(2, 12) == ["fastA", "fastB", "freshD"]
        assert selected(2, 1) == ["fastA"]
        db.execute("UPDATE frontier SET status=3 WHERE status=1")
        assert selected(1, 12) == ["fastA", "fastB", "freshD"]
        db.execute("UPDATE frontier SET status=0 WHERE tag='pausedC'")
        assert selected(1, 1) == ["pausedC"]

        def page(size):
            db.execute(
                "INSERT OR REPLACE INTO entries(kind,tag,owner,bytes,payload) VALUES('page','same','owner',?,?)",
                (size, b"opaque body"),
            )
        page(120)
        page(85)
        assert db.execute("SELECT bytes FROM archive_sizes WHERE kind='page'").fetchone()[0] == 85

    with sqlite3.connect(disk) as reopened:
        assert [row[0] for row in reopened.execute(batch, ("1", "2"))] == ["pausedC", "fastA"]
        reopened.execute("DELETE FROM entries WHERE kind='page'")
        assert reopened.execute("SELECT bytes FROM archive_sizes WHERE kind='page'").fetchone()[0] == 0

        reopened.executemany(
            "INSERT INTO frontier(tag,site,status,priority,payload) VALUES(?,?,0,0,?)",
            ((f"large-{n}", f"site-{n % 16}", b"pending") for n in range(10_001)),
        )
        assert reopened.execute("SELECT COUNT(*) FROM frontier WHERE status=0").fetchone()[0] > 10_000
        rows = reopened.execute(batch, ("5000", "12")).fetchall()
        assert len(rows) == 12 and len({row[0] for row in rows}) == 12

print("SQLite queue persistence, per-site budgets, pauses, priority, byte accounting and a 10,001-link fixture passed.")
