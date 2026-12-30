"""Exercise the current Room 6->7 SQL in isolated in-memory SQLite.

This is a SQL/data check, not an Android Room migration or device upgrade.
The separate check_migration_6_7.py remains the historical standalone check.
"""
from pathlib import Path
import re
import sqlite3

ROOT = Path(__file__).resolve().parents[1]
DATABASE = ROOT / "app/src/main/java/dev/localaudio/player/data/AppDatabase.kt"


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def migration_sql():
    source = DATABASE.read_text(encoding="utf-8")
    start = source.index("private val MIGRATION_6_7")
    end = source.index("private val MIGRATION_5_6", start)
    block = source[start:end]
    statements = re.findall(r'db\.execSQL\("([^"\n]+)"\)', block)
    # Do not silently ignore a new dynamic/multiline SQL call.
    require(len(statements) == block.count("db.execSQL(") == 5,
            "6->7 migration SQL shape changed; update the host check")
    return statements


def database(ids):
    db = sqlite3.connect(":memory:")
    db.execute("CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY, title TEXT NOT NULL)")
    db.executemany("INSERT INTO tracks(id,title) VALUES(?,?)",
                   [(i, f"track-{i}") for i in ids])
    db.commit()
    return db


def main():
    statements = migration_sql()
    ids = [42, -5, 9223372036854775807, 0, 3, 100, -9223372036854775808]
    for values in ([], [0], ids):
        db = database(values)
        try:
            db.execute("BEGIN")
            for sql in statements:
                db.execute(sql)
            db.commit()
            actual = db.execute("SELECT id,title,addedOrder FROM tracks ORDER BY addedOrder").fetchall()
            expected = [(i, f"track-{i}", n) for n, i in enumerate(sorted(values), 1)]
            require(actual == expected, f"migration rows mismatch: {actual!r}")
            require(not db.execute("SELECT name FROM sqlite_temp_master WHERE name='migrated_order'").fetchall(),
                    "temporary migration table leaked")
        finally:
            db.close()
    # SQLite transactional rollback is a host property; Room's actual Android
    # upgrade and power-loss behavior still need their own device evidence.
    for stop in range(1, len(statements) + 1):
        db = database(ids)
        try:
            db.execute("BEGIN")
            for sql in statements[:stop]:
                db.execute(sql)
            db.rollback()
            columns = [row[1] for row in db.execute("PRAGMA table_info(tracks)")]
            require(columns == ["id", "title"], f"partial schema after rollback at {stop}")
            require(db.execute("SELECT COUNT(*) FROM tracks").fetchone()[0] == len(ids),
                    f"lost rows after rollback at {stop}")
        finally:
            db.close()
    print(f"PASS current 6->7 SQL: 3 datasets, {len(statements)} rollback points")


if __name__ == "__main__":
    main()
