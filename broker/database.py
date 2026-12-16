import hashlib
import os
import secrets
import sqlite3
import time
from contextlib import contextmanager
from typing import Any, Dict, List, Optional

DB_PATH = os.environ.get("MOMU_DB_PATH", "/root/momu-broker/momu.db")


def _ensure_parent() -> None:
    parent = os.path.dirname(os.path.abspath(DB_PATH))
    if parent:
        os.makedirs(parent, exist_ok=True)


@contextmanager
def get_db():
    _ensure_parent()
    conn = sqlite3.connect(DB_PATH, timeout=30.0)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA journal_mode=WAL;")
    conn.execute("PRAGMA foreign_keys=ON;")
    try:
        yield conn
        conn.commit()
    finally:
        conn.close()


def hash_password(password: str, salt: Optional[str] = None) -> str:
    salt = salt or secrets.token_hex(16)
    dk = hashlib.scrypt(
        password.encode("utf-8"),
        salt=salt.encode("utf-8"),
        n=16384,
        r=8,
        p=1,
        dklen=32,
    )
    return f"scrypt${salt}${dk.hex()}"


def verify_password(password: str, stored: str) -> bool:
    try:
        scheme, salt, expected = stored.split("$", 2)
        if scheme != "scrypt":
            return False
        candidate = hash_password(password, salt).split("$", 2)[2]
        return secrets.compare_digest(candidate, expected)
    except Exception:
        return False


def hash_token(raw: str) -> str:
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()


def init_db() -> None:
    with get_db() as db:
        db.executescript(
            """
            CREATE TABLE IF NOT EXISTS settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS sessions (
                token_hash TEXT PRIMARY KEY,
                username TEXT NOT NULL,
                created_at REAL NOT NULL
            );

            CREATE TABLE IF NOT EXISTS pairing_codes (
                code TEXT PRIMARY KEY,
                label TEXT NOT NULL,
                created_at REAL NOT NULL,
                active INTEGER NOT NULL DEFAULT 1
            );

            CREATE TABLE IF NOT EXISTS api_keys (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                key_prefix TEXT NOT NULL,
                key_hash TEXT NOT NULL UNIQUE,
                created_at REAL NOT NULL,
                last_used_at REAL,
                requests_count INTEGER NOT NULL DEFAULT 0,
                revoked INTEGER NOT NULL DEFAULT 0
            );

            CREATE TABLE IF NOT EXISTS media_files (
                id TEXT PRIMARY KEY,
                filename TEXT NOT NULL,
                content_type TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                file_path TEXT NOT NULL,
                created_at REAL NOT NULL
            );

            CREATE TABLE IF NOT EXISTS job_history (
                id TEXT PRIMARY KEY,
                job_type TEXT NOT NULL,
                model_id TEXT,
                status TEXT NOT NULL,
                created_at REAL NOT NULL,
                completed_at REAL,
                summary TEXT
            );
            """
        )

        # Initialize admin credentials strictly from environment (or random one-time password)
        admin_user = os.environ.get("MOMU_ADMIN_USER", "admin")
        admin_pass = os.environ.get("MOMU_ADMIN_PASS", "").strip()
        row = db.execute("SELECT value FROM settings WHERE key='admin_username'").fetchone()
        if not row:
            if not admin_pass:
                admin_pass = secrets.token_urlsafe(12)
                pw_file = os.path.join(os.path.dirname(os.path.abspath(DB_PATH)), "initial_admin_password.txt")
                try:
                    with open(pw_file, "w", encoding="utf-8") as f:
                        f.write(f"username={admin_user}\npassword={admin_pass}\n")
                    os.chmod(pw_file, 0o600)
                except OSError:
                    pass
            db.execute(
                "INSERT INTO settings(key, value) VALUES ('admin_username', ?)",
                (admin_user,),
            )
            db.execute(
                "INSERT INTO settings(key, value) VALUES ('admin_password_hash', ?)",
                (hash_password(admin_pass),),
            )

        # Ensure at least one default active pairing code exists
        prow = db.execute("SELECT code FROM pairing_codes WHERE active=1 LIMIT 1").fetchone()
        if not prow:
            code = f"MOMU-{secrets.token_hex(2).upper()}-{secrets.token_hex(2).upper()}"
            db.execute(
                "INSERT INTO pairing_codes(code, label, created_at, active) VALUES (?, ?, ?, 1)",
                (code, "Default Colab Worker", time.time()),
            )


def get_setting(key: str, default: Optional[str] = None) -> Optional[str]:
    with get_db() as db:
        row = db.execute("SELECT value FROM settings WHERE key=?", (key,)).fetchone()
        return row["value"] if row else default


def set_setting(key: str, value: str) -> None:
    with get_db() as db:
        db.execute(
            "INSERT INTO settings(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value=excluded.value",
            (key, value),
        )


def verify_admin_login(username: str, password: str) -> bool:
    stored_user = get_setting("admin_username", "admin")
    stored_hash = get_setting("admin_password_hash", "")
    if not stored_hash or username != stored_user:
        return False
    return verify_password(password, stored_hash)


def create_session(username: str) -> str:
    raw = f"momusess_{secrets.token_urlsafe(32)}"
    with get_db() as db:
        db.execute(
            "INSERT INTO sessions(token_hash, username, created_at) VALUES (?, ?, ?)",
            (hash_token(raw), username, time.time()),
        )
    return raw


def verify_session(raw: str) -> Optional[str]:
    if not raw:
        return None
    with get_db() as db:
        row = db.execute(
            "SELECT username FROM sessions WHERE token_hash=?",
            (hash_token(raw),),
        ).fetchone()
        return row["username"] if row else None


def get_or_create_pairing_code(rotate: bool = False, label: str = "Colab Worker") -> Dict[str, Any]:
    with get_db() as db:
        if rotate:
            db.execute("UPDATE pairing_codes SET active=0 WHERE active=1")
        else:
            row = db.execute(
                "SELECT code, label, created_at FROM pairing_codes WHERE active=1 ORDER BY created_at DESC LIMIT 1"
            ).fetchone()
            if row:
                return dict(row)
        code = f"MOMU-{secrets.token_hex(2).upper()}-{secrets.token_hex(2).upper()}"
        now = time.time()
        db.execute(
            "INSERT INTO pairing_codes(code, label, created_at, active) VALUES (?, ?, ?, 1)",
            (code, label, now),
        )
        return {"code": code, "label": label, "created_at": now}


def is_valid_pairing_code(code: str) -> bool:
    if not code:
        return False
    with get_db() as db:
        row = db.execute(
            "SELECT code FROM pairing_codes WHERE code=? AND active=1",
            (code.strip(),),
        ).fetchone()
        return row is not None


def create_api_key(name: str) -> Dict[str, Any]:
    key_id = f"key_{secrets.token_hex(6)}"
    raw_key = f"sk-momu-{secrets.token_urlsafe(28)}"
    prefix = raw_key[:16] + "..." + raw_key[-4:]
    now = time.time()
    with get_db() as db:
        db.execute(
            """
            INSERT INTO api_keys(id, name, key_prefix, key_hash, created_at, requests_count, revoked)
            VALUES (?, ?, ?, ?, ?, 0, 0)
            """,
            (key_id, name.strip() or "MoMu Key", prefix, hash_token(raw_key), now),
        )
    return {
        "id": key_id,
        "name": name.strip() or "MoMu Key",
        "key": raw_key,
        "key_prefix": prefix,
        "created_at": now,
        "requests_count": 0,
        "revoked": False,
    }


def list_api_keys() -> List[Dict[str, Any]]:
    with get_db() as db:
        rows = db.execute(
            "SELECT id, name, key_prefix, created_at, last_used_at, requests_count, revoked FROM api_keys ORDER BY created_at DESC"
        ).fetchall()
        return [
            {
                "id": r["id"],
                "name": r["name"],
                "key_prefix": r["key_prefix"],
                "created_at": r["created_at"],
                "last_used_at": r["last_used_at"],
                "requests_count": r["requests_count"],
                "revoked": bool(r["revoked"]),
            }
            for r in rows
        ]


def revoke_api_key(key_id: str) -> bool:
    with get_db() as db:
        cur = db.execute("UPDATE api_keys SET revoked=1 WHERE id=?", (key_id,))
        return cur.rowcount > 0


def delete_api_key(key_id: str) -> bool:
    with get_db() as db:
        cur = db.execute("DELETE FROM api_keys WHERE id=?", (key_id,))
        return cur.rowcount > 0


def verify_api_key(raw_key: str) -> Optional[Dict[str, Any]]:
    if not raw_key:
        return None
    with get_db() as db:
        row = db.execute(
            "SELECT id, name, revoked FROM api_keys WHERE key_hash=?",
            (hash_token(raw_key),),
        ).fetchone()
        if not row or row["revoked"]:
            return None
        db.execute(
            "UPDATE api_keys SET last_used_at=?, requests_count=requests_count+1 WHERE id=?",
            (time.time(), row["id"]),
        )
        return {"id": row["id"], "name": row["name"]}


def save_media_record(media_id: str, filename: str, content_type: str, size_bytes: int, file_path: str) -> None:
    with get_db() as db:
        db.execute(
            "INSERT INTO media_files(id, filename, content_type, size_bytes, file_path, created_at) VALUES (?, ?, ?, ?, ?, ?)",
            (media_id, filename, content_type, size_bytes, file_path, time.time()),
        )


def get_media_record(media_id: str) -> Optional[Dict[str, Any]]:
    with get_db() as db:
        row = db.execute(
            "SELECT id, filename, content_type, size_bytes, file_path, created_at FROM media_files WHERE id=?",
            (media_id,),
        ).fetchone()
        return dict(row) if row else None
