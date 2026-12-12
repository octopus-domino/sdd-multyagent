"""Offline cutover only. Never open a missing SQLite file in create mode."""
from contextlib import contextmanager, closing
import hashlib
from itertools import zip_longest
import json
import os
from pathlib import Path
import sqlite3

from receipt_store import COLUMNS, connect


@contextmanager
def legacy(path, initialize):
    if path.is_symlink() or (not initialize and not path.is_file()) or (initialize and path.exists()):
        raise RuntimeError("Expected existing SQLite receipts or explicit initialization without a file")
    if initialize:
        yield None
        return
    # Block writes across integrity check, backup, transfer and PostgreSQL commit.
    # A separate reader includes committed WAL pages in the consistent online backup.
    uri = path.resolve().as_uri()
    with closing(sqlite3.connect(uri + "?mode=rw", uri=True, timeout=3)) as lock:
        lock.execute("BEGIN IMMEDIATE")
        with closing(sqlite3.connect(uri + "?mode=ro", uri=True)) as src:
            if src.execute("PRAGMA integrity_check").fetchall() != [("ok",)]:
                raise RuntimeError("SQLite integrity check failed")
            names = [col[1] for col in src.execute("PRAGMA table_info(receipt)")]
            if sorted(names) != sorted(COLUMNS.split(",")):
                raise RuntimeError("Unexpected SQLite receipt schema")
            yield src


def rows(db):
    if db is not None:
        yield from db.execute("SELECT " + COLUMNS + " FROM receipt ORDER BY id COLLATE BINARY")


def fingerprint(records):
    digest = hashlib.sha256()
    count = 0
    for row in records:
        digest.update(json.dumps(row, ensure_ascii=False, separators=(",", ":")).encode() + b"\n")
        count += 1
    return digest.hexdigest(), count


def backup(src, path, expected):
    target = path.with_name("receipts-" + expected[0] + ".sqlite3")
    if not target.exists():
        import tempfile
        with tempfile.NamedTemporaryFile(dir=path.parent) as tmp:
            with closing(sqlite3.connect(tmp.name)) as dest:
                src.backup(dest)
                dest.execute("PRAGMA journal_mode=DELETE")
            os.link(tmp.name, target)
    if target.is_symlink() or not target.is_file():
        raise RuntimeError("Unexpected backup target")
    with closing(sqlite3.connect(target.resolve().as_uri()+"?mode=ro", uri=True)) as copy:
        if fingerprint(rows(copy)) != expected or copy.execute("PRAGMA integrity_check").fetchall() != [("ok",)]:
            raise RuntimeError("Invalid SQLite backup")


def migrate(path, factory=connect, *, initialize=False, check=False):
    with legacy(path, initialize) as src:
        expected = fingerprint(rows(src))
        with factory() as db:
            db.execute("SELECT pg_advisory_xact_lock(8089,1)")
            previous = db.execute("SELECT source_sha256,imported FROM tool_gateway.cutover").fetchone()
            if previous and previous != expected:
                raise RuntimeError("Legacy source changed after migration")
            if src is not None:
                backup(src, path, expected)
            if not previous:
                if db.execute("SELECT EXISTS(SELECT FROM tool_gateway.receipt)").fetchone()[0]:
                    raise RuntimeError("Unsealed nonempty target, inspect before retry")
                with db.cursor().copy("COPY tool_gateway.receipt (" + COLUMNS + ") FROM STDIN") as stream:
                    for row in rows(src):
                        stream.write_row(row)
                with db.cursor(name="verify_transfer") as cursor:
                    cursor.execute('SELECT ' + COLUMNS + ' FROM tool_gateway.receipt ORDER BY id COLLATE "C"')
                    if any(a != b for a, b in zip_longest(rows(src), cursor)):
                        raise RuntimeError("Receipt comparison failed")
                db.execute("INSERT INTO tool_gateway.cutover (source_sha256,imported) VALUES (%s,%s)", expected)
                if check:
                    # Rehearse the complete copy with real constraints before retiring the old gateway.
                    db.rollback()
            else:
                # A verified rerun may have additional native rows. Never rewrite a final result.
                with db.cursor(name="verify_history") as cursor:
                    cursor.execute('SELECT ' + COLUMNS + ' FROM tool_gateway.receipt ORDER BY id COLLATE "C"')
                    current = iter(cursor)
                    for old in rows(src):
                        new = next(current, None)
                        while new and new[0] < old[0]:
                            new = next(current, None)
                        if new != old and not (new and old[6] == "RUNNING" and new[:6] == old[:6]
                                               and new[8] == old[8] and new[6] != "RUNNING"):
                            raise RuntimeError("Imported history differs")
        return expected


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser()
    parser.add_argument("--initialize-empty", action="store_true")
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    os.umask(0o077)
    try:
        checksum, size = migrate(Path.home() / "receipts/receipts.db",
                                 initialize=args.initialize_empty, check=args.check)
    except Exception as exc:
        raise SystemExit("Receipt migration stopped (" + type(exc).__name__ + "). Inspect source and target. No automatic retry.") from None
    print("Preflight" if args.check else "Verified", "receipts:", size, "SHA-256:", checksum)
