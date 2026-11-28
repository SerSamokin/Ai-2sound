"""
Ai-2sound: воркер очереди.

Берёт принятую сессию из SQLite, расшифровывает аудио faster-whisper,
просит DeepSeek собрать протокол встречи, пишет .ics и отправляет письмо.
Исходное аудио удаляется через AI2SOUND_KEEP_DAYS дней после успешного разбора.

Запускается как отдельный systemd-сервис (ai2sound-worker).
"""
import json
import os
import pathlib
import smtplib
import sqlite3
import ssl
import sys
import time
from email.message import EmailMessage
from email.utils import formatdate, make_msgid

import requests

BASE = pathlib.Path(os.environ.get("AI2SOUND_HOME", "/srv/ai2sound"))
DB = BASE / "data" / "queue.db"

DEEPSEEK_KEY = os.environ.get("DEEPSEEK_API_KEY", "").strip()
DEEPSEEK_URL = os.environ.get("DEEPSEEK_URL", "https://api.deepseek.com/chat/completions")
DEEPSEEK_MODEL = os.environ.get("DEEPSEEK_MODEL", "deepseek-chat")

WHISPER_MODEL = os.environ.get("WHISPER_MODEL", "base")
WHISPER_CPU = int(os.environ.get("WHISPER_THREADS", "2"))

SMTP_USER = os.environ.get("AI2SOUND_SMTP_USER", "").strip()
SMTP_PASS = os.environ.get("AI2SOUND_SMTP_PASS", "").strip()
SMTP_HOST = os.environ.get("AI2SOUND_SMTP_HOST", "smtp.yandex.ru")
MAIL_TO = os.environ.get("AI2SOUND_MAIL_TO", SMTP_USER)

KEEP_DAYS = int(os.environ.get("AI2SOUND_KEEP_DAYS", "7"))
POLL_SEC = int(os.environ.get("AI2SOUND_POLL_SEC", "20"))

PROMPT = """Ты — ассистент, который превращает расшифровку встречи в протокол.
Верни ТОЛЬКО JSON по схеме:
{
 "title": "короткое название встречи",
 "summary": "3-5 предложений по сути",
 "decisions": ["решение 1", ...],
 "tasks": [{"what": "...", "owner": "...", "due": "YYYY-MM-DD или пусто"}],
 "open_questions": ["..."],
 "next_steps": ["..."]
}
Правила: не выдумывай факты, которых нет в тексте; если чего-то нет — пустой список.
Пиши по-русски."""


def db() -> sqlite3.Connection:
    conn = sqlite3.connect(DB, timeout=30)
    conn.row_factory = sqlite3.Row
    return conn


def log(msg: str) -> None:
    print(f"[{time.strftime('%Y-%m-%d %H:%M:%S')}] {msg}", flush=True)


def pick() -> sqlite3.Row | None:
    with db() as conn:
        row = conn.execute(
            """SELECT * FROM sessions
               WHERE status IN ('queued','retry')
                 AND COALESCE(not_before, 0) <= ?
               ORDER BY received_at LIMIT 1""",
            (time.time(),),
        ).fetchone()
        if row is not None:
            conn.execute("UPDATE sessions SET status = 'processing', attempts = attempts + 1 WHERE id = ?", (row["id"],))
    return row


def save(session_id: str, status: str, result: str | None = None, error: str | None = None) -> None:
    with db() as conn:
        conn.execute(
            "UPDATE sessions SET status = ?, result = COALESCE(?, result), error = ? WHERE id = ?",
            (status, result, error, session_id),
        )


def schedule_retry(session_id: str, attempts: int, error: str) -> None:
    """Откладываем повтор, не блокируя остальные сессии."""
    delay = min(60 * attempts, 600)
    with db() as conn:
        conn.execute(
            "UPDATE sessions SET status = 'retry', error = ?, not_before = ? WHERE id = ?",
            (error, time.time() + delay, session_id),
        )


def load_audio(path: pathlib.Path):
    """Декодирование m4a/aac в моно 16 кГц без PyAV-зависимых аргументов faster-whisper."""
    import av
    import numpy as np

    try:
        container = av.open(str(path), metadata_errors="ignore")
    except TypeError:
        container = av.open(str(path))
    stream = next((s for s in container.streams if s.type == "audio"), None)
    if stream is None:
        raise RuntimeError("в файле нет аудиодорожки")
    resampler = av.audio.resampler.AudioResampler(format="s16", layout="mono", rate=16000)
    chunks = []
    try:
        for frame in container.decode(stream):
            for out in resampler.resample(frame):
                chunks.append(out.to_ndarray())
        for out in resampler.resample(None):
            chunks.append(out.to_ndarray())
    finally:
        container.close()
    if not chunks:
        raise RuntimeError("не удалось декодировать аудио")
    data = np.concatenate([c.reshape(-1) for c in chunks]).astype(np.float32) / 32768.0
    return data


def transcribe(folder: pathlib.Path) -> str:
    from faster_whisper import WhisperModel

    cached = folder / "transcript.txt"
    if cached.exists():
        text = cached.read_text("utf-8").strip()
        if text:
            log("расшифровка уже есть — беру transcript.txt, whisper не запускаю")
            return text

    audio = sorted(folder.glob("*.m4a")) + sorted(folder.glob("*.mp4")) + sorted(folder.glob("*.wav"))
    if not audio:
        raise RuntimeError("нет аудиофайла")
    model = WhisperModel(WHISPER_MODEL, device="cpu", compute_type="int8", cpu_threads=WHISPER_CPU)
    pcm = load_audio(audio[0])
    segments, info = model.transcribe(pcm, language="ru", vad_filter=True, beam_size=5)
    parts = []
    for seg in segments:
        parts.append(f"[{int(seg.start // 60):02d}:{int(seg.start % 60):02d}] {seg.text.strip()}")
    text = "\n".join(parts).strip()
    if not text:
        raise RuntimeError("пустая расшифровка")
    (folder / "transcript.txt").write_text(text, "utf-8")
    os.chmod(folder / "transcript.txt", 0o600)
    return text


def analyze(text: str) -> dict:
    if not DEEPSEEK_KEY:
        raise RuntimeError("нет DEEPSEEK_API_KEY")
    body = {
        "model": DEEPSEEK_MODEL,
        "messages": [
            {"role": "system", "content": PROMPT},
            {"role": "user", "content": text[:120000]},
        ],
        "response_format": {"type": "json_object"},
        "temperature": 0.2,
        "max_tokens": 4000,
    }
    r = requests.post(
        DEEPSEEK_URL,
        headers={"Authorization": f"Bearer {DEEPSEEK_KEY}", "Content-Type": "application/json"},
        json=body,
        timeout=180,
    )
    r.raise_for_status()
    content = r.json()["choices"][0]["message"]["content"]
    return json.loads(content)


def ics_esc(value: str) -> str:
    """RFC 5545: запятая, точка с запятой и обратный слэш в тексте экранируются."""
    return (value or "").replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\n", " ")


def ics_for(session_id: str, result: dict) -> str:
    lines = [
        "BEGIN:VCALENDAR",
        "VERSION:2.0",
        "PRODID:-//Ai-2sound//RU//EN",
        "CALSCALE:GREGORIAN",
        "METHOD:PUBLISH",
    ]
    stamp = time.strftime("%Y%m%dT%H%M%SZ", time.gmtime())
    for i, task in enumerate(result.get("tasks", []), 1):
        due = (task.get("due") or "").strip()
        if len(due) != 10:
            continue
        what = (task.get("what") or "Задача").replace("\n", " ")[:200]
        owner = task.get("owner") or ""
        lines += [
            "BEGIN:VEVENT",
            f"UID:{session_id}-task{i}@ai2sound.aptupass.com",
            f"DTSTAMP:{stamp}",
            f"DTSTART;VALUE=DATE:{due.replace('-', '')}",
            f"SUMMARY:{ics_esc(what)}",
            f"DESCRIPTION:{ics_esc(('Ответственный: ' + owner) if owner else '')}",
            "BEGIN:VALARM",
            "TRIGGER:-PT60M",
            "ACTION:DISPLAY",
            "DESCRIPTION:Напоминание",
            "END:VALARM",
            "END:VEVENT",
        ]
    lines.append("END:VCALENDAR")
    return "\r\n".join(lines)


def report_text(session_id: str, result: dict) -> str:
    out = [f"Встреча: {result.get('title', session_id)}", "", "Итог:"]
    out.append(result.get("summary", "").strip() or "—")
    for key, title in (("decisions", "Решения"), ("tasks", "Задачи"), ("open_questions", "Открытые вопросы"), ("next_steps", "Дальше")):
        items = result.get(key) or []
        if not items:
            continue
        out += ["", f"{title}:"]
        for it in items:
            if isinstance(it, dict):
                due = f" (срок: {it['due']})" if it.get("due") else ""
                owner = f" — {it['owner']}" if it.get("owner") else ""
                out.append(f"- {it.get('what', '')}{owner}{due}")
            else:
                out.append(f"- {it}")
    return "\n".join(out)


def notify(session_id: str, folder: pathlib.Path, result: dict) -> None:
    if not (SMTP_USER and SMTP_PASS and MAIL_TO):
        log("почта не настроена — отчёт остаётся в папке сессии")
        return
    text = report_text(session_id, result)
    (folder / "report.md").write_text(text, "utf-8")
    os.chmod(folder / "report.md", 0o600)

    msg = EmailMessage()
    msg["From"] = SMTP_USER
    msg["To"] = MAIL_TO
    msg["Subject"] = f"Ai-2sound: {result.get('title', session_id)}"
    msg["Date"] = formatdate(localtime=True)
    msg["Message-ID"] = make_msgid(domain="yandex.ru")
    msg.set_content(text)
    msg.add_attachment(text.encode("utf-8"), maintype="text", subtype="markdown", filename=f"{session_id}.md")
    msg.add_attachment(json.dumps(result, ensure_ascii=False, indent=2).encode("utf-8"),
                       maintype="application", subtype="json", filename=f"{session_id}.json")
    msg.add_attachment(ics_for(session_id, result).encode("utf-8"),
                       maintype="text", subtype="calendar", filename=f"{session_id}.ics")
    with smtplib.SMTP_SSL(SMTP_HOST, 465, context=ssl.create_default_context(), timeout=90) as s:
        s.login(SMTP_USER, SMTP_PASS)
        s.send_message(msg)


def notify_failed(session_id: str, error: str) -> None:
    """Сессия не разобрана после 5 попыток — короткое письмо, исходники остаются 7 дней."""
    if not (SMTP_USER and SMTP_PASS and MAIL_TO):
        return
    text = (
        f"Сессия {session_id} не разобрана после 5 попыток.\n\n"
        f"Ошибка: {error}\n\n"
        f"Исходники остаются на сервере ещё {KEEP_DAYS} дней: /srv/ai2sound/data/inbox/{session_id}\n"
        "Можно повторить обработку вручную: sqlite3 queue.db "
        "\"UPDATE sessions SET status='queued', attempts=0, not_before=0 WHERE id='%s';\"\n" % session_id
    )
    try:
        msg = EmailMessage()
        msg["From"] = SMTP_USER
        msg["To"] = MAIL_TO
        msg["Subject"] = f"Ai-2sound: сессия {session_id} не разобрана"
        msg["Date"] = formatdate(localtime=True)
        msg["Message-ID"] = make_msgid(domain="yandex.ru")
        msg.set_content(text)
        with smtplib.SMTP_SSL(SMTP_HOST, 465, context=ssl.create_default_context(), timeout=90) as s:
            s.login(SMTP_USER, SMTP_PASS)
            s.send_message(msg)
    except Exception as exc:  # noqa: BLE001
        log(f"{session_id}: не удалось отправить письмо о провале: {exc}")


def cleanup() -> None:
    cutoff = time.time() - KEEP_DAYS * 86400
    with db() as conn:
        rows = conn.execute(
            "SELECT id, folder FROM sessions WHERE status IN ('done','failed')"
        ).fetchall()
    for row in rows:
        folder = pathlib.Path(row["folder"])
        if not folder.exists():
            continue
        for f in folder.iterdir():
            if f.suffix.lower() in (".m4a", ".mp4", ".wav", ".jpg", ".png") and f.stat().st_mtime < cutoff:
                f.unlink(missing_ok=True)


def handle(row: sqlite3.Row) -> None:
    session_id = row["id"]
    folder = pathlib.Path(row["folder"])
    log(f"{session_id}: расшифровка")
    text = transcribe(folder)

    result_file = folder / "result.json"
    result = None
    if result_file.exists():
        try:
            result = json.loads(result_file.read_text("utf-8"))
            log(f"{session_id}: разбор уже есть — DeepSeek не вызываю")
        except Exception as exc:  # noqa: BLE001
            log(f"{session_id}: result.json битый ({exc}), пересчитываю")

    if result is None:
        log(f"{session_id}: разбор DeepSeek ({len(text)} символов)")
        result = analyze(text)
        result_file.write_text(json.dumps(result, ensure_ascii=False, indent=2), "utf-8")
        os.chmod(result_file, 0o600)

    notify(session_id, folder, result)
    save(session_id, "done", json.dumps(result, ensure_ascii=False)[:100000])
    log(f"{session_id}: готово")


def ensure_schema() -> None:
    with db() as conn:
        cols = [r[1] for r in conn.execute("PRAGMA table_info(sessions)").fetchall()]
        if "not_before" not in cols:
            conn.execute("ALTER TABLE sessions ADD COLUMN not_before REAL DEFAULT 0")


def main() -> int:
    ensure_schema()
    log(f"воркер запущен: модель {WHISPER_MODEL}, хранить аудио {KEEP_DAYS} дн.")
    last_cleanup = 0.0
    while True:
        try:
            if time.time() - last_cleanup > 3600:
                cleanup()
                last_cleanup = time.time()
            row = pick()
            if row is None:
                time.sleep(POLL_SEC)
                continue
            try:
                handle(row)
            except Exception as exc:  # noqa: BLE001
                attempts = row["attempts"] + 1
                message = f"{type(exc).__name__}: {exc}"[:1000]
                if attempts >= 5:
                    save(row["id"], "failed", error=message)
                    notify_failed(row["id"], message)
                else:
                    schedule_retry(row["id"], attempts, message)
                log(f"{row['id']}: ошибка ({attempts}): {exc}")
        except Exception as exc:  # noqa: BLE001
            log(f"цикл: {type(exc).__name__}: {exc}")
            time.sleep(POLL_SEC)


if __name__ == "__main__":
    sys.exit(main())
