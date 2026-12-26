import hashlib
import os
import re
import secrets
import sqlite3
import time
from contextlib import contextmanager
from typing import Any, Dict, List, Optional, Tuple

DB_PATH = os.environ.get("MOMU_DB_PATH", "/root/momu-broker/momu.db")
USERNAME_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{2,31}$")

SESSION_TTL_REMEMBER = 30 * 86400  # 30 days
SESSION_TTL_SHORT = 24 * 3600      # 24 hours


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


def normalize_username(raw: str) -> str:
    return (raw or "").strip().lower()


def validate_username(raw: str) -> str:
    uname = normalize_username(raw)
    if not USERNAME_RE.match(uname):
        raise ValueError("Username must be 3-32 chars (letters, numbers, ., _, -) and start with a letter or number.")
    return uname


def validate_password(raw: str) -> str:
    if not raw or len(raw) < 6:
        raise ValueError("Password must be at least 6 characters long.")
    if len(raw) > 128:
        raise ValueError("Password must be at most 128 characters long.")
    return raw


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


def _table_columns(db: sqlite3.Connection, table: str) -> set:
    return {r["name"] for r in db.execute(f"PRAGMA table_info({table})").fetchall()}


def _new_pair_code() -> str:
    return f"MOMU-{secrets.token_hex(2).upper()}-{secrets.token_hex(2).upper()}"


def init_db() -> None:
    with get_db() as db:
        db.executescript(
            """
            CREATE TABLE IF NOT EXISTS settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS users (
                id TEXT PRIMARY KEY,
                username TEXT NOT NULL UNIQUE COLLATE NOCASE,
                password_hash TEXT NOT NULL,
                role TEXT NOT NULL DEFAULT 'user',
                hf_token TEXT NOT NULL DEFAULT '',
                hf_username TEXT NOT NULL DEFAULT '',
                created_at REAL NOT NULL
            );

            CREATE TABLE IF NOT EXISTS sessions (
                token_hash TEXT PRIMARY KEY,
                user_id TEXT NOT NULL DEFAULT '',
                username TEXT NOT NULL,
                created_at REAL NOT NULL,
                expires_at REAL
            );

            CREATE TABLE IF NOT EXISTS pairing_codes (
                code TEXT PRIMARY KEY,
                user_id TEXT NOT NULL DEFAULT '',
                label TEXT NOT NULL,
                created_at REAL NOT NULL,
                active INTEGER NOT NULL DEFAULT 1
            );

            CREATE TABLE IF NOT EXISTS api_keys (
                id TEXT PRIMARY KEY,
                user_id TEXT NOT NULL DEFAULT '',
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
                user_id TEXT NOT NULL DEFAULT '',
                filename TEXT NOT NULL,
                content_type TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                file_path TEXT NOT NULL,
                created_at REAL NOT NULL
            );

            CREATE TABLE IF NOT EXISTS job_history (
                id TEXT PRIMARY KEY,
                user_id TEXT NOT NULL DEFAULT '',
                job_type TEXT NOT NULL,
                model_id TEXT,
                status TEXT NOT NULL,
                created_at REAL NOT NULL,
                completed_at REAL,
                summary TEXT
            );
            """
        )

        # Safe column migration for existing single-user momu.db installations
        for tbl in ("sessions", "pairing_codes", "api_keys", "media_files", "job_history"):
            cols = _table_columns(db, tbl)
            if "user_id" not in cols:
                db.execute(f"ALTER TABLE {tbl} ADD COLUMN user_id TEXT NOT NULL DEFAULT ''")
        sess_cols = _table_columns(db, "sessions")
        if "expires_at" not in sess_cols:
            db.execute("ALTER TABLE sessions ADD COLUMN expires_at REAL")

        # Indexes for fast per-user lookups
        db.executescript(
            """
            CREATE INDEX IF NOT EXISTS idx_sessions_user ON sessions(user_id);
            CREATE INDEX IF NOT EXISTS idx_pairing_user ON pairing_codes(user_id, active);
            CREATE INDEX IF NOT EXISTS idx_keys_user ON api_keys(user_id);
            CREATE INDEX IF NOT EXISTS idx_media_user ON media_files(user_id);
            CREATE INDEX IF NOT EXISTS idx_jobs_user ON job_history(user_id);
            """
        )

        # Ensure an admin account exists (migrating legacy single-user settings if present)
        admin_row = db.execute("SELECT id, username FROM users WHERE role='admin' ORDER BY created_at ASC LIMIT 1").fetchone()
        if not admin_row:
            legacy_user_row = db.execute("SELECT value FROM settings WHERE key='admin_username'").fetchone()
            legacy_hash_row = db.execute("SELECT value FROM settings WHERE key='admin_password_hash'").fetchone()
            legacy_hf_token_row = db.execute("SELECT value FROM settings WHERE key='hf_token'").fetchone()
            legacy_hf_user_row = db.execute("SELECT value FROM settings WHERE key='hf_username'").fetchone()

            if legacy_user_row and legacy_hash_row and legacy_hash_row["value"]:
                admin_user = normalize_username(legacy_user_row["value"]) or "admin"
                admin_hash = legacy_hash_row["value"]
            else:
                admin_user = normalize_username(os.environ.get("MOMU_ADMIN_USER", "admin")) or "admin"
                admin_pass = os.environ.get("MOMU_ADMIN_PASS", "").strip()
                if not admin_pass:
                    admin_pass = secrets.token_urlsafe(12)
                    pw_file = os.path.join(os.path.dirname(os.path.abspath(DB_PATH)), "initial_admin_password.txt")
                    try:
                        with open(pw_file, "w", encoding="utf-8") as f:
                            f.write(f"username={admin_user}\npassword={admin_pass}\n")
                        os.chmod(pw_file, 0o600)
                    except OSError:
                        pass
                admin_hash = hash_password(admin_pass)

            admin_id = f"usr_{secrets.token_hex(6)}"
            legacy_hf_token = legacy_hf_token_row["value"] if legacy_hf_token_row else ""
            legacy_hf_user = legacy_hf_user_row["value"] if legacy_hf_user_row else ""
            db.execute(
                """
                INSERT INTO users(id, username, password_hash, role, hf_token, hf_username, created_at)
                VALUES (?, ?, ?, 'admin', ?, ?, ?)
                """,
                (admin_id, admin_user, admin_hash, legacy_hf_token, legacy_hf_user, time.time()),
            )
            # Clear legacy global HF token from settings so it lives strictly on the admin user row
            db.execute("DELETE FROM settings WHERE key IN ('hf_token', 'hf_username')")
        else:
            admin_id = admin_row["id"]

        # Backfill any legacy rows lacking user_id to admin so upgrade preserves admin data
        for tbl in ("sessions", "pairing_codes", "api_keys", "media_files", "job_history"):
            db.execute(f"UPDATE {tbl} SET user_id=? WHERE user_id IS NULL OR user_id=''", (admin_id,))

        # Ensure legacy sessions without expires_at get a valid TTL
        db.execute(
            "UPDATE sessions SET expires_at=? WHERE expires_at IS NULL",
            (time.time() + SESSION_TTL_REMEMBER,),
        )

        # Ensure admin has at least one active pairing code
        prow = db.execute(
            "SELECT code FROM pairing_codes WHERE user_id=? AND active=1 LIMIT 1",
            (admin_id,),
        ).fetchone()
        if not prow:
            db.execute(
                "INSERT INTO pairing_codes(code, user_id, label, created_at, active) VALUES (?, ?, ?, ?, 1)",
                (_new_pair_code(), admin_id, "Default Colab Worker", time.time()),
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


# ==================== USERS & AUTH ====================

def get_default_admin() -> Optional[Dict[str, Any]]:
    with get_db() as db:
        row = db.execute(
            "SELECT id, username, role, created_at FROM users WHERE role='admin' ORDER BY created_at ASC LIMIT 1"
        ).fetchone()
        return dict(row) if row else None


def get_user_by_id(user_id: str) -> Optional[Dict[str, Any]]:
    if not user_id:
        return None
    with get_db() as db:
        row = db.execute(
            "SELECT id, username, role, created_at FROM users WHERE id=?",
            (user_id,),
        ).fetchone()
        return dict(row) if row else None


def create_user(username: str, password: str, role: str = "user") -> Dict[str, Any]:
    uname = validate_username(username)
    pw = validate_password(password)
    if role not in ("user", "admin"):
        role = "user"
    user_id = f"usr_{secrets.token_hex(6)}"
    now = time.time()
    with get_db() as db:
        exists = db.execute("SELECT id FROM users WHERE username=?", (uname,)).fetchone()
        if exists:
            raise ValueError("Username is already taken.")
        db.execute(
            """
            INSERT INTO users(id, username, password_hash, role, hf_token, hf_username, created_at)
            VALUES (?, ?, ?, ?, '', '', ?)
            """,
            (user_id, uname, hash_password(pw), role, now),
        )
        code = _new_pair_code()
        db.execute(
            "INSERT INTO pairing_codes(code, user_id, label, created_at, active) VALUES (?, ?, ?, ?, 1)",
            (code, user_id, f"{uname}'s Colab Worker", now),
        )
    return {"id": user_id, "username": uname, "role": role, "created_at": now, "pairing_code": code}


def verify_user_login(username: str, password: str) -> Optional[Dict[str, Any]]:
    uname = normalize_username(username)
    if not uname or not password:
        return None
    with get_db() as db:
        row = db.execute(
            "SELECT id, username, password_hash, role FROM users WHERE username=?",
            (uname,),
        ).fetchone()
        if not row or not verify_password(password, row["password_hash"]):
            return None
        return {"id": row["id"], "username": row["username"], "role": row["role"]}


def get_user_hf(user_id: str) -> Tuple[str, str]:
    if not user_id:
        return "", ""
    with get_db() as db:
        row = db.execute(
            "SELECT hf_token, hf_username FROM users WHERE id=?",
            (user_id,),
        ).fetchone()
        if not row:
            return "", ""
        return row["hf_token"] or "", row["hf_username"] or ""


def set_user_hf(user_id: str, hf_token: str, hf_username: str) -> None:
    with get_db() as db:
        db.execute(
            "UPDATE users SET hf_token=?, hf_username=? WHERE id=?",
            (hf_token, hf_username, user_id),
        )


def list_users_admin() -> List[Dict[str, Any]]:
    """Admin overview metadata ONLY. Never returns password hashes, HF tokens, raw API keys, pairing codes, or media paths."""
    with get_db() as db:
        rows = db.execute(
            """
            SELECT
                u.id,
                u.username,
                u.role,
                u.created_at,
                CASE WHEN u.hf_token != '' THEN 1 ELSE 0 END AS hf_connected,
                (SELECT COUNT(*) FROM api_keys k WHERE k.user_id = u.id AND k.revoked = 0) AS key_count,
                (SELECT COUNT(*) FROM media_files m WHERE m.user_id = u.id) AS media_count,
                (SELECT COUNT(*) FROM job_history j WHERE j.user_id = u.id) AS job_count
            FROM users u
            ORDER BY u.created_at ASC
            """
        ).fetchall()
        return [
            {
                "id": r["id"],
                "username": r["username"],
                "role": r["role"],
                "created_at": r["created_at"],
                "hf_connected": bool(r["hf_connected"]),
                "key_count": int(r["key_count"]),
                "media_count": int(r["media_count"]),
                "job_count": int(r["job_count"]),
            }
            for r in rows
        ]


def delete_user(user_id: str) -> Optional[List[str]]:
    with get_db() as db:
        row = db.execute("SELECT id FROM users WHERE id=?", (user_id,)).fetchone()
        if not row:
            return None
        media_paths = [
            r["file_path"]
            for r in db.execute("SELECT file_path FROM media_files WHERE user_id=?", (user_id,)).fetchall()
        ]
        db.execute("DELETE FROM sessions WHERE user_id=?", (user_id,))
        db.execute("DELETE FROM pairing_codes WHERE user_id=?", (user_id,))
        db.execute("DELETE FROM api_keys WHERE user_id=?", (user_id,))
        db.execute("DELETE FROM media_files WHERE user_id=?", (user_id,))
        db.execute("DELETE FROM job_history WHERE user_id=?", (user_id,))
        db.execute("DELETE FROM users WHERE id=?", (user_id,))
        return media_paths


# ==================== SESSIONS ====================

def create_session(user_id: str, username: str, remember: bool = True) -> str:
    raw = f"momusess_{secrets.token_urlsafe(32)}"
    now = time.time()
    ttl = SESSION_TTL_REMEMBER if remember else SESSION_TTL_SHORT
    with get_db() as db:
        # Opportunistically clean expired sessions
        db.execute("DELETE FROM sessions WHERE expires_at IS NOT NULL AND expires_at < ?", (now,))
        db.execute(
            "INSERT INTO sessions(token_hash, user_id, username, created_at, expires_at) VALUES (?, ?, ?, ?, ?)",
            (hash_token(raw), user_id, username, now, now + ttl),
        )
    return raw


def verify_session(raw: str) -> Optional[Dict[str, Any]]:
    if not raw:
        return None
    now = time.time()
    with get_db() as db:
        row = db.execute(
            """
            SELECT u.id AS user_id, u.username AS username, u.role AS role, s.expires_at AS expires_at
            FROM sessions s
            JOIN users u ON u.id = s.user_id
            WHERE s.token_hash = ?
            """,
            (hash_token(raw),),
        ).fetchone()
        if not row:
            return None
        if row["expires_at"] is not None and row["expires_at"] < now:
            db.execute("DELETE FROM sessions WHERE token_hash=?", (hash_token(raw),))
            return None
        return {"user_id": row["user_id"], "username": row["username"], "role": row["role"]}


def revoke_session(raw: str) -> None:
    if not raw:
        return
    with get_db() as db:
        db.execute("DELETE FROM sessions WHERE token_hash=?", (hash_token(raw),))


# ==================== PER-USER PAIRING CODES ====================

def get_or_create_pairing_code(user_id: str, rotate: bool = False, label: str = "Colab Worker") -> Dict[str, Any]:
    with get_db() as db:
        if rotate:
            db.execute("UPDATE pairing_codes SET active=0 WHERE user_id=? AND active=1", (user_id,))
        else:
            row = db.execute(
                "SELECT code, label, created_at FROM pairing_codes WHERE user_id=? AND active=1 ORDER BY created_at DESC LIMIT 1",
                (user_id,),
            ).fetchone()
            if row:
                return dict(row)
        code = _new_pair_code()
        now = time.time()
        db.execute(
            "INSERT INTO pairing_codes(code, user_id, label, created_at, active) VALUES (?, ?, ?, ?, 1)",
            (code, user_id, label, now),
        )
        return {"code": code, "label": label, "created_at": now}


def get_pairing_code_owner(code: str) -> Optional[str]:
    if not code:
        return None
    with get_db() as db:
        row = db.execute(
            """
            SELECT p.user_id
            FROM pairing_codes p
            JOIN users u ON u.id = p.user_id
            WHERE p.code = ? AND p.active = 1
            """,
            (code.strip(),),
        ).fetchone()
        return row["user_id"] if row else None


def is_valid_pairing_code(code: str) -> bool:
    return get_pairing_code_owner(code) is not None


# ==================== PER-USER API KEYS ====================

def create_api_key(user_id: str, name: str) -> Dict[str, Any]:
    key_id = f"key_{secrets.token_hex(6)}"
    raw_key = f"sk-momu-{secrets.token_urlsafe(28)}"
    prefix = raw_key[:16] + "..." + raw_key[-4:]
    now = time.time()
    clean_name = (name or "").strip() or "MoMu Key"
    with get_db() as db:
        db.execute(
            """
            INSERT INTO api_keys(id, user_id, name, key_prefix, key_hash, created_at, requests_count, revoked)
            VALUES (?, ?, ?, ?, ?, ?, 0, 0)
            """,
            (key_id, user_id, clean_name, prefix, hash_token(raw_key), now),
        )
    return {
        "id": key_id,
        "name": clean_name,
        "key": raw_key,
        "key_prefix": prefix,
        "created_at": now,
        "requests_count": 0,
        "revoked": False,
    }


def list_api_keys(user_id: str) -> List[Dict[str, Any]]:
    with get_db() as db:
        rows = db.execute(
            """
            SELECT id, name, key_prefix, created_at, last_used_at, requests_count, revoked
            FROM api_keys
            WHERE user_id = ?
            ORDER BY created_at DESC
            """,
            (user_id,),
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


def revoke_api_key(user_id: str, key_id: str) -> bool:
    with get_db() as db:
        cur = db.execute("UPDATE api_keys SET revoked=1 WHERE id=? AND user_id=?", (key_id, user_id))
        return cur.rowcount > 0


def delete_api_key(user_id: str, key_id: str) -> bool:
    with get_db() as db:
        cur = db.execute("DELETE FROM api_keys WHERE id=? AND user_id=?", (key_id, user_id))
        return cur.rowcount > 0


def verify_api_key(raw_key: str) -> Optional[Dict[str, Any]]:
    if not raw_key:
        return None
    with get_db() as db:
        row = db.execute(
            """
            SELECT k.id, k.user_id, k.name, k.revoked, u.username, u.role
            FROM api_keys k
            JOIN users u ON u.id = k.user_id
            WHERE k.key_hash = ?
            """,
            (hash_token(raw_key),),
        ).fetchone()
        if not row or row["revoked"]:
            return None
        db.execute(
            "UPDATE api_keys SET last_used_at=?, requests_count=requests_count+1 WHERE id=?",
            (time.time(), row["id"]),
        )
        return {
            "id": row["id"],
            "user_id": row["user_id"],
            "username": row["username"],
            "role": row["role"],
            "name": row["name"],
        }


# ==================== PER-USER MEDIA & JOBS ====================

def save_media_record(
    user_id: str,
    media_id: str,
    filename: str,
    content_type: str,
    size_bytes: int,
    file_path: str,
) -> None:
    with get_db() as db:
        db.execute(
            """
            INSERT INTO media_files(id, user_id, filename, content_type, size_bytes, file_path, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """,
            (media_id, user_id, filename, content_type, size_bytes, file_path, time.time()),
        )


def get_media_record(media_id: str) -> Optional[Dict[str, Any]]:
    with get_db() as db:
        row = db.execute(
            "SELECT id, user_id, filename, content_type, size_bytes, file_path, created_at FROM media_files WHERE id=?",
            (media_id,),
        ).fetchone()
        return dict(row) if row else None


def cleanup_expired_media_records(cutoff_ts: float) -> List[str]:
    with get_db() as db:
        rows = db.execute("SELECT id, file_path FROM media_files WHERE created_at < ?", (cutoff_ts,)).fetchall()
        paths = [r["file_path"] for r in rows]
        if rows:
            db.execute("DELETE FROM media_files WHERE created_at < ?", (cutoff_ts,))
        return paths


def log_job(
    user_id: str,
    job_id: str,
    job_type: str,
    model_id: Optional[str],
    status: str,
    summary: str = "",
) -> None:
    now = time.time()
    completed_at = now if status in ("completed", "error") else None
    with get_db() as db:
        db.execute(
            """
            INSERT INTO job_history(id, user_id, job_type, model_id, status, created_at, completed_at, summary)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                status=excluded.status,
                completed_at=COALESCE(excluded.completed_at, job_history.completed_at),
                summary=CASE WHEN excluded.summary != '' THEN excluded.summary ELSE job_history.summary END
            """,
            (job_id, user_id, job_type, model_id, status, now, completed_at, summary[:240]),
        )
