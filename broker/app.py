import asyncio
import base64
import json
import mimetypes
import os
import secrets
import time
import uuid
from collections import defaultdict
from pathlib import Path
from typing import Any, Dict, List, Optional

import httpx
from fastapi import (
    Depends,
    FastAPI,
    File,
    Header,
    HTTPException,
    Query,
    Request,
    UploadFile,
    WebSocket,
    WebSocketDisconnect,
)
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, HTMLResponse, PlainTextResponse, Response
from pydantic import BaseModel

import database as db
from models_catalog import CURATED_MODELS, evaluate_gpu_fit, search_huggingface_models

PUBLIC_BASE_URL = os.environ.get("MOMU_PUBLIC_URL", "https://mk.momumo.shop").rstrip("/")
AUTH_ENABLED = os.environ.get("MOMU_AUTH_ENABLED", "true").strip().lower() not in ("0", "false", "no")
ALLOW_SIGNUP = os.environ.get("MOMU_ALLOW_SIGNUP", "true").strip().lower() not in ("0", "false", "no")
MEDIA_DIR = Path(os.environ.get("MOMU_MEDIA_DIR", "/root/momu-broker/media"))
COLAB_DIR = Path(os.environ.get("MOMU_COLAB_DIR", "/root/momu-broker/colab"))
STATIC_DIR = Path(os.environ.get("MOMU_STATIC_DIR", "/root/momu-broker/static"))
DIST_DIR = Path(os.environ.get("MOMU_DIST_DIR", "/root/momu-broker/dist"))
MEDIA_DIR.mkdir(parents=True, exist_ok=True)

APP_VERSION = "1.2.0"

app = FastAPI(title="MoMu Colab AI Broker", version=APP_VERSION)
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)


# ==================== SIMPLE IN-MEMORY RATE LIMITER ====================

_rate_buckets: Dict[str, List[float]] = defaultdict(list)


def _check_rate_limit(bucket: str, limit: int, window_sec: float) -> None:
    now = time.time()
    cutoff = now - window_sec
    hits = [t for t in _rate_buckets[bucket] if t > cutoff]
    if len(hits) >= limit:
        raise HTTPException(status_code=429, detail="Too many requests. Please wait a moment and try again.")
    hits.append(now)
    _rate_buckets[bucket] = hits


def _client_ip(request: Request) -> str:
    fwd = request.headers.get("x-forwarded-for", "")
    if fwd:
        return fwd.split(",")[0].strip()
    return request.client.host if request.client else "unknown"


# ==================== PER-USER WORKER STATE ====================

class WorkerConnection:
    def __init__(self, worker_id: str, user_id: str, ws: WebSocket, pair_code: str):
        self.worker_id = worker_id
        self.user_id = user_id
        self.ws = ws
        self.pair_code = pair_code
        self.connected_at = time.time()
        self.last_seen = time.time()
        self.telemetry: Dict[str, Any] = {
            "gpu_name": "Detecting...",
            "gpu_available": False,
            "vram_total_mb": 0,
            "vram_used_mb": 0,
            "vram_free_mb": 0,
            "ram_total_gb": 0.0,
            "ram_used_gb": 0.0,
            "disk_free_gb": 0.0,
            "model_id": None,
            "model_category": None,
            "model_task": None,
            "model_status": "idle",  # idle | downloading | loading | ready | error
            "model_error": None,
            "use_4bit": True,
            "progress": {
                "percent": 0.0,
                "downloaded_gb": 0.0,
                "total_gb": 0.0,
                "speed_mbps": 0.0,
                "eta_seconds": -1,
                "phase": "idle",
                "message": "Ready for model selection",
            },
        }
        self.ready_event_id: int = 0
        self.ready_model_id: Optional[str] = None
        self.ready_at: float = 0.0
        self.pending_jobs: Dict[str, asyncio.Future] = {}


class BrokerState:
    def __init__(self):
        self.workers: Dict[str, WorkerConnection] = {}
        self.active_worker_by_user: Dict[str, str] = {}
        self.ready_seq_by_user: Dict[str, int] = defaultdict(int)

    def add_worker(self, conn: WorkerConnection) -> None:
        self.workers[conn.worker_id] = conn
        self.active_worker_by_user[conn.user_id] = conn.worker_id

    def remove_worker(self, conn: WorkerConnection) -> None:
        self.workers.pop(conn.worker_id, None)
        if self.active_worker_by_user.get(conn.user_id) == conn.worker_id:
            remaining = self.get_workers_for_user(conn.user_id)
            if remaining:
                best = max(remaining, key=lambda x: x.last_seen)
                self.active_worker_by_user[conn.user_id] = best.worker_id
            else:
                self.active_worker_by_user.pop(conn.user_id, None)

    def get_workers_for_user(self, user_id: str) -> List[WorkerConnection]:
        if not user_id:
            return []
        return [w for w in self.workers.values() if w.user_id == user_id]

    def get_active_worker(self, user_id: str) -> Optional[WorkerConnection]:
        if not user_id:
            return None
        wid = self.active_worker_by_user.get(user_id)
        if wid and wid in self.workers and self.workers[wid].user_id == user_id:
            return self.workers[wid]
        user_workers = self.get_workers_for_user(user_id)
        if user_workers:
            w = max(user_workers, key=lambda x: x.last_seen)
            self.active_worker_by_user[user_id] = w.worker_id
            return w
        return None

    async def disconnect_user_workers(self, user_id: str, reason: str = "Session or pairing code revoked") -> None:
        for w in list(self.get_workers_for_user(user_id)):
            try:
                await w.ws.close(code=4002, reason=reason)
            except Exception:
                pass
            self.remove_worker(w)

    def get_gpu_vram_gb(self, user_id: str) -> tuple[float, bool, Optional[float]]:
        w = self.get_active_worker(user_id)
        if w and w.telemetry.get("vram_total_mb", 0) > 0:
            vram_gb = float(w.telemetry["vram_total_mb"]) / 1024.0
            disk_gb = float(w.telemetry.get("disk_free_gb", 0.0) or 0.0)
            return vram_gb, False, (disk_gb if disk_gb > 0 else None)
        # Default preview to free Colab T4 (15.0 GB) when this user's worker is offline
        return 15.0, True, None

    async def send_command(self, worker: WorkerConnection, payload: Dict[str, Any]) -> None:
        await worker.ws.send_text(json.dumps(payload))

    async def dispatch_job(
        self,
        worker: WorkerConnection,
        job_type: str,
        params: Dict[str, Any],
        timeout_sec: float = 600.0,
    ) -> Dict[str, Any]:
        job_id = f"job_{uuid.uuid4().hex[:12]}"
        loop = asyncio.get_running_loop()
        fut: asyncio.Future = loop.create_future()
        worker.pending_jobs[job_id] = fut
        model_id = worker.telemetry.get("model_id")
        db.log_job(worker.user_id, job_id, job_type, model_id, "running")
        try:
            await self.send_command(
                worker,
                {"type": "run_job", "job_id": job_id, "job_type": job_type, "params": params},
            )
            res = await asyncio.wait_for(fut, timeout=timeout_sec)
            db.log_job(
                worker.user_id,
                job_id,
                job_type,
                model_id,
                "completed" if res.get("ok") else "error",
                summary=str(res.get("error") or "")[:200],
            )
            return res
        except asyncio.TimeoutError:
            db.log_job(worker.user_id, job_id, job_type, model_id, "error", summary="Timed out")
            raise HTTPException(status_code=504, detail="Colab worker timed out waiting for job result")
        except Exception as exc:
            db.log_job(worker.user_id, job_id, job_type, model_id, "error", summary=str(exc)[:200])
            raise
        finally:
            worker.pending_jobs.pop(job_id, None)


state = BrokerState()


@app.on_event("startup")
async def on_startup():
    db.init_db()
    asyncio.create_task(_cleanup_old_media_loop())


async def _cleanup_old_media_loop():
    while True:
        try:
            cutoff = time.time() - 86400  # 24 hours
            for path_str in db.cleanup_expired_media_records(cutoff):
                try:
                    Path(path_str).unlink(missing_ok=True)
                except OSError:
                    pass
            for p in MEDIA_DIR.glob("*"):
                if p.is_file() and p.stat().st_mtime < cutoff:
                    p.unlink(missing_ok=True)
        except Exception:
            pass
        await asyncio.sleep(1800)


# ==================== AUTH HELPERS ====================

def _extract_bearer(authorization: Optional[str]) -> str:
    if not authorization:
        return ""
    if authorization.lower().startswith("bearer "):
        return authorization[7:].strip()
    return authorization.strip()


def require_session(authorization: Optional[str] = Header(default=None)) -> Dict[str, Any]:
    token = _extract_bearer(authorization)
    sess = db.verify_session(token)
    if sess:
        return sess
    if not AUTH_ENABLED:
        adm = db.get_default_admin()
        if adm:
            return {"user_id": adm["id"], "username": adm["username"], "role": adm["role"]}
    raise HTTPException(status_code=401, detail="Invalid or expired MoMu session token")


def require_admin(user: Dict[str, Any] = Depends(require_session)) -> Dict[str, Any]:
    if user.get("role") != "admin":
        raise HTTPException(status_code=403, detail="Admin access required")
    return user


def require_principal_or_pair(
    authorization: Optional[str] = Header(default=None),
    x_pair_code: Optional[str] = Header(default=None),
    code: Optional[str] = Query(default=None),
) -> Dict[str, Any]:
    token = _extract_bearer(authorization)
    if token:
        sess = db.verify_session(token)
        if sess:
            return {"user_id": sess["user_id"], "username": sess["username"], "source": "session"}
        kinfo = db.verify_api_key(token)
        if kinfo:
            return {"user_id": kinfo["user_id"], "username": kinfo["username"], "source": "api_key"}
    pair = (x_pair_code or code or "").strip()
    if pair:
        owner_id = db.get_pairing_code_owner(pair)
        if owner_id:
            return {"user_id": owner_id, "username": "", "source": "worker"}
    raise HTTPException(status_code=401, detail="Unauthorized")


def require_openai_key(authorization: Optional[str] = Header(default=None)) -> Dict[str, Any]:
    raw = _extract_bearer(authorization)
    info = db.verify_api_key(raw)
    if info:
        return info
    # Also allow logged-in user session to test their own /v1 endpoints
    sess = db.verify_session(raw)
    if sess:
        return {
            "id": "session",
            "user_id": sess["user_id"],
            "username": sess["username"],
            "role": sess["role"],
            "name": sess["username"],
        }
    raise HTTPException(status_code=401, detail="Invalid API key. Generate a key inside the MoMu app.")


# ==================== PYDANTIC SCHEMAS ====================

class LoginRequest(BaseModel):
    username: str
    password: str
    remember: bool = True


class RegisterRequest(BaseModel):
    username: str
    password: str
    remember: bool = True


class HfVerifyRequest(BaseModel):
    hf_token: str
    save_on_broker: bool = True


class LoadModelRequest(BaseModel):
    repo_id: str
    category: str = "text"
    task: str = "chat"
    use_4bit: bool = True
    hf_token: Optional[str] = None


class CreateKeyRequest(BaseModel):
    name: str = "My App Key"


class InferRequest(BaseModel):
    task: Optional[str] = None
    prompt: str = ""
    messages: Optional[List[Dict[str, Any]]] = None
    media_id: Optional[str] = None
    media_type: Optional[str] = None
    max_tokens: int = 512
    temperature: float = 0.7
    steps: int = 20
    width: int = 512
    height: int = 512
    duration_sec: int = 6


# ==================== HEALTH, APK & WEB PAGES ====================

@app.get("/api/health")
async def health():
    # Intentionally does NOT leak any user's GPU/model status
    return {
        "ok": True,
        "service": "momu-broker",
        "version": APP_VERSION,
        "auth_enabled": AUTH_ENABLED,
        "allow_signup": ALLOW_SIGNUP,
        "multi_user": True,
    }


@app.get("/", response_class=HTMLResponse)
async def root_page():
    index_file = STATIC_DIR / "index.html"
    if index_file.exists():
        return HTMLResponse(
            content=index_file.read_text(encoding="utf-8"),
            headers={"Cache-Control": "no-cache"},
        )
    return f"""<!doctype html>
<html>
<head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>MoMu AI Broker</title>
<style>
body{{margin:0;background:#0b0f14;color:#e6edf3;font-family:system-ui,-apple-system,sans-serif;display:flex;align-items:center;justify-content:center;min-height:100vh;padding:20px}}
.card{{max-width:520px;width:100%;background:#131a23;border:1px solid #243244;border-radius:16px;padding:24px}}
h1{{margin:0 0 6px;font-size:24px;color:#38bdf8}}
.sub{{color:#8b9bb0;font-size:14px;margin-bottom:18px}}
.btn{{display:inline-block;margin-top:16px;background:#22c55e;color:#052e16;font-weight:700;text-decoration:none;padding:12px 16px;border-radius:10px}}
</style>
</head>
<body>
<div class="card">
  <h1>MoMu Broker v{APP_VERSION}</h1>
  <div class="sub">Multi-user Colab GPU AI Broker &amp; OpenAI Gateway (<code>{PUBLIC_BASE_URL}/v1</code>)</div>
  <a class="btn" href="/colab">Open Colab GPU Launcher</a>
  <a class="btn" href="/apk" style="background:#38bdf8;color:#082f49;margin-left:8px">Download MoMu APK</a>
</div>
</body></html>"""


def _read_latest_release() -> Dict[str, Any]:
    meta_file = DIST_DIR / "latest.json"
    if meta_file.exists():
        try:
            data = json.loads(meta_file.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                return data
        except Exception:
            pass
    return {
        "version_code": 4,
        "version_name": APP_VERSION,
        "changelog": "Multi-user accounts with strict user isolation, self-signup, auto-remember login, and mk.momumo.shop default URL!",
        "apk_url": f"{PUBLIC_BASE_URL}/apk",
        "filename": f"MoMu-v{APP_VERSION}.apk",
    }


@app.get("/api/app/version")
async def get_app_version():
    meta = _read_latest_release()
    return {
        "ok": True,
        "version_code": int(meta.get("version_code", 4)),
        "version_name": str(meta.get("version_name", APP_VERSION)),
        "changelog": str(meta.get("changelog", "")),
        "apk_url": str(meta.get("apk_url") or f"{PUBLIC_BASE_URL}/apk"),
        "filename": str(meta.get("filename", f"MoMu-v{APP_VERSION}.apk")),
    }


@app.api_route("/apk", methods=["GET", "HEAD"])
async def download_apk():
    meta = _read_latest_release()
    fname = meta.get("filename", f"MoMu-v{APP_VERSION}.apk")
    candidates = [
        DIST_DIR / fname,
        DIST_DIR / f"MoMu-v{APP_VERSION}.apk",
        DIST_DIR / "MoMu-release.apk",
        DIST_DIR / "MoMu-v1.1.1.apk",
    ]
    apk_path = next((p for p in candidates if p.exists()), None)
    if not apk_path:
        raise HTTPException(status_code=404, detail="APK not uploaded on broker yet")
    return FileResponse(
        str(apk_path),
        media_type="application/vnd.android.package-archive",
        filename=apk_path.name,
    )


@app.get("/colab", response_class=HTMLResponse)
async def colab_launcher_page(code: Optional[str] = Query(default=None)):
    pair_code = code.strip() if (code and db.is_valid_pairing_code(code)) else ""
    if not pair_code:
        cmd_preview = f"!curl -fsSL {PUBLIC_BASE_URL}/worker/momu_worker.py -o momu_worker.py && python3 momu_worker.py --broker {PUBLIC_BASE_URL} --code YOUR_PAIR_CODE"
        nb_href = "/colab/notebook.ipynb"
        code_note = "Paste your personal Pairing Code from the MoMu App."
    else:
        cmd_preview = f"!curl -fsSL {PUBLIC_BASE_URL}/worker/momu_worker.py -o momu_worker.py && python3 momu_worker.py --broker {PUBLIC_BASE_URL} --code {pair_code}"
        nb_href = f"/colab/notebook.ipynb?code={pair_code}"
        code_note = f"Pairing Code Ready: {pair_code}"

    return f"""<!doctype html>
<html>
<head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Start Colab GPU - MoMu</title>
<style>
*{{box-sizing:border-box}}
body{{margin:0;background:#0a0e14;color:#eef2f7;font-family:system-ui,-apple-system,sans-serif;padding:18px}}
.wrap{{max-width:560px;margin:0 auto}}
.card{{background:#121923;border:1px solid #253447;border-radius:16px;padding:20px;margin-bottom:14px}}
h1{{margin:0 0 6px;font-size:22px;color:#22c55e}}
p{{color:#9fb0c5;font-size:14px;line-height:1.5;margin:6px 0 12px}}
.badge{{display:inline-block;background:#052e16;color:#4ade80;border:1px solid #166534;padding:6px 12px;border-radius:999px;font-size:13px;font-weight:700;margin-bottom:12px}}
pre{{background:#070b10;border:1px solid #1f2d3d;padding:12px;border-radius:10px;overflow-x:auto;font-size:12px;color:#7dd3fc;white-space:pre-wrap;word-break:break-all}}
.btn{{display:block;width:100%;text-align:center;border:none;border-radius:12px;padding:14px;font-size:15px;font-weight:700;cursor:pointer;text-decoration:none;margin-top:10px}}
.btn-primary{{background:#22c55e;color:#052e16}}
.btn-secondary{{background:#1e293b;color:#e2e8f0;border:1px solid #334155}}
.btn-colab{{background:#f59e0b;color:#1c1917}}
.step{{display:flex;gap:10px;margin:10px 0;font-size:14px;color:#cbd5e1}}
.num{{min-width:24px;height:24px;border-radius:50%;background:#1e3a5f;color:#38bdf8;display:flex;align-items:center;justify-content:center;font-weight:700;font-size:12px}}
</style>
</head>
<body>
<div class="wrap">
  <div class="card">
    <h1>MoMu Colab GPU Launcher</h1>
    <div class="badge">{code_note}</div>
    <p>Google Colab needs 1 manual Run tap for free T4 GPU. Your pairing code connects strictly to your private MoMu account:</p>

    <div class="step"><div class="num">1</div><div>Tap <b>Copy 1-Line GPU Command</b> below.</div></div>
    <div class="step"><div class="num">2</div><div>Tap <b>Open Google Colab</b>, set <b>Runtime &rarr; Change runtime type &rarr; T4 GPU</b> (first time only), paste &amp; press <b>Play</b>!</div></div>

    <pre id="cmd">{cmd_preview}</pre>
    <button class="btn btn-primary" onclick="copyCmd()">1. Copy 1-Line GPU Command</button>
    <a class="btn btn-colab" href="https://colab.research.google.com/github/ureniam/momu/blob/main/colab/momu_worker.ipynb" target="_blank" rel="noopener">2. Open Pre-Set T4 Notebook in Colab</a>
    <a class="btn btn-secondary" href="{nb_href}" download="momu_worker.ipynb">Or Download Pre-Filled Notebook (.ipynb)</a>
  </div>
</div>
<script>
function copyCmd() {{
  const text = document.getElementById('cmd').innerText;
  navigator.clipboard.writeText(text).then(() => {{
    const b = document.querySelector('.btn-primary');
    b.innerText = 'Copied! Now tap Open Google Colab';
    setTimeout(() => b.innerText = '1. Copy 1-Line GPU Command', 3500);
  }});
}}
</script>
</body></html>"""


@app.get("/worker/momu_worker.py")
async def serve_worker_script():
    worker_file = COLAB_DIR / "momu_worker.py"
    if not worker_file.exists():
        raise HTTPException(status_code=404, detail="Worker script not deployed yet")
    return PlainTextResponse(worker_file.read_text(encoding="utf-8"), media_type="text/x-python")


@app.get("/colab/notebook.ipynb")
async def serve_prefilled_notebook(code: Optional[str] = Query(default=None)):
    nb_file = COLAB_DIR / "momu_worker.ipynb"
    if not nb_file.exists():
        raise HTTPException(status_code=404, detail="Colab notebook not deployed yet")
    raw = nb_file.read_text(encoding="utf-8")
    raw = raw.replace("https://momu.duckdns.org", PUBLIC_BASE_URL)
    raw = raw.replace("https://mk.momumo.shop", PUBLIC_BASE_URL)
    if code and db.is_valid_pairing_code(code):
        raw = raw.replace("PASTE_PAIR_CODE_FROM_MOMU_APP", code.strip())
    return Response(
        content=raw,
        media_type="application/x-ipynb+json",
        headers={"Content-Disposition": 'attachment; filename="momu_worker.ipynb"'},
    )


# ==================== AUTH & ACCOUNT CONNECTIONS ====================

@app.post("/api/auth/register")
async def register(body: RegisterRequest, request: Request):
    if not ALLOW_SIGNUP:
        raise HTTPException(status_code=403, detail="New account registration is disabled on this server")
    _check_rate_limit(f"reg:{_client_ip(request)}", limit=10, window_sec=3600)
    try:
        user = db.create_user(body.username, body.password, role="user")
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))

    token = db.create_session(user["id"], user["username"], remember=body.remember)
    return {
        "ok": True,
        "token": token,
        "user_id": user["id"],
        "username": user["username"],
        "role": user["role"],
        "broker_url": PUBLIC_BASE_URL,
        "pairing_code": user["pairing_code"],
    }


@app.post("/api/auth/login")
async def login(body: LoginRequest, request: Request):
    _check_rate_limit(f"login:{_client_ip(request)}", limit=30, window_sec=300)
    user = db.verify_user_login(body.username, body.password)
    if not user:
        raise HTTPException(status_code=401, detail="Invalid username or password")
    token = db.create_session(user["id"], user["username"], remember=body.remember)
    pair = db.get_or_create_pairing_code(user["id"], rotate=False)
    return {
        "ok": True,
        "token": token,
        "user_id": user["id"],
        "username": user["username"],
        "role": user["role"],
        "broker_url": PUBLIC_BASE_URL,
        "pairing_code": pair["code"],
    }


@app.post("/api/auth/logout")
async def logout(authorization: Optional[str] = Header(default=None)):
    token = _extract_bearer(authorization)
    if token:
        db.revoke_session(token)
    return {"ok": True}


@app.get("/api/auth/me")
async def auth_me(user: Dict[str, Any] = Depends(require_session)):
    pair = db.get_or_create_pairing_code(user["user_id"], rotate=False)
    hf_token, hf_user = db.get_user_hf(user["user_id"])
    return {
        "ok": True,
        "user_id": user["user_id"],
        "username": user["username"],
        "role": user["role"],
        "broker_url": PUBLIC_BASE_URL,
        "pairing_code": pair["code"],
        "hf_connected": bool(hf_token),
        "hf_username": hf_user,
    }


@app.post("/api/hf/verify")
async def verify_hf(body: HfVerifyRequest, user: Dict[str, Any] = Depends(require_session)):
    token = body.hf_token.strip()
    if not token:
        raise HTTPException(status_code=400, detail="HuggingFace token cannot be empty")
    async with httpx.AsyncClient(timeout=15.0) as client:
        r = await client.get(
            "https://huggingface.co/api/whoami-v2",
            headers={"Authorization": f"Bearer {token}"},
        )
    if r.status_code != 200:
        raise HTTPException(status_code=400, detail="Invalid HuggingFace token (HuggingFace rejected it)")
    info = r.json()
    hf_name = info.get("name") or info.get("fullname") or "hf-user"
    if body.save_on_broker:
        db.set_user_hf(user["user_id"], token, hf_name)
    return {
        "ok": True,
        "username": hf_name,
        "fullname": info.get("fullname") or hf_name,
        "avatar_url": info.get("avatarUrl"),
        "plan": info.get("type", "user"),
    }


@app.delete("/api/hf/disconnect")
async def disconnect_hf(user: Dict[str, Any] = Depends(require_session)):
    db.set_user_hf(user["user_id"], "", "")
    return {"ok": True}


@app.get("/api/colab/pairing")
async def get_pairing(user: Dict[str, Any] = Depends(require_session)):
    pair = db.get_or_create_pairing_code(user["user_id"], rotate=False)
    code = pair["code"]
    return {
        "ok": True,
        "code": code,
        "broker_url": PUBLIC_BASE_URL,
        "launcher_url": f"{PUBLIC_BASE_URL}/colab?code={code}",
        "notebook_download_url": f"{PUBLIC_BASE_URL}/colab/notebook.ipynb?code={code}",
        "colab_create_url": "https://colab.research.google.com/github/ureniam/momu/blob/main/colab/momu_worker.ipynb",
        "one_liner": f"!curl -fsSL {PUBLIC_BASE_URL}/worker/momu_worker.py -o momu_worker.py && python3 momu_worker.py --broker {PUBLIC_BASE_URL} --code {code}",
    }


@app.post("/api/colab/pairing/rotate")
async def rotate_pairing(user: Dict[str, Any] = Depends(require_session)):
    pair = db.get_or_create_pairing_code(user["user_id"], rotate=True)
    # Disconnect only THIS user's workers connected with the revoked code
    await state.disconnect_user_workers(user["user_id"], reason="Pairing code rotated")
    code = pair["code"]
    return {
        "ok": True,
        "code": code,
        "launcher_url": f"{PUBLIC_BASE_URL}/colab?code={code}",
        "one_liner": f"!curl -fsSL {PUBLIC_BASE_URL}/worker/momu_worker.py -o momu_worker.py && python3 momu_worker.py --broker {PUBLIC_BASE_URL} --code {code}",
    }


# ==================== ADMIN MANAGEMENT (METADATA ONLY) ====================

@app.get("/api/admin/users")
async def admin_list_users(admin: Dict[str, Any] = Depends(require_admin)):
    users = db.list_users_admin()
    for u in users:
        w = state.get_active_worker(u["id"])
        u["worker_online"] = w is not None
        u["gpu_name"] = w.telemetry.get("gpu_name") if w else None
        u["model_status"] = w.telemetry.get("model_status") if w else "offline"
    return {"ok": True, "users": users}


@app.delete("/api/admin/users/{target_user_id}")
async def admin_delete_user(target_user_id: str, admin: Dict[str, Any] = Depends(require_admin)):
    if target_user_id == admin["user_id"]:
        raise HTTPException(status_code=400, detail="Admin cannot delete their own account")
    await state.disconnect_user_workers(target_user_id, reason="Account deleted")
    paths = db.delete_user(target_user_id)
    if paths is None:
        raise HTTPException(status_code=404, detail="User not found")
    for p in paths:
        try:
            Path(p).unlink(missing_ok=True)
        except OSError:
            pass
    return {"ok": True}


# ==================== LIVE STATUS & WORKER WEBSOCKET ====================

@app.get("/api/status")
async def get_status(user: Dict[str, Any] = Depends(require_session)):
    uid = user["user_id"]
    w = state.get_active_worker(uid)
    hf_token, hf_user = db.get_user_hf(uid)
    if not w:
        return {
            "worker_online": False,
            "workers_count": 0,
            "gpu_name": "Offline (Preview: T4 15 GB)",
            "gpu_available": False,
            "vram_total_mb": 0,
            "vram_used_mb": 0,
            "vram_free_mb": 0,
            "vram_total_gb": 15.0,
            "preview_gpu": True,
            "ram_total_gb": 0.0,
            "ram_used_gb": 0.0,
            "disk_free_gb": 0.0,
            "model_id": None,
            "model_category": None,
            "model_task": None,
            "model_status": "offline",
            "model_error": None,
            "progress": {
                "percent": 0.0,
                "downloaded_gb": 0.0,
                "total_gb": 0.0,
                "speed_mbps": 0.0,
                "eta_seconds": -1,
                "phase": "offline",
                "message": "Tap Start Colab GPU to connect",
            },
            "ready_event_id": state.ready_seq_by_user.get(uid, 0),
            "ready_model_id": None,
            "hf_connected": bool(hf_token),
            "hf_username": hf_user,
            "username": user["username"],
            "role": user["role"],
        }

    t = w.telemetry
    vram_total_mb = int(t.get("vram_total_mb", 0) or 0)
    return {
        "worker_online": True,
        "worker_id": w.worker_id,
        "workers_count": len(state.get_workers_for_user(uid)),
        "connected_seconds": int(time.time() - w.connected_at),
        "last_seen_ago": round(time.time() - w.last_seen, 1),
        "gpu_name": t.get("gpu_name", "Unknown GPU"),
        "gpu_available": bool(t.get("gpu_available", False)),
        "vram_total_mb": vram_total_mb,
        "vram_used_mb": int(t.get("vram_used_mb", 0) or 0),
        "vram_free_mb": int(t.get("vram_free_mb", 0) or 0),
        "vram_total_gb": round(vram_total_mb / 1024.0, 2) if vram_total_mb > 0 else 0.0,
        "preview_gpu": False,
        "ram_total_gb": float(t.get("ram_total_gb", 0.0) or 0.0),
        "ram_used_gb": float(t.get("ram_used_gb", 0.0) or 0.0),
        "disk_free_gb": float(t.get("disk_free_gb", 0.0) or 0.0),
        "model_id": t.get("model_id"),
        "model_category": t.get("model_category"),
        "model_task": t.get("model_task"),
        "model_status": t.get("model_status", "idle"),
        "model_error": t.get("model_error"),
        "use_4bit": bool(t.get("use_4bit", True)),
        "progress": t.get("progress") or {},
        "ready_event_id": w.ready_event_id,
        "ready_model_id": w.ready_model_id,
        "hf_connected": bool(hf_token),
        "hf_username": hf_user,
        "username": user["username"],
        "role": user["role"],
    }


@app.websocket("/ws/worker")
async def worker_ws(ws: WebSocket, code: str = Query(default="")):
    owner_user_id = db.get_pairing_code_owner(code)
    if not owner_user_id:
        await ws.close(code=4001, reason="Invalid pairing code")
        return

    await ws.accept()
    worker_id = f"colab_{secrets.token_hex(4)}"
    conn = WorkerConnection(worker_id=worker_id, user_id=owner_user_id, ws=ws, pair_code=code.strip())
    state.add_worker(conn)

    try:
        await ws.send_text(
            json.dumps(
                {
                    "type": "welcome",
                    "worker_id": worker_id,
                    "broker_url": PUBLIC_BASE_URL,
                }
            )
        )
        while True:
            raw = await ws.receive_text()
            msg = json.loads(raw)
            conn.last_seen = time.time()
            mtype = msg.get("type")

            if mtype == "telemetry":
                prev_status = conn.telemetry.get("model_status")
                prev_model = conn.telemetry.get("model_id")
                data = msg.get("data") or {}
                conn.telemetry.update(data)
                new_status = conn.telemetry.get("model_status")
                new_model = conn.telemetry.get("model_id")

                # Ready notification sequence strictly per user
                if new_status == "ready" and new_model and (prev_status != "ready" or prev_model != new_model):
                    state.ready_seq_by_user[owner_user_id] += 1
                    conn.ready_event_id = state.ready_seq_by_user[owner_user_id]
                    conn.ready_model_id = new_model
                    conn.ready_at = time.time()

            elif mtype == "job_result":
                job_id = msg.get("job_id")
                fut = conn.pending_jobs.get(job_id)
                if fut and not fut.done():
                    fut.set_result(msg)

            elif mtype == "ping":
                await ws.send_text(json.dumps({"type": "pong", "ts": time.time()}))

    except WebSocketDisconnect:
        pass
    except Exception:
        pass
    finally:
        for fut in conn.pending_jobs.values():
            if not fut.done():
                fut.set_exception(HTTPException(status_code=503, detail="Colab worker disconnected during job"))
        state.remove_worker(conn)


# ==================== HUGGINGFACE MODEL CATALOG & GPU FIT ====================

@app.get("/api/models/catalog")
async def models_catalog(
    category: str = Query(default="all"),
    uncensored_only: bool = Query(default=False),
    use_4bit: bool = Query(default=True),
    user: Dict[str, Any] = Depends(require_session),
):
    uid = user["user_id"]
    gpu_vram_gb, is_preview, disk_free_gb = state.get_gpu_vram_gb(uid)
    w = state.get_active_worker(uid)
    gpu_name = w.telemetry.get("gpu_name", "Tesla T4 (Preview)") if w else "Tesla T4 (Preview - 15 GB)"

    items = []
    for m in CURATED_MODELS:
        if category != "all" and m["category"] != category:
            continue
        if uncensored_only and not m.get("uncensored", False):
            continue
        items.append(evaluate_gpu_fit(m, gpu_vram_gb=gpu_vram_gb, disk_free_gb=disk_free_gb, use_4bit=use_4bit))

    return {
        "ok": True,
        "gpu_name": gpu_name,
        "gpu_vram_gb": round(gpu_vram_gb, 1),
        "preview_gpu": is_preview,
        "use_4bit": use_4bit,
        "models": items,
    }


@app.get("/api/models/search")
async def models_search(
    q: str = Query(..., min_length=1),
    category: str = Query(default="all"),
    use_4bit: bool = Query(default=True),
    user: Dict[str, Any] = Depends(require_session),
):
    uid = user["user_id"]
    hf_token, _ = db.get_user_hf(uid)
    gpu_vram_gb, is_preview, disk_free_gb = state.get_gpu_vram_gb(uid)
    w = state.get_active_worker(uid)
    gpu_name = w.telemetry.get("gpu_name", "Tesla T4 (Preview)") if w else "Tesla T4 (Preview - 15 GB)"

    raw_models = await search_huggingface_models(
        query=q,
        category=None if category == "all" else category,
        hf_token=hf_token or None,
        limit=20,
    )
    evaluated = [
        evaluate_gpu_fit(m, gpu_vram_gb=gpu_vram_gb, disk_free_gb=disk_free_gb, use_4bit=use_4bit)
        for m in raw_models
    ]
    return {
        "ok": True,
        "query": q,
        "gpu_name": gpu_name,
        "gpu_vram_gb": round(gpu_vram_gb, 1),
        "preview_gpu": is_preview,
        "use_4bit": use_4bit,
        "models": evaluated,
    }


@app.post("/api/models/load")
async def load_model(body: LoadModelRequest, user: Dict[str, Any] = Depends(require_session)):
    uid = user["user_id"]
    w = state.get_active_worker(uid)
    if not w:
        raise HTTPException(
            status_code=503,
            detail="No Colab GPU worker connected to your account. Tap 'Start Colab GPU' first.",
        )
    user_hf, _ = db.get_user_hf(uid)
    hf_token = (body.hf_token or "").strip() or user_hf

    w.telemetry["model_id"] = body.repo_id.strip()
    w.telemetry["model_category"] = body.category
    w.telemetry["model_task"] = body.task
    w.telemetry["model_status"] = "downloading"
    w.telemetry["model_error"] = None
    w.telemetry["use_4bit"] = body.use_4bit
    w.telemetry["progress"] = {
        "percent": 1.0,
        "downloaded_gb": 0.0,
        "total_gb": 0.0,
        "speed_mbps": 0.0,
        "eta_seconds": -1,
        "phase": "downloading",
        "message": f"Starting HuggingFace download: {body.repo_id.strip()}",
    }

    await state.send_command(
        w,
        {
            "type": "load_model",
            "repo_id": body.repo_id.strip(),
            "category": body.category,
            "task": body.task,
            "use_4bit": body.use_4bit,
            "hf_token": hf_token,
        },
    )
    return {"ok": True, "status": "downloading", "repo_id": body.repo_id.strip()}


@app.post("/api/models/unload")
async def unload_model(user: Dict[str, Any] = Depends(require_session)):
    w = state.get_active_worker(user["user_id"])
    if not w:
        return {"ok": True, "status": "offline"}
    await state.send_command(w, {"type": "unload_model"})
    return {"ok": True, "status": "unloading"}


# ==================== PER-USER MEDIA UPLOAD / DOWNLOAD ====================

@app.post("/api/media/upload")
async def upload_media(
    file: UploadFile = File(...),
    principal: Dict[str, Any] = Depends(require_principal_or_pair),
):
    ext = Path(file.filename or "file.bin").suffix[:10] or ".bin"
    media_id = f"med_{uuid.uuid4().hex[:14]}"
    dest = MEDIA_DIR / f"{media_id}{ext}"
    size = 0
    with dest.open("wb") as out:
        while True:
            chunk = await file.read(1024 * 1024)
            if not chunk:
                break
            size += len(chunk)
            if size > 150 * 1024 * 1024:
                out.close()
                dest.unlink(missing_ok=True)
                raise HTTPException(status_code=413, detail="Media file exceeds 150 MB limit")
            out.write(chunk)

    ctype = file.content_type or mimetypes.guess_type(file.filename or "")[0] or "application/octet-stream"
    db.save_media_record(principal["user_id"], media_id, file.filename or f"{media_id}{ext}", ctype, size, str(dest))
    return {
        "ok": True,
        "media_id": media_id,
        "filename": file.filename or f"{media_id}{ext}",
        "content_type": ctype,
        "size_bytes": size,
        "url": f"{PUBLIC_BASE_URL}/api/media/{media_id}",
    }


def _resolve_media_caller_user_id(
    authorization: Optional[str],
    token: Optional[str],
    code: Optional[str],
) -> Optional[str]:
    raw = _extract_bearer(authorization) or (token or "")
    if raw:
        sess = db.verify_session(raw)
        if sess:
            return sess["user_id"]
        kinfo = db.verify_api_key(raw)
        if kinfo:
            return kinfo["user_id"]
    if code:
        return db.get_pairing_code_owner(code)
    return None


@app.get("/api/media/{media_id}")
async def download_media(
    media_id: str,
    token: Optional[str] = Query(default=None),
    code: Optional[str] = Query(default=None),
    authorization: Optional[str] = Header(default=None),
):
    caller_user_id = _resolve_media_caller_user_id(authorization, token, code)
    if not caller_user_id:
        raise HTTPException(status_code=401, detail="Unauthorized media access")

    rec = db.get_media_record(media_id)
    # Strict user_id isolation: return 404 for missing OR another user's media
    if not rec or rec.get("user_id") != caller_user_id or not os.path.exists(rec["file_path"]):
        raise HTTPException(status_code=404, detail="Media not found")
    return FileResponse(rec["file_path"], media_type=rec["content_type"], filename=rec["filename"])


# ==================== UNIFIED MULTIMODAL INFERENCE (USER ISOLATED) ====================

@app.post("/api/infer")
async def run_inference(body: InferRequest, user: Dict[str, Any] = Depends(require_session)):
    uid = user["user_id"]
    w = state.get_active_worker(uid)
    if not w:
        raise HTTPException(status_code=503, detail="Your Colab worker is offline")
    if w.telemetry.get("model_status") != "ready":
        raise HTTPException(
            status_code=409,
            detail=f"Model is not ready yet (current status: {w.telemetry.get('model_status')})",
        )

    if body.media_id:
        rec = db.get_media_record(body.media_id)
        if not rec or rec.get("user_id") != uid:
            raise HTTPException(status_code=404, detail="Input media not found")

    task = body.task or w.telemetry.get("model_task") or "chat"
    params = body.model_dump()
    params["task"] = task
    params["media_url"] = (
        f"{PUBLIC_BASE_URL}/api/media/{body.media_id}?code={w.pair_code}" if body.media_id else None
    )

    res = await state.dispatch_job(w, job_type=task, params=params, timeout_sec=600.0)
    if not res.get("ok"):
        raise HTTPException(status_code=500, detail=res.get("error") or "Worker inference failed")

    out_media_id = res.get("media_id")
    return {
        "ok": True,
        "model": w.telemetry.get("model_id"),
        "task": task,
        "text": res.get("text", ""),
        "media_id": out_media_id,
        "media_type": res.get("media_type"),
        "media_url": f"{PUBLIC_BASE_URL}/api/media/{out_media_id}" if out_media_id else None,
        "elapsed_sec": res.get("elapsed_sec", 0.0),
    }


# ==================== PER-USER API KEY MANAGEMENT ====================

@app.get("/api/keys")
async def get_keys(user: Dict[str, Any] = Depends(require_session)):
    return {
        "ok": True,
        "base_url": f"{PUBLIC_BASE_URL}/v1",
        "keys": db.list_api_keys(user["user_id"]),
    }


@app.post("/api/keys")
async def create_key(body: CreateKeyRequest, user: Dict[str, Any] = Depends(require_session)):
    item = db.create_api_key(user["user_id"], body.name)
    item["base_url"] = f"{PUBLIC_BASE_URL}/v1"
    return {"ok": True, "key_info": item}


@app.post("/api/keys/{key_id}/revoke")
async def revoke_key(key_id: str, user: Dict[str, Any] = Depends(require_session)):
    if not db.revoke_api_key(user["user_id"], key_id):
        raise HTTPException(status_code=404, detail="API key not found")
    return {"ok": True}


@app.delete("/api/keys/{key_id}")
async def delete_key(key_id: str, user: Dict[str, Any] = Depends(require_session)):
    if not db.delete_api_key(user["user_id"], key_id):
        raise HTTPException(status_code=404, detail="API key not found")
    return {"ok": True}


# ==================== OPENAI-COMPATIBLE GATEWAY (/v1/*, USER ISOLATED) ====================

@app.get("/v1/models")
async def openai_list_models(key_info: Dict[str, Any] = Depends(require_openai_key)):
    w = state.get_active_worker(key_info["user_id"])
    data = []
    if w and w.telemetry.get("model_id") and w.telemetry.get("model_status") == "ready":
        data.append(
            {
                "id": w.telemetry["model_id"],
                "object": "model",
                "created": int(w.ready_at or time.time()),
                "owned_by": f"momu-{key_info['username']}",
            }
        )
    return {"object": "list", "data": data}


@app.post("/v1/chat/completions")
async def openai_chat_completions(request: Request, key_info: Dict[str, Any] = Depends(require_openai_key)):
    uid = key_info["user_id"]
    w = state.get_active_worker(uid)
    if not w or w.telemetry.get("model_status") != "ready":
        raise HTTPException(status_code=503, detail="No ready model loaded on your MoMu Colab worker")

    body = await request.json()
    messages = body.get("messages") or []
    max_tokens = int(body.get("max_tokens", 512) or 512)
    temperature = float(body.get("temperature", 0.7) or 0.7)

    media_url = None
    media_type = None
    clean_messages = []
    for m in messages:
        content = m.get("content")
        if isinstance(content, list):
            text_parts = []
            for part in content:
                if isinstance(part, dict) and part.get("type") == "text":
                    text_parts.append(part.get("text", ""))
                elif isinstance(part, dict) and part.get("type") == "image_url":
                    img_u = (part.get("image_url") or {}).get("url", "")
                    if img_u.startswith("data:image/") and ";base64," in img_u:
                        hdr, b64 = img_u.split(";base64,", 1)
                        ext = ".png" if "png" in hdr else ".jpg"
                        mid = f"med_{uuid.uuid4().hex[:14]}"
                        dest = MEDIA_DIR / f"{mid}{ext}"
                        raw_bytes = base64.b64decode(b64)
                        dest.write_bytes(raw_bytes)
                        db.save_media_record(uid, mid, f"{mid}{ext}", hdr.replace("data:", ""), len(raw_bytes), str(dest))
                        media_url = f"{PUBLIC_BASE_URL}/api/media/{mid}?code={w.pair_code}"
                        media_type = "image"
                    elif img_u.startswith("http"):
                        media_url = img_u
                        media_type = "image"
            clean_messages.append({"role": m.get("role", "user"), "content": "\n".join(text_parts)})
        else:
            clean_messages.append({"role": m.get("role", "user"), "content": str(content or "")})

    task = w.telemetry.get("model_task") or ("vision_chat" if media_url else "chat")
    res = await state.dispatch_job(
        w,
        job_type=task,
        params={
            "task": task,
            "messages": clean_messages,
            "prompt": clean_messages[-1]["content"] if clean_messages else "",
            "media_url": media_url,
            "media_type": media_type,
            "max_tokens": max_tokens,
            "temperature": temperature,
        },
        timeout_sec=300.0,
    )
    if not res.get("ok"):
        raise HTTPException(status_code=500, detail=res.get("error") or "Worker chat failed")

    text = res.get("text", "")
    return {
        "id": f"chatcmpl-{uuid.uuid4().hex[:12]}",
        "object": "chat.completion",
        "created": int(time.time()),
        "model": w.telemetry.get("model_id"),
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": text},
                "finish_reason": "stop",
            }
        ],
        "usage": {
            "prompt_tokens": 0,
            "completion_tokens": max(1, len(text.split())),
            "total_tokens": max(1, len(text.split())),
        },
    }


@app.post("/v1/images/generations")
async def openai_images_generations(request: Request, key_info: Dict[str, Any] = Depends(require_openai_key)):
    uid = key_info["user_id"]
    w = state.get_active_worker(uid)
    if not w or w.telemetry.get("model_status") != "ready":
        raise HTTPException(status_code=503, detail="No ready image model loaded on your MoMu Colab worker")

    body = await request.json()
    prompt = body.get("prompt", "")
    size = str(body.get("size", "512x512"))
    try:
        width, height = [int(x) for x in size.lower().split("x", 1)]
    except Exception:
        width, height = 512, 512

    res = await state.dispatch_job(
        w,
        job_type="text2img",
        params={"task": "text2img", "prompt": prompt, "width": width, "height": height, "steps": 20},
        timeout_sec=300.0,
    )
    if not res.get("ok") or not res.get("media_id"):
        raise HTTPException(status_code=500, detail=res.get("error") or "Image generation failed")

    rec = db.get_media_record(res["media_id"])
    if not rec or rec.get("user_id") != uid:
        raise HTTPException(status_code=404, detail="Generated image not found")
    b64_data = base64.b64encode(Path(rec["file_path"]).read_bytes()).decode("ascii")
    return {
        "created": int(time.time()),
        "data": [{"b64_json": b64_data, "url": f"{PUBLIC_BASE_URL}/api/media/{res['media_id']}"}],
    }


@app.post("/v1/audio/speech")
async def openai_audio_speech(request: Request, key_info: Dict[str, Any] = Depends(require_openai_key)):
    uid = key_info["user_id"]
    w = state.get_active_worker(uid)
    if not w or w.telemetry.get("model_status") != "ready":
        raise HTTPException(status_code=503, detail="No ready audio model loaded on your MoMu Colab worker")

    body = await request.json()
    prompt = body.get("input") or body.get("prompt") or ""
    task = w.telemetry.get("model_task") or "tts"
    res = await state.dispatch_job(
        w,
        job_type=task,
        params={"task": task, "prompt": prompt, "duration_sec": int(body.get("duration_sec", 6))},
        timeout_sec=300.0,
    )
    if not res.get("ok") or not res.get("media_id"):
        raise HTTPException(status_code=500, detail=res.get("error") or "Audio generation failed")
    rec = db.get_media_record(res["media_id"])
    if not rec or rec.get("user_id") != uid:
        raise HTTPException(status_code=404, detail="Generated audio not found")
    return FileResponse(rec["file_path"], media_type=rec["content_type"], filename=rec["filename"])


@app.post("/v1/audio/transcriptions")
async def openai_audio_transcriptions(
    file: UploadFile = File(...),
    key_info: Dict[str, Any] = Depends(require_openai_key),
):
    uid = key_info["user_id"]
    w = state.get_active_worker(uid)
    if not w or w.telemetry.get("model_status") != "ready":
        raise HTTPException(status_code=503, detail="No ready audio model loaded on your MoMu Colab worker")

    ext = Path(file.filename or "audio.wav").suffix[:10] or ".wav"
    mid = f"med_{uuid.uuid4().hex[:14]}"
    dest = MEDIA_DIR / f"{mid}{ext}"
    raw_bytes = await file.read()
    dest.write_bytes(raw_bytes)
    db.save_media_record(uid, mid, file.filename or f"{mid}{ext}", file.content_type or "audio/wav", len(raw_bytes), str(dest))

    res = await state.dispatch_job(
        w,
        job_type="stt",
        params={"task": "stt", "media_url": f"{PUBLIC_BASE_URL}/api/media/{mid}?code={w.pair_code}", "media_type": "audio"},
        timeout_sec=300.0,
    )
    if not res.get("ok"):
        raise HTTPException(status_code=500, detail=res.get("error") or "Transcription failed")
    return {"text": res.get("text", "")}
