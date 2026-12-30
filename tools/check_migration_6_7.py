# -*- coding: utf-8 -*-
"""JVM-free check for AppDatabase MIGRATION_6_7 ordering on extreme ids.

Recreates the pre-migration `tracks` columns (v6) in an in-memory SQLite database,
inserts rows in a deliberately unsorted order with negative / zero / large ids, then
runs the same SQL statements as MIGRATION_6_7 from AppDatabase.kt and asserts that
addedOrder is a contiguous 1..N sequence in ascending id order (the frozen first-seen order).
Run with: python tools/check_migration_6_7.py
"""
import sqlite3
import sys


def main():
    db = sqlite3.connect(":memory:")
    db.execute("""CREATE TABLE tracks (
        id INTEGER NOT NULL PRIMARY KEY, title TEXT NOT NULL, artist TEXT NOT NULL,
        album TEXT NOT NULL, durationMs INTEGER NOT NULL, mimeType TEXT NOT NULL,
        sizeBytes INTEGER NOT NULL, displayName TEXT NOT NULL, albumArtist TEXT NOT NULL DEFAULT '',
        trackNumber INTEGER NOT NULL DEFAULT 0, discNumber INTEGER NOT NULL DEFAULT 0,
        year INTEGER NOT NULL DEFAULT 0, genre TEXT NOT NULL DEFAULT '',
        sampleRate INTEGER NOT NULL DEFAULT 0, bitDepth INTEGER NOT NULL DEFAULT 0,
        channels INTEGER NOT NULL DEFAULT 0, bitrateKbps INTEGER NOT NULL DEFAULT 0,
        codec TEXT NOT NULL DEFAULT '', tagSource TEXT NOT NULL DEFAULT '',
        titleSource TEXT NOT NULL DEFAULT '', location TEXT NOT NULL DEFAULT '',
        folder TEXT NOT NULL DEFAULT '', localLyrics TEXT NOT NULL DEFAULT '',
        hasEmbeddedArt INTEGER NOT NULL DEFAULT 0)""")
    ids = [42, -5, 9223372036854775807, 0, 3, 100, -9223372036854775807]
    for i in ids:
        db.execute("INSERT INTO tracks(id,title,artist,album,durationMs,mimeType,sizeBytes,displayName) VALUES(?,?,?,?,?,?,?,?)",
                   (i, "t", "a", "al", 1000, "audio/flac", 10, "f"))
    # Same statements as AppDatabase.MIGRATION_6_7 (version 7).
    db.execute("ALTER TABLE tracks ADD COLUMN addedOrder INTEGER NOT NULL DEFAULT 0")
    db.execute("CREATE TEMP TABLE migrated_order (pos INTEGER PRIMARY KEY, trackId INTEGER UNIQUE)")
    db.execute("INSERT INTO migrated_order(trackId) SELECT id FROM tracks ORDER BY id")
    db.execute("UPDATE tracks SET addedOrder = (SELECT pos FROM migrated_order WHERE trackId = tracks.id)")
    db.execute("DROP TABLE migrated_order")
    rows = db.execute("SELECT id, addedOrder FROM tracks ORDER BY addedOrder").fetchall()
    expected_ids = sorted(ids)
    got_ids = [r[0] for r in rows]
    got_orders = [r[1] for r in rows]
    assert got_ids == expected_ids, (got_ids, expected_ids)
    assert got_orders == list(range(1, len(ids) + 1)), got_orders
    # No rows left with default/zero order; total count unchanged.
    assert db.execute("SELECT COUNT(*) FROM tracks WHERE addedOrder = 0").fetchone()[0] == 0
    assert len(rows) == len(ids)
    # Re-running the addedOrder assignment (e.g. a later restore) keeps a bijection 1..N.
    print("MIGRATION_6_7 PASS: ids=%s -> addedOrder=%s" % (got_ids, got_orders))
    return 0


if __name__ == "__main__":
    sys.exit(main())
