"""
Ai-2sound: приёмник сессий.

Телефон отправляет один multipart-запрос на сессию:
  audio.m4a + photo_*.jpg + canvas.png + meta.json
Сервер сохраняет файлы, ставит задачу в очередь и сразу отвечает 202 Accepted.
Расшифровка и разбор — в worker.py, чтобы телефон не ждал.

Заголовки:
  Authorization: Bearer <AI2SOUND_TOKEN>
  Idempotency-Key: <uuid сессии>   (повтор с тем же ключом не создаёт дубликат)
"""
import hmac
import json
import os
import pathlib
import re
import sqlite3
import time

from fastapi import FastAPI, File, Form, Header, HTTPException, Request, UploadFile
from fastapi.responses import JSONResponse
from starlette.datastructures import UploadFile as StarletteUploadFile

BASE = pathlib.Path(os.environ.get("AI2SOUND_HOME", "/srv/ai2sound"))
DATA = BASE / "data"
INBOX = DATA / "inbox"
DB = DATA / "queue.db"
TOKEN = os.environ.get("AI2SOUND_TOKEN", "").strip()
MAX_BYTES = int(os.environ.get("AI2SOUND_MAX_BYTES", str(100 * 1024 * 1024)))
NAME_RE = re.compile(r"^[A-Za-z0-9_.-]{1,80}$")

app = FastAPI(title="Ai-2sound receiver", version="0.6")


def db() -> sqlite3.Connection:
    conn = sqlite3.connect(DB, timeout=30)
    conn.row_factory = sqlite3.Row
    return conn


def init() -> None:
    for p in (DATA, INBOX):
        p.mkdir(parents=True, exist_ok=True)
    with db() as conn:
        conn.execute(
            """CREATE TABLE IF NOT EXISTS sessions (
                   id TEXT PRIMARY KEY,
                   folder TEXT NOT NULL,
                   received_at REAL NOT NULL,
                   status TEXT NOT NULL,
                   meta TEXT,
                   attempts INTEGER NOT NULL DEFAULT 0,
                   error TEXT,
                   result TEXT,
                   not_before REAL DEFAULT 0
               )"""
        )
        cols = [r[1] for r in conn.execute("PRAGMA table_info(sessions)").fetchall()]
        if "not_before" not in cols:
            conn.execute("ALTER TABLE sessions ADD COLUMN not_before REAL DEFAULT 0")


init()


def check_auth(authorization: str | None) -> None:
    if not TOKEN:
        raise HTTPException(status_code=500, detail="token not configured")
    if not authorization or not authorization.lower().startswith("bearer "):
        raise HTTPException(status_code=401, detail="no token")
    if not hmac.compare_digest(authorization[7:].strip(), TOKEN):
        raise HTTPException(status_code=401, detail="bad token")


def safe(name: str) -> str:
    base = os.path.basename(name or "")
    return base if NAME_RE.match(base) else ""


@app.get("/healthz")
def healthz() -> dict:
    return {"ok": True, "service": "ai2sound", "time": int(time.time())}


@app.get("/sessions/{session_id}")
def session_info(session_id: str, authorization: str | None = Header(default=None)) -> dict:
    check_auth(authorization)
    with db() as conn:
        row = conn.execute("SELECT * FROM sessions WHERE id = ?", (session_id,)).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="unknown session")
    out = dict(row)
    out.pop("meta", None)
    return out


@app.post("/upload")
async def upload(
    request: Request,
    meta: str = Form(default=""),
    audio: UploadFile | None = File(default=None),
    authorization: str | None = Header(default=None),
    idempotency_key: str | None = Header(default=None, alias="Idempotency-Key"),
) -> JSONResponse:
    check_auth(authorization)

    length = request.headers.get("content-length")
    if length and int(length) > MAX_BYTES:
        raise HTTPException(status_code=413, detail="payload too large")

    form = await request.form()
    files = [(k, v) for k, v in form.multi_items() if isinstance(v, StarletteUploadFile)]
    if audio is None:
        audio = next((v for k, v in files if k == "audio"), None)

    session_id = (idempotency_key or "").strip()
    if not session_id:
        session_id = str((json.loads(meta) if meta else {}).get("session", "")).strip()
    if not NAME_RE.match(session_id or ""):
        raise HTTPException(status_code=422, detail="bad session id / Idempotency-Key")

    with db() as conn:
        row = conn.execute("SELECT status FROM sessions WHERE id = ?", (session_id,)).fetchone()
        if row is not None:
            return JSONResponse(
                {"status": "duplicate", "session": session_id, "state": row["status"]},
                status_code=200,
            )

    folder = INBOX / session_id
    folder.mkdir(parents=True, exist_ok=True)
    saved = []
    total = 0
    try:
        for field, up in files:
            name = safe(up.filename or field)
            if not name:
                continue
            data = await up.read()
            total += len(data)
            if total > MAX_BYTES:
                raise HTTPException(status_code=413, detail="payload too large")
            target = folder / name
            target.write_bytes(data)
            os.chmod(target, 0o600)
            saved.append({"name": name, "bytes": len(data)})
    except HTTPException:
        raise
    except Exception as exc:  # noqa: BLE001
        raise HTTPException(status_code=500, detail=f"save failed: {exc}") from exc

    if not any(s["name"].endswith(".m4a") for s in saved):
        raise HTTPException(status_code=422, detail="no audio file in request")

    meta_text = meta
    if not meta_text:
        meta_file = folder / "meta.json"
        meta_text = meta_file.read_text("utf-8") if meta_file.exists() else "{}"

    with db() as conn:
        conn.execute(
            "INSERT INTO sessions (id, folder, received_at, status, meta) VALUES (?, ?, ?, 'queued', ?)",
            (session_id, str(folder), time.time(), meta_text[:4000]),
        )

    return JSONResponse(
        {"status": "accepted", "session": session_id, "files": saved},
        status_code=202,
    )
