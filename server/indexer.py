"""增量索引：扫描来源 → 合并到 title / episode。扫描在后台线程执行，写入串行化。"""
import logging
import re
import sqlite3
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from media_catalog import natural_order, normalized
from title_match import phonetic_units

from .db import Database
from .providers import PROVIDERS, Entry, episode_numbers, split_year

log = logging.getLogger("hls.indexer")

def pinyin_keys(name: str) -> tuple[str, str]:
    """返回 (全拼, 首字母)，例如 谷雨 → ('guyu', 'gy')。非汉字原样保留。"""
    clean = phonetic_units(name)
    return "".join(clean), "".join(s[0] for s in clean)


def slug_of(name: str) -> str:
    return re.sub(r"[\s·._\-:：]+", "", normalized(name))


def sync_favorites(db):
    """让本地收藏始终指向同一部影片。

    title.id 在影片移除后会被新影片复用，因此以 slug 为准重新对应编号；
    影片暂时不在片库时保留收藏，等它重新出现再恢复。
    """
    rows = db.execute(
        """SELECT f.fav_key, f.slug, f.name, t.slug AS title_slug, t.name AS title_name
             FROM favorite f LEFT JOIN title t ON t.id = f.title_id WHERE f.kind='local'"""
    ).fetchall()
    slugs = {}
    for row in rows:
        same_title = row["title_slug"] and row["title_name"] == row["name"]
        slugs[row["fav_key"]] = row["slug"] or (row["title_slug"] if same_title else slug_of(row["name"]))
    # 先全部换成临时键，避免编号互换时主键冲突
    for key, slug in slugs.items():
        db.execute("UPDATE OR REPLACE favorite SET fav_key=?, slug=?, title_id=NULL WHERE fav_key=?",
                   (f"local-missing:{slug}", slug, key))
    db.execute(
        """UPDATE favorite SET title_id=(SELECT id FROM title WHERE title.slug=favorite.slug)
            WHERE kind='local'"""
    )
    db.execute("UPDATE favorite SET fav_key='local:' || title_id WHERE kind='local' AND title_id IS NOT NULL")


class TitleIndex:
    """合并期间放在内存里的片名表。逐条查库要整表比对，条目多时会长时间占住写锁。"""

    COLUMNS = ("id", "slug", "original_name", "year", "overview", "genres", "rating", "poster", "backdrop")

    def __init__(self, db):
        self.groups: dict[str, list[dict]] = {}
        for row in db.execute(f"SELECT {', '.join(self.COLUMNS)} FROM title ORDER BY id"):
            self.add(dict(row))

    def add(self, row: dict):
        self.groups.setdefault(row["slug"].split("|", 1)[0], []).append(row)

    def named(self, base: str) -> list[dict]:
        return [row for row in self.groups.get(base.split("|", 1)[0], ())
                if row["slug"] == base or row["slug"].startswith(f"{base}|")]


def sort_key(label: str) -> str:
    parts = natural_order(label)
    return "|".join(f"{p:010d}" if kind == 0 else str(p) for kind, p in parts)


class Indexer:
    def __init__(self, database: Database):
        self.db = database
        self.pool = ThreadPoolExecutor(max_workers=1, thread_name_prefix="indexer")
        self.running: set[int] = set()
        self.lock = threading.Lock()

    def schedule(self, source_id: int):
        with self.lock:
            if source_id in self.running:
                return
            self.running.add(source_id)
        try:
            self._set_status(source_id, "scanning")
            self.pool.submit(self._run, source_id)
        except Exception:  # 没排上队就撤销登记，否则这个来源再也扫不了
            with self.lock:
                self.running.discard(source_id)
            raise

    def _set_status(self, source_id: int, status: str, message: str = "", scanned_at: float | None = None):
        with self.db.write_lock, self.db.connect() as db:
            db.execute("UPDATE source SET status=?, message=?, scanned_at=COALESCE(?, scanned_at) WHERE id=?",
                       (status, message, scanned_at, source_id))

    def schedule_all(self):
        with self.db.connect() as db:
            ids = [row[0] for row in db.execute("SELECT id FROM source")]
        for source_id in ids:
            try:
                self.schedule(source_id)
            except sqlite3.Error:  # 一个来源排不上不影响启动和其他来源
                log.exception("source could not be scheduled: %s", source_id)

    def _run(self, source_id: int):
        try:
            self.scan(source_id)
        except Exception:  # 扫描失败只影响该来源
            log.exception("scan failed: %s", source_id)
            try:
                self._set_status(source_id, "error", "扫描时出错，请重新扫描。", time.time())
            except sqlite3.Error:
                log.exception("scan status could not be saved: %s", source_id)
        finally:
            with self.lock:
                self.running.discard(source_id)

    def scan(self, source_id: int):
        with self.db.connect() as db:
            row = db.execute("SELECT kind, path FROM source WHERE id=?", (source_id,)).fetchone()
        if row is None:
            return
        started = time.time()
        try:
            entries = list(PROVIDERS[row["kind"]].entries(Path(row["path"])))
        except (OSError, ValueError, UnicodeDecodeError) as exc:
            message = str(exc) if isinstance(exc, ValueError) else "来源无法读取，请检查路径是否存在。"
            log.warning("source %s unreadable: %s", source_id, exc)
            self._set_status(source_id, "error", message, started)
            return
        with self.db.write_lock, self.db.connect() as db:
            self._merge(db, source_id, entries, started)
        log.info("source %s indexed: %d entries in %.2fs", source_id, len(entries), time.time() - started)

    def _merge(self, db, source_id: int, entries: list[Entry], now: float):
        seen = set()
        titles = TitleIndex(db)
        for entry in entries:
            name, year = split_year(entry.title.strip(), entry.meta.year)
            if not name:
                continue
            # 剧集的元数据年份可能是单季年份，不能用来区分两部剧
            identity_year = year or (None if entry.episode else entry.meta.year)
            title_id = self._upsert_title(db, titles, name, year, identity_year, entry, now)
            season, number = episode_numbers(entry.episode)
            db.execute(
                """
                INSERT INTO episode (title_id, source_id, label, season, number, sort_key, address, progress_key)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(source_id, title_id, label, address) DO UPDATE SET
                    season=excluded.season, number=excluded.number, sort_key=excluded.sort_key
                """,
                (title_id, source_id, entry.episode, season, number,
                 f"{season or 0:04d}|{number or 0:06d}|{sort_key(entry.episode)}",
                 entry.address, entry.address),
            )
            seen.add((title_id, entry.episode, entry.address))

        stale = [r[0] for r in db.execute(
            "SELECT id, title_id, label, address FROM episode WHERE source_id=?", (source_id,))
            if tuple(r)[1:] not in seen]
        db.executemany("DELETE FROM episode WHERE id=?", [(i,) for i in stale])
        db.execute("DELETE FROM title WHERE id NOT IN (SELECT DISTINCT title_id FROM episode)")
        sync_favorites(db)
        db.execute(
            """UPDATE title SET kind = CASE WHEN (SELECT COUNT(*) FROM episode e WHERE e.title_id=title.id
                   AND e.label != '') > 0 THEN 'series' ELSE 'movie' END"""
        )
        db.execute(
            "UPDATE source SET status='ready', message='', item_count=?, scanned_at=? WHERE id=?",
            (len(seen), now, source_id),
        )

    @staticmethod
    def _find_title(titles: "TitleIndex", base: str, year: int | None):
        """同名影片按年份区分；任意一方年份未知时视为同一部。"""
        rows = titles.named(base)
        unknown = next((row for row in rows if row["year"] is None), None)
        if year is None:
            return unknown or (rows[0] if rows else None)
        return next((row for row in rows if row["year"] == year), unknown)

    @staticmethod
    def _upsert_title(db, titles: "TitleIndex", name: str, year: int | None, identity_year: int | None,
                      entry: Entry, now: float) -> int:
        base = slug_of(name)
        meta = entry.meta
        row = Indexer._find_title(titles, base, identity_year)
        if row is None:
            slug = f"{base}|{identity_year}" if identity_year else base
            full, initials = pinyin_keys(name)
            cursor = db.execute(
                """INSERT INTO title (slug, name, original_name, year, overview, genres, rating,
                       poster, backdrop, pinyin, initials, added_at, updated_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                (slug, name, meta.original_name, year or meta.year, meta.overview, "/".join(meta.genres),
                 meta.rating, meta.poster, meta.backdrop, full, initials, now, now),
            )
            titles.add({
                "id": cursor.lastrowid, "slug": slug, "original_name": meta.original_name,
                "year": year or meta.year, "overview": meta.overview, "genres": "/".join(meta.genres),
                "rating": meta.rating, "poster": meta.poster, "backdrop": meta.backdrop,
            })
            return cursor.lastrowid
        # 只补空字段，不用空值覆盖已有元数据（多个来源合并同一部剧）
        updates = {
            "original_name": meta.original_name, "year": year or meta.year, "overview": meta.overview,
            "genres": "/".join(meta.genres), "rating": meta.rating, "poster": meta.poster,
            "backdrop": meta.backdrop,
        }
        changes = {k: v for k, v in updates.items() if v and not row[k]}
        if changes:
            assignments = ", ".join(f"{k}=?" for k in changes)
            db.execute(f"UPDATE title SET {assignments}, updated_at=? WHERE id=?",
                       (*changes.values(), now, row["id"]))
            row.update(changes)
        return row["id"]
