import email.parser
import email.policy
import http.server
import json
import os
import socketserver
import ssl
import threading
import time
import urllib.parse
import uuid

MEDIA_ROOT = "/sdcard"
UPLOAD_DIR = "/sdcard/Download"
CERT_DIR = os.path.expanduser("~/lan_cert")
PORT = 8080
MAX_UPLOAD_BYTES = 1024 * 1024 * 1024

LOCK = threading.Lock()
MESSAGES = []
SIGNALS = []
SIG_SEQ = 0

IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".webp", ".gif"}
VIDEO_EXTS = {".mp4", ".webm", ".mov", ".mkv"}
AUDIO_EXTS = {".mp3", ".ogg", ".wav", ".m4a", ".flac", ".aac"}

MIME_MAP = {
    ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".png": "image/png",
    ".webp": "image/webp", ".gif": "image/gif",
    ".mp4": "video/mp4", ".webm": "video/webm", ".mov": "video/quicktime", ".mkv": "video/x-matroska",
    ".mp3": "audio/mpeg", ".ogg": "audio/ogg", ".wav": "audio/wav",
    ".m4a": "audio/mp4", ".flac": "audio/flac", ".aac": "audio/aac", ".webm": "audio/webm",
}

def fmt_size(size: int) -> str:
    for unit in ("Б", "КБ", "МБ", "ГБ"):
        if size < 1024:
            return f"{size:.0f} {unit}" if unit == "Б" else f"{size:.1f} {unit}"
        size /= 1024
    return f"{size:.1f} ТБ"

def resolve_sdcard_path(rel_path: str):
    base = os.path.realpath(MEDIA_ROOT)
    clean = (rel_path or "").lstrip("/").replace("\\", "/")
    candidate = os.path.realpath(os.path.join(base, clean))
    if candidate != base and not candidate.startswith(base + os.sep):
        return None, ""
    rel_out = "" if candidate == base else os.path.relpath(candidate, base).replace("\\", "/")
    return candidate, rel_out

def list_dir_entries(rel_path: str):
    full, clean_rel = resolve_sdcard_path(rel_path)
    if not full or not os.path.isdir(full):
        return "", []
    dirs, files = [], []
    try:
        names = sorted(os.listdir(full), key=lambda s: s.lower())
    except OSError:
        return clean_rel, []
    for name in names:
        if name.startswith("."):
            continue
        item_path = os.path.join(full, name)
        item_rel = f"{clean_rel}/{name}".lstrip("/")
        try:
            st = os.stat(item_path)
        except OSError:
            continue
        if os.path.isdir(item_path):
            dirs.append({"name": name, "path": item_rel, "is_dir": True, "size_human": "Папка", "kind": "dir"})
        elif os.path.isfile(item_path):
            ext = os.path.splitext(name)[1].lower()
            kind = "image" if ext in IMAGE_EXTS else ("video" if ext in VIDEO_EXTS else ("audio" if ext in AUDIO_EXTS else "other"))
            files.append({"name": name, "path": item_rel, "is_dir": False, "size_human": fmt_size(st.st_size), "kind": kind})
    return clean_rel, dirs + files

def parse_multipart(ctype: str, body: bytes):
    header_blob = f"Content-Type: {ctype}\r\nMIME-Version: 1.0\r\n\r\n".encode("latin-1")
    msg = email.parser.BytesParser(policy=email.policy.default).parsebytes(header_blob + body)
    fields, files = {}, []
    if not msg.is_multipart():
        return fields, files
    for part in msg.iter_parts():
        disp = part.get_content_disposition()
        name = part.get_param("name", header="content-disposition")
        if disp == "form-data" and name:
            filename = part.get_filename()
            payload = part.get_payload(decode=True) or b""
            if filename:
                safe_name = os.path.basename(filename).replace("/", "_").replace("\\", "_")
                if safe_name:
                    files.append((name, safe_name, payload))
            else:
                charset = part.get_content_charset() or "utf-8"
                fields[name] = payload.decode(charset, errors="replace")
    return fields, files

HTML_PAGE = r"""<!doctype html>
<html lang="ru">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>LAN Hub HTTPS</title>
<style>
  :root { color-scheme:dark; --bg:#080d14; --surface:#101823; --surface2:#151f2c; --surface3:#1b2837; --line:rgba(183,205,231,.12); --text:#edf4fb; --muted:#91a2b6; --cyan:#58d5e8; --blue:#5aa9ff; --green:#4dd6a0; --red:#ff6c7c; }
  * { box-sizing:border-box; }
  html, body { width:100%; height:100%; }
  body { margin:0; overflow:hidden; touch-action:pan-y; font-family:Inter,ui-sans-serif,system-ui,-apple-system,"Segoe UI",sans-serif; background:radial-gradient(ellipse at 18% 0%,#14293a 0,transparent 36%),radial-gradient(ellipse at 100% 100%,#102336 0,transparent 38%),var(--bg); color:var(--text); }
  header { height:56px; padding:0 28px; display:flex; align-items:center; justify-content:space-between; gap:20px; position:sticky; top:0; z-index:10; background:rgba(9,15,23,.84); border-bottom:1px solid var(--line); backdrop-filter:blur(18px); }
  .brand { display:flex; align-items:center; gap:11px; font-size:17px; letter-spacing:.02em; font-weight:750; white-space:nowrap; }
  .dot { width:10px; height:10px; background:var(--green); border-radius:50%; box-shadow:0 0 14px #4dd6a099; }
  .meta { display:flex; align-items:center; gap:9px; color:var(--muted); font-size:12px; }
  .chip { min-height:30px; display:flex; align-items:center; gap:7px; padding:5px 11px; border:1px solid var(--line); border-radius:999px; background:#ffffff06; font-variant-numeric:tabular-nums; }
  #clock { color:var(--text); font-weight:750; font-size:14px; letter-spacing:.04em; }
  .tabs { height:54px; max-width:1760px; margin:0 auto; padding:10px 28px 0; display:flex; align-items:flex-start; gap:4px; }
  .tab { min-height:38px; padding:0 18px; border:1px solid transparent; border-radius:10px; color:var(--muted); background:transparent; font-size:14px; font-weight:650; cursor:pointer; }
  .tab.active { color:var(--text); border-color:var(--line); background:linear-gradient(180deg,#243345,#1a2634); box-shadow:0 5px 18px #0003; }
  main { width:min(100%,1760px); height:calc(100dvh - 110px); min-height:0; margin:0 auto; padding:0 28px 22px; display:grid; grid-template-columns:minmax(360px,1.05fr) minmax(340px,.95fr); gap:16px; }
  #tab-call { height:calc(100dvh - 110px); }
  @media (max-width:900px) { body { overflow:auto; } main,#tab-call { height:auto; min-height:calc(100dvh - 110px); grid-template-columns:1fr; } .card { min-height:65vh; } }
  @media (max-width:600px) { header { padding:0 14px; } .brand { font-size:14px; } .meta { gap:4px; } .chip { padding:5px 7px; } .tabs { padding-left:14px; } main,#tab-call { padding-left:12px; padding-right:12px; } #host-chip { display:none; } }
  .card { min-width:0; min-height:0; display:flex; flex-direction:column; gap:14px; padding:18px; border:1px solid var(--line); border-radius:20px; background:linear-gradient(145deg,rgba(20,31,44,.94),rgba(13,21,31,.96)); box-shadow:0 18px 50px #0003,inset 0 1px #ffffff08; touch-action:pan-y; overscroll-behavior-y:contain; }
  .card h2 { min-height:34px; margin:0; display:flex; align-items:center; justify-content:space-between; gap:12px; font-size:17px; font-weight:720; letter-spacing:.01em; }
  .msgs,.files { flex:1; min-height:0; max-height:none; overflow-y:auto; overflow-x:hidden; overscroll-behavior:contain; -webkit-overflow-scrolling:touch; touch-action:pan-y; scrollbar-color:#43566a transparent; scrollbar-width:thin; }
  .msgs { display:flex; flex-direction:column; align-items:flex-start; gap:10px; padding:5px 8px 14px 2px; }
  .msg { width:fit-content; min-width:100px; max-width:min(78%,570px); padding:11px 14px; border:1px solid #ffffff0b; border-radius:16px 16px 16px 5px; background:linear-gradient(145deg,#202d3b,#192431); box-shadow:0 4px 14px #0002; } .msg.system { opacity:.7; font-style:italic; }
  .msg-head { display:flex; justify-content:space-between; gap:26px; margin-bottom:5px; color:var(--muted); font-size:11px; font-variant-numeric:tabular-nums; }
  .msg-author { color:var(--cyan); font-weight:700; }
  .msg-body { color:#f2f6fa; white-space:pre-wrap; overflow-wrap:anywhere; font-size:15px; line-height:1.45; }
  .msg-media { display:block; max-width:min(100%,500px); max-height:42vh; border-radius:12px; object-fit:cover; }
  audio.msg-media { width:min(360px,70vw); height:42px; }
  .chat-image { cursor:zoom-in; }
  .lightbox { position:fixed; inset:0; z-index:30; display:flex; justify-content:center; align-items:center; padding:28px; background:rgba(2,6,10,.94); backdrop-filter:blur(12px); }
  .lightbox img { max-width:100%; max-height:100%; object-fit:contain; border-radius:14px; box-shadow:0 20px 80px #0009; }
  .lightbox-close { position:absolute; top:18px; right:18px; }
  form.row { width:100%; min-width:0; flex-wrap:nowrap; padding:8px; gap:8px; border:1px solid var(--line); border-radius:16px; background:#0b121b; }
  .chat-compose { display:flex; flex:1 1 0; min-width:0; gap:8px; align-items:center; flex-wrap:wrap; }
  input[type="text"],input[type="file"] { min-height:46px; padding:10px 13px; border:1px solid var(--line); border-radius:12px; outline:none; background:#111c28; color:var(--text); font:inherit; }
  input[type="text"]:focus { border-color:#58d5e899; box-shadow:0 0 0 3px #58d5e81c; }
  #sender { width:112px!important; flex:0 0 112px; }
  #msg-text { flex:1 1 140px; min-width:0; }
  button { min-height:46px; padding:0 17px; border:1px solid transparent; border-radius:12px; background:linear-gradient(135deg,#62dbea,#55b7f5); color:#07131c; font-family:inherit; font-size:14px; font-weight:750; cursor:pointer; box-shadow:0 5px 14px #38bde822; transition:filter .15s,transform .15s; }
  button:hover { filter:brightness(1.08); } button:active { transform:scale(.97); }
  button.sec { border-color:var(--line); background:#192635; color:var(--text); box-shadow:none; }
  button.ok { background:linear-gradient(135deg,#51d6a0,#31b98d); color:#06160f; }
  button.warn { background:linear-gradient(135deg,#ff8790,#fa596f); color:#23080d; }
  .media-btn { flex:0 0 48px; width:48px; min-width:48px; min-height:48px; padding:0; border-radius:14px; font-size:20px; }
  #btn-voice-rec.rec { color:#fff; background:#a42e46; box-shadow:0 0 0 4px #ff6c7c22; }
  .row { display:flex; align-items:center; gap:9px; flex-wrap:wrap; }
  .pathbar { min-height:42px; display:flex; align-items:center; gap:8px; padding:6px 8px; border:1px solid var(--line); border-radius:12px; background:#0c141e; color:var(--muted); font-size:13px; }
  #cur-path { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; color:var(--text); }
  #up-btn { min-height:32px; padding:0 12px!important; font-size:12px!important; }
  #file-input { flex:1; min-width:150px; font-size:12px; }
  #upload-btn { white-space:nowrap; }
  #progress { height:5px; border-radius:8px; background:#263443; overflow:hidden; }
  #progress-bar { height:100%; background:linear-gradient(90deg,var(--cyan),var(--blue)); transition:width .2s; }
  #status,#chat-status,#rtc-err { min-height:16px; color:var(--muted); font-size:12px; }
  .files { display:flex; flex-direction:column; gap:7px; padding:2px; }
  .file-item { display:flex; justify-content:space-between; align-items:center; gap:10px; padding:10px 12px; border:1px solid var(--line); border-radius:13px; background:#111c28; }
  .file-item>div:first-child { min-width:0; }
  .file-item>div:first-child>div:first-child { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
  .actions { display:flex; flex:0 0 auto; gap:6px; flex-wrap:wrap; }
  .actions a,.actions button { min-height:36px; padding:0 11px; border-radius:9px; font-size:12px; text-decoration:none; }
  .preview-box { min-height:130px; max-height:24vh; display:flex; justify-content:center; align-items:center; overflow:hidden; padding:10px; border:1px solid var(--line); border-radius:15px; background:#080d13; }
  .preview-box img,.preview-box video { max-width:100%; max-height:22vh; border-radius:10px; }
  .preview-box audio { width:100%; }
  .videos { display:grid; grid-template-columns:1fr 1fr; gap:14px; }
  .videos>div { min-width:0; padding:10px; border:1px solid var(--line); border-radius:16px; background:#0b131d; }
  .videos .muted { margin-bottom:7px; }
  video.rtc { display:block; width:100%; aspect-ratio:16/9; object-fit:cover; background:#05080d; border:1px solid var(--line); border-radius:12px; }
  #tab-call .card { gap:17px; }
  #tab-call .row { min-width:0; padding:12px; border:1px solid var(--line); border-radius:15px; background:#0b131d; }
  #tab-call .row > * { min-width:0; }
  #tab-call .row > button { flex:1 1 150px; white-space:normal; overflow-wrap:normal; }
  #room-inp { width:150px; }
  .muted { color:var(--muted); font-size:12px; }
  .hidden { display:none!important; }
  @media (max-width:900px) {
    .videos { grid-template-columns:1fr; }
    .msg { max-width:92%; }
    form.row { flex-wrap:wrap; align-items:stretch; }
    #sender { width:min(100%,190px)!important; min-width:0; flex:0 1 190px; }
    .chat-compose { width:100%; flex:1 1 100%; }
  }
  @media (max-width:520px) {
    form.row { gap:7px; padding:7px; }
    #sender { flex:1 1 100%; width:100%!important; min-height:42px; }
    #msg-text { flex:1 1 100%; min-height:44px; }
    .chat-compose { gap:6px; }
    .media-btn { flex-basis:44px; width:44px; min-width:44px; min-height:44px; }
    .chat-compose > button[type="submit"] { flex:1 1 82px; min-width:82px; padding:0 10px; }
  }
</style>
</head>
<body>
<header>
  <div class="brand"><span class="dot"></span>LAN Hub · HTTPS</div>
  <div class="meta">
    <span class="chip" id="clock">--:--</span>
    <span class="chip" id="host-chip"></span>
    <span class="chip" id="conn-chip">Подключение...</span>
  </div>
</header>
<div class="tabs">
  <button class="tab active" id="tab-btn-hub" type="button">Чат и файлы</button>
  <button class="tab" id="tab-btn-call" type="button">Звонки (WebRTC)</button>
</div>
<main id="tab-hub">
  <section class="card">
    <h2><span>Локальный чат</span><span class="muted" id="msg-count">0 сообщ.</span></h2>
    <div class="msgs" id="msgs"></div>
    <form class="row" id="msg-form">
      <input id="sender" type="text" maxlength="24" placeholder="Имя" style="width:130px">
      <div class="chat-compose">
        <input id="msg-text" type="text" placeholder="Сообщение...">
        <button class="sec media-btn" type="button" id="btn-voice-rec" aria-label="Голосовое" title="Голосовое">🎙</button>
        <button class="sec media-btn" type="button" id="btn-photo" aria-label="Фото" title="Фото">📷</button>
        <button class="sec media-btn" type="button" id="btn-video" aria-label="Видео" title="Видео">🎥</button>
        <input class="hidden" type="file" id="photo-input" accept="image/*" capture="environment">
        <input class="hidden" type="file" id="video-input" accept="video/*" capture="environment">
        <button type="submit">Отправить</button>
      </div>
    </form>
    <div class="muted" id="chat-status" aria-live="polite"></div><div class="hidden" id="voice-status"></div>
  </section>
  <section class="card">
    <h2><span>Файлы (/sdcard)</span><button class="sec" type="button" id="refresh-btn">Обновить</button></h2>
    <div class="pathbar">
      <button class="sec" type="button" id="up-btn" style="padding:6px 10px;min-height:32px;font-size:12px">Вверх</button>
      <span id="cur-path">/sdcard</span>
    </div>
    <div class="row">
      <input type="file" id="file-input" multiple style="flex:1;min-width:170px">
      <button type="button" id="upload-btn">В Download</button>
    </div>
    <div class="progress" id="progress"><div id="progress-bar"></div></div>
    <div class="muted" id="status"></div>
    <div class="preview-box" id="preview"><span class="muted">Выбери фото, видео или аудио</span></div>
    <div class="files" id="files"></div>
  </section>
</main>
<main id="tab-call" class="hidden">
  <section class="card" style="grid-column:1 / -1;">
    <h2><span>Локальный звонок</span><span class="muted" id="rtc-state">idle</span></h2>
    <div class="row">
      <span class="muted">Комната</span>
      <input id="room-inp" type="text" value="lan-room" placeholder="Комната" style="width:160px">
      <button class="ok" type="button" id="btn-video-call">Видеозвонок</button>
      <button type="button" id="btn-audio-call">Аудиозвонок</button>
      <button class="sec" type="button" id="btn-mic">Мьют</button>
      <button class="sec" type="button" id="btn-spk">Звук: ВКЛ</button>
      <button class="warn" type="button" id="btn-stop">Завершить звонок</button>
    </div>
    <div class="videos" id="video-call-box">
      <div><div class="muted" style="margin-bottom:4px">Вы</div><video class="rtc" id="local-vid" autoplay playsinline muted></video></div>
      <div><div class="muted" style="margin-bottom:4px">Собеседник</div><video class="rtc" id="remote-vid" autoplay playsinline></video></div>
    </div>
    <div id="audio-call-box"><audio id="remote-audio" autoplay></audio></div>
    <div class="muted" id="rtc-err"></div>
  </section>
</main>
<script>
const $ = (id) => document.getElementById(id);
const senderEl = $("sender");
if (senderEl) {
  senderEl.value = localStorage.getItem("lan_sender") || "Планшет";
  senderEl.addEventListener("input", () => localStorage.setItem("lan_sender", senderEl.value.trim() || "Гость"));
}
if ($("host-chip")) $("host-chip").textContent = location.host;

function tickClock() {
  const d = new Date();
  if ($("clock")) $("clock").textContent = `${String(d.getHours()).padStart(2,"0")}:${String(d.getMinutes()).padStart(2,"0")}`;
}
tickClock();
setInterval(tickClock, 1000);

function esc(str) {
  return String(str).replace(/[&<>"']/g, (c) => ({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;"}[c]));
}

window.addEventListener("error", (e) => {
  if ($("conn-chip")) $("conn-chip").textContent = "JS err";
  if ($("status")) $("status").textContent = `JS: ${e.message} (line ${e.lineno || "?"})`;
  if ($("rtc-err")) $("rtc-err").textContent = `JS: ${e.message}`;
});

function setTab(t) {
  if ($("tab-btn-hub")) $("tab-btn-hub").classList.toggle("active", t === "hub");
  if ($("tab-btn-call")) $("tab-btn-call").classList.toggle("active", t === "call");
  if ($("tab-hub")) $("tab-hub").classList.toggle("hidden", t !== "hub");
  if ($("tab-call")) $("tab-call").classList.toggle("hidden", t !== "call");
  if (t === "call") playRemoteOutput();
}
if ($("tab-btn-hub")) $("tab-btn-hub").addEventListener("click", () => setTab("hub"));
if ($("tab-btn-call")) $("tab-btn-call").addEventListener("click", () => setTab("call"));

let currentDir = "";
let lastMsgSig = "";
let lastFilesSig = "";

function encodePath(relPath) {
  return String(relPath || "").split("/").filter(Boolean).map(encodeURIComponent).join("/");
}

function openDir(rel) {
  currentDir = rel || "";
  lastFilesSig = "";
  pollState();
}

// Forward vertical drags from card headers and controls to that card's list.
let forwardedTouch = null;
document.addEventListener("touchstart", (e) => {
  if (e.touches.length !== 1) { forwardedTouch = null; return; }
  const t = e.touches[0];
  const card = e.target.closest("#tab-hub .card");
  if (e.target.closest(".msgs,.files")) { forwardedTouch = null; return; }
  const hub = $("tab-hub");
  if (!hub || hub.classList.contains("hidden")) { forwardedTouch = null; return; }
  const cards = hub.querySelectorAll(".card");
  const targetCard = card || (cards.length > 1 && t.clientX > hub.getBoundingClientRect().left + hub.getBoundingClientRect().width / 2 ? cards[1] : cards[0]);
  const box = targetCard && targetCard.querySelector(".msgs, .files");
  forwardedTouch = box ? { box, y: t.clientY, moved: false } : null;
}, { passive: true });
document.addEventListener("touchmove", (e) => {
  if (!forwardedTouch || e.touches.length !== 1) return;
  const t = e.touches[0];
  const delta = forwardedTouch.y - t.clientY;
  if (!forwardedTouch.moved && Math.abs(delta) < 5) return;
  forwardedTouch.moved = true;
  e.preventDefault();
  forwardedTouch.box.scrollTop += delta;
  forwardedTouch.y = t.clientY;
}, { passive: false });
document.addEventListener("touchend", () => { forwardedTouch = null; }, { passive: true });
document.addEventListener("touchcancel", () => { forwardedTouch = null; }, { passive: true });

if ($("up-btn")) {
  $("up-btn").addEventListener("click", () => {
    if (!currentDir) return;
    const parts = currentDir.split("/").filter(Boolean);
    parts.pop();
    openDir(parts.join("/"));
  });
}

function showPreview(relPath, kind) {
  const url = `/files/${encodePath(relPath)}?inline=1`;
  if (!$("preview")) return;
  if (kind === "image") $("preview").innerHTML = `<img src="${url}" alt="">`;
  else if (kind === "video") $("preview").innerHTML = `<video src="${url}" controls autoplay playsinline></video>`;
  else if (kind === "audio") $("preview").innerHTML = `<audio src="${url}" controls autoplay></audio>`;
  else $("preview").innerHTML = `<span class="muted">Предпросмотр недоступен.</span>`;
}

function renderMessage(m) {
  const head = `<div class="msg-head"><span class="msg-author">${esc(m.author)}</span><span>${esc(m.time)}</span></div>`;
  if (m.voice_path) {
    const url = `/files/${encodePath(m.voice_path)}?inline=1`;
    const dur = m.duration || "0:00";
    return `<div class="msg">${head}<audio class="msg-media" src="${url}" controls preload="metadata"></audio><div class="muted">${esc(dur)}</div></div>`;
  }
  if (m.media_path && m.media_kind === "image") {
    const url = `/files/${encodePath(m.media_path)}?inline=1`;
    return `<div class="msg">${head}<img class="msg-media chat-image" src="${url}" loading="lazy" alt="Фото"></div>`;
  }
  if (m.media_path && m.media_kind === "video") {
    const url = `/files/${encodePath(m.media_path)}?inline=1`;
    return `<div class="msg">${head}<video class="msg-media" src="${url}" controls playsinline preload="metadata"></video></div>`;
  }
  return `<div class="msg">${head}<div class="msg-body">${esc(m.text || "")}</div></div>`;
}

function openLightbox(src) {
  const box = document.createElement("div");
  box.className = "lightbox";
  box.innerHTML = `<button class="lightbox-close" type="button" aria-label="Закрыть">Закрыть</button><img src="${src}" alt="Фото">`;
  const close = () => { box.remove(); document.removeEventListener("keydown", onKey); };
  const onKey = (e) => { if (e.key === "Escape") close(); };
  box.addEventListener("click", (e) => { if (e.target === box || e.target.closest(".lightbox-close")) close(); });
  document.addEventListener("keydown", onKey);
  document.body.appendChild(box);
}

async function pollState() {
  try {
    const r = await fetch(`/api/state?dir=${encodeURIComponent(currentDir)}`, { cache: "no-store" });
    if (!r.ok) throw new Error(`HTTP ${r.status}`);
    const data = await r.json();
    currentDir = data.dir || "";
    if ($("cur-path")) $("cur-path").textContent = currentDir ? `/sdcard/${currentDir}` : "/sdcard";
    if ($("conn-chip")) $("conn-chip").textContent = "HTTPS LAN";
    if ($("msg-count")) $("msg-count").textContent = `${data.messages.length} сообщ.`;

    const msgSig = JSON.stringify(data.messages);
    if (msgSig !== lastMsgSig && $("msgs")) {
      lastMsgSig = msgSig;
      const box = $("msgs");
      const nearBottom = box.scrollTop + box.clientHeight >= box.scrollHeight - 40;
      box.innerHTML = data.messages.map(renderMessage).join("") || '<div class="muted">Сообщений пока нет.</div>';
      box.querySelectorAll(".chat-image").forEach((img) => img.addEventListener("click", () => openLightbox(img.src)));
      if (nearBottom) box.scrollTop = box.scrollHeight;
    }

    const filesSig = JSON.stringify(data.files);
    if (filesSig !== lastFilesSig && $("files")) {
      lastFilesSig = filesSig;
      $("files").innerHTML = data.files.map((f) => {
        const enc = encodePath(f.path);
        if (f.is_dir) {
          return `<div class="file-item"><div><div style="font-weight:700;font-size:14px">📁 ${esc(f.name)}</div><div class="muted">Папка</div></div><div class="actions"><button class="sec dir-open-btn" type="button" data-dir="${esc(f.path)}">Открыть</button></div></div>`;
        }
        const prev = (f.kind === "image" || f.kind === "video" || f.kind === "audio")
          ? `<button class="sec prev-btn" type="button" data-path="${esc(f.path)}" data-kind="${esc(f.kind)}">Смотреть</button>`
          : "";
        return `<div class="file-item"><div><div style="font-weight:700;font-size:14px;word-break:break-all">${esc(f.name)}</div><div class="muted">${esc(f.size_human)}</div></div><div class="actions">${prev}<a style="background:var(--accent-2);color:#07150c;font-weight:700" href="/files/${enc}" download>Скачать</a></div></div>`;
      }).join("") || '<div class="muted">Папка пуста.</div>';
    }
  } catch (err) {
    if ($("conn-chip")) $("conn-chip").textContent = "Нет связи";
    if ($("status")) $("status").textContent = `pollState: ${err.message || err}`;
  }
}

if ($("files")) {
  $("files").addEventListener("click", (e) => {
    const dirBtn = e.target.closest(".dir-open-btn");
    if (dirBtn) { openDir(dirBtn.dataset.dir || ""); return; }
    const prevBtn = e.target.closest(".prev-btn");
    if (prevBtn) showPreview(prevBtn.dataset.path || "", prevBtn.dataset.kind || "");
  });
}

if ($("msg-form")) {
  $("msg-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    const text = ($("msg-text").value || "").trim();
    if (!text) return;
    const input = $("msg-text");
    const submit = e.submitter || $("msg-form").querySelector('[type="submit"]');
    if (submit) submit.disabled = true;
    if ($("chat-status")) $("chat-status").textContent = "Отправка...";
    try {
      const response = await fetch("/api/msg", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ author: ((senderEl && senderEl.value) || "Гость").trim().slice(0, 24), text })
      });
      const responseText = await response.text();
      let result = {};
      try { result = responseText ? JSON.parse(responseText) : {}; } catch {}
      if (!response.ok) throw new Error(result.error || responseText || `HTTP ${response.status}`);
      if (result.ok !== true) throw new Error(result.error || "Сервер не принял сообщение");
      input.value = "";
      lastMsgSig = "";
      await pollState();
      if ($("chat-status")) $("chat-status").textContent = "";
    } catch (err) {
      if ($("chat-status")) $("chat-status").textContent = `Не отправлено: ${err.message || err}`;
    } finally {
      if (submit) submit.disabled = false;
    }
  });
}

async function sendChatMedia(file, kind) {
  if (!file) return;
  const fd = new FormData();
  fd.append("author", ((senderEl && senderEl.value) || "Гость").trim().slice(0, 24));
  fd.append("kind", kind);
  fd.append("file", file, file.name || `${kind}_${Date.now()}`);
  if ($("chat-status")) $("chat-status").textContent = "Отправка...";
  try {
    const r = await fetch("/api/chat-media", { method: "POST", body: fd });
    if (!r.ok) throw new Error(`HTTP ${r.status}`);
    lastMsgSig = "";
    await pollState();
    if ($("chat-status")) $("chat-status").textContent = "";
  } catch (err) { if ($("chat-status")) $("chat-status").textContent = `Не отправлено: ${err.message || err}`; }
}
if ($("btn-photo")) $("btn-photo").addEventListener("click", () => $("photo-input").click());
if ($("btn-video")) $("btn-video").addEventListener("click", () => $("video-input").click());
for (const [inputId, kind] of [["photo-input", "image"], ["video-input", "video"]]) {
  if ($(inputId)) $(inputId).addEventListener("change", (e) => {
    const file = e.target.files && e.target.files[0];
    if (file) sendChatMedia(file, kind);
    e.target.value = "";
  });
}

let mediaRec = null, voiceChunks = [], voiceStream = null, recStartedAt = 0;
async function requestMediaWithAudioFallback(constraints, label) {
  const first = { ...constraints, audio: constraints.audio ? true : constraints.audio };
  try { return await navigator.mediaDevices.getUserMedia(first); }
  catch (err) {
    if (err && err.name === "NotReadableError" && constraints.audio) {
      try {
        const devices = await navigator.mediaDevices.enumerateDevices();
        console.warn(`${label}: audio source unavailable; inputs:`, devices.filter((d) => d.kind === "audioinput").map((d) => ({ deviceId: d.deviceId, label: d.label })));
      } catch (deviceError) { console.warn(`${label}: could not enumerate audio inputs`, deviceError); }
      return navigator.mediaDevices.getUserMedia({ ...constraints, audio: { echoCancellation: false, noiseSuppression: false, autoGainControl: false } });
    }
    throw err;
  }
}
function stopVoiceTracks() {
  if (voiceStream) { voiceStream.getTracks().forEach((track) => track.stop()); voiceStream = null; }
}
async function stopVoiceBeforeCall() {
  if (!mediaRec || mediaRec.state !== "recording") { stopVoiceTracks(); return; }
  const stopped = new Promise((resolve) => mediaRec.addEventListener("stop", resolve, { once: true }));
  mediaRec.stop();
  await stopped;
}
if ($("btn-voice-rec")) {
  $("btn-voice-rec").addEventListener("click", async () => {
    if (mediaRec && mediaRec.state === "recording") { mediaRec.stop(); return; }
    if ($("chat-status")) $("chat-status").textContent = "Запрашиваю микрофон...";
    try {
      const sharedAudioTrack = localStream && localStream.getAudioTracks().find((track) => track.readyState === "live");
      voiceStream = sharedAudioTrack ? new MediaStream([sharedAudioTrack.clone()]) : await requestMediaWithAudioFallback({ audio: true }, "Voice recording");
      const mime = MediaRecorder.isTypeSupported("audio/webm;codecs=opus") ? "audio/webm;codecs=opus" : (MediaRecorder.isTypeSupported("audio/mp4") ? "audio/mp4" : "");
      mediaRec = mime ? new MediaRecorder(voiceStream, { mimeType: mime }) : new MediaRecorder(voiceStream);
      voiceChunks = [];
      recStartedAt = Date.now();
      mediaRec.ondataavailable = (e) => { if (e.data && e.data.size > 0) voiceChunks.push(e.data); };
      mediaRec.onstop = async () => {
        stopVoiceTracks();
        $("btn-voice-rec").classList.remove("rec");
        $("btn-voice-rec").textContent = "🎙";
        const sec = Math.max(1, Math.round((Date.now() - recStartedAt) / 1000));
        const dur = `${String(Math.floor(sec / 60)).padStart(2, "0")}:${String(sec % 60).padStart(2, "0")}`;
        const blob = new Blob(voiceChunks, { type: mediaRec.mimeType || "audio/webm" });
        if (blob.size < 200) { if ($("chat-status")) $("chat-status").textContent = "Запись слишком короткая."; return; }
        const fd = new FormData();
        const ext = blob.type.includes("mp4") ? "m4a" : "webm";
        fd.append("author", ((senderEl && senderEl.value) || "Гость").trim().slice(0, 24));
        fd.append("duration", dur);
        fd.append("file", blob, `voice_${Date.now()}.${ext}`);
        if ($("chat-status")) $("chat-status").textContent = "Отправка...";
        const r = await fetch("/api/voice", { method: "POST", body: fd });
        if ($("chat-status")) $("chat-status").textContent = r.ok ? "" : `Ошибка ${r.status}`;
        lastMsgSig = "";
        pollState();
      };
      mediaRec.start();
      $("btn-voice-rec").classList.add("rec");
      $("btn-voice-rec").textContent = "⏹";
      if ($("chat-status")) $("chat-status").textContent = "Идёт запись... Нажмите стоп для отправки.";
    } catch (err) {
      stopVoiceTracks();
      if ($("chat-status")) $("chat-status").textContent = `Запись: ${err.name || ""} ${err.message || err}`;
    }
  });
}

if ($("upload-btn")) {
  $("upload-btn").addEventListener("click", () => {
    const files = Array.from(($("file-input") && $("file-input").files) || []);
    if (!files.length) return;
    const fd = new FormData();
    files.forEach((f) => fd.append("files", f, f.name));
    const xhr = new XMLHttpRequest();
    xhr.open("POST", "/api/upload");
    if ($("progress")) { $("progress").style.display = "block"; $("progress-bar").style.width = "0%"; }
    xhr.upload.onprogress = (e) => {
      if (e.lengthComputable) {
        const pct = Math.round((e.loaded / e.total) * 100);
        if ($("progress-bar")) $("progress-bar").style.width = pct + "%";
        if ($("status")) $("status").textContent = `Загрузка: ${pct}%`;
      }
    };
    xhr.onload = () => {
      if ($("status")) $("status").textContent = xhr.status < 300 ? "Сохранено в /sdcard/Download." : `Ошибка ${xhr.status}`;
      if ($("file-input")) $("file-input").value = "";
      setTimeout(() => { if ($("progress")) $("progress").style.display = "none"; }, 1000);
      lastFilesSig = "";
      lastMsgSig = "";
      pollState();
    };
    xhr.send(fd);
  });
}
if ($("refresh-btn")) $("refresh-btn").addEventListener("click", () => { lastFilesSig = ""; pollState(); });

const clientId = Math.random().toString(36).slice(2, 10);
let pc = null, localStream = null, lastSigId = 0, micEnabled = true, spkEnabled = true, callMode = "audio";
const pendingIce = [];

function applyCallModeUI(mode) {
  callMode = mode;
  const isVideo = mode === "video";
  if ($("video-call-box")) $("video-call-box").classList.toggle("hidden", !isVideo);
  if ($("audio-call-box")) $("audio-call-box").classList.toggle("hidden", isVideo);
}
function playRemoteOutput() {
  const ra = $("remote-audio"), rv = $("remote-vid");
  if (ra && ra.srcObject) { ra.muted = !spkEnabled; ra.play().catch(() => {}); }
  if (rv && rv.srcObject) { rv.muted = true; rv.play().catch(() => {}); }
}
async function sendSig(payload) {
  await fetch("/api/signal", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ room: (($("room-inp") && $("room-inp").value) || "lan-room").trim(), from: clientId, mode: callMode, payload })
  });
}
function attachLocalTracks(peer) {
  if (!localStream) return;
  const senders = peer.getSenders().map((x) => x.track).filter(Boolean);
  localStream.getTracks().forEach((t) => { if (!senders.includes(t)) peer.addTrack(t, localStream); });
}
function ensurePC() {
  if (pc) { attachLocalTracks(pc); return pc; }
  pc = new RTCPeerConnection({ iceServers: [] });
  attachLocalTracks(pc);
  pc.onicecandidate = (e) => { if (e.candidate) sendSig({ candidate: e.candidate }); };
  pc.ontrack = (e) => {
    const stream = e.streams[0] || new MediaStream([e.track]);
    const ra = $("remote-audio"), rv = $("remote-vid");
    if (ra) { ra.srcObject = stream; ra.muted = !spkEnabled; ra.play().catch(() => {}); }
    if (callMode === "video" && rv) { rv.srcObject = stream; rv.muted = true; rv.play().catch(() => {}); }
    if ($("rtc-state")) $("rtc-state").textContent = "connected";
  };
  pc.oniceconnectionstatechange = () => { if ($("rtc-state")) $("rtc-state").textContent = `ice:${pc.iceConnectionState}`; };
  pc.onconnectionstatechange = () => { if ($("rtc-state")) $("rtc-state").textContent = pc.connectionState; };
  return pc;
}
async function startCall(mode) {
  if ($("rtc-err")) $("rtc-err").textContent = "";
  applyCallModeUI(mode);
  if (pc) { pc.close(); pc = null; }
  if (localStream) { localStream.getTracks().forEach((t) => t.stop()); localStream = null; }
  try {
    await stopVoiceBeforeCall();
    const constraints = mode === "video" ? { video: { facingMode: "user" }, audio: true } : { video: false, audio: true };
    localStream = await requestMediaWithAudioFallback(constraints, "WebRTC call");
    if (mode === "video" && $("local-vid")) { $("local-vid").srcObject = localStream; $("local-vid").play().catch(() => {}); }
    const peer = ensurePC();
    const offer = await peer.createOffer({ offerToReceiveAudio: true, offerToReceiveVideo: mode === "video" });
    await peer.setLocalDescription(offer);
    await sendSig({ sdp: peer.localDescription, callMode: mode });
    if ($("rtc-state")) $("rtc-state").textContent = mode === "video" ? "video offering..." : "audio offering...";
  } catch (err) {
    if (localStream) { localStream.getTracks().forEach((track) => track.stop()); localStream = null; }
    if ($("rtc-err")) $("rtc-err").textContent = `Медиа: ${err.name || ""} ${err.message || err}`;
  }
}
if ($("btn-audio-call")) $("btn-audio-call").addEventListener("click", () => startCall("audio"));
if ($("btn-video-call")) $("btn-video-call").addEventListener("click", () => startCall("video"));
if ($("btn-mic")) $("btn-mic").addEventListener("click", () => {
  micEnabled = !micEnabled;
  if (localStream) localStream.getAudioTracks().forEach((t) => { t.enabled = micEnabled; });
  $("btn-mic").textContent = `Микрофон: ${micEnabled ? "ВКЛ" : "ВЫКЛ"}`;
});
if ($("btn-spk")) $("btn-spk").addEventListener("click", () => {
  spkEnabled = !spkEnabled;
  const ra = $("remote-audio");
  if (ra) { ra.muted = !spkEnabled; if (spkEnabled) ra.play().catch(() => {}); }
  $("btn-spk").textContent = `Звук собеседника: ${spkEnabled ? "ВКЛ" : "ВЫКЛ"}`;
});
if ($("btn-stop")) $("btn-stop").addEventListener("click", () => {
  if (pc) { pc.close(); pc = null; }
  if (localStream) { localStream.getTracks().forEach((t) => t.stop()); localStream = null; }
  if ($("local-vid")) $("local-vid").srcObject = null;
  if ($("remote-vid")) $("remote-vid").srcObject = null;
  if ($("remote-audio")) $("remote-audio").srcObject = null;
  if ($("rtc-state")) $("rtc-state").textContent = "stopped";
});

async function pollSignals() {
  try {
    const room = encodeURIComponent((($("room-inp") && $("room-inp").value) || "lan-room").trim());
    const r = await fetch(`/api/signal?room=${room}&after=${lastSigId}`, { cache: "no-store" });
    if (!r.ok) return;
    const items = await r.json();
    for (const it of items) {
      lastSigId = Math.max(lastSigId, it.id);
      if (it.from === clientId) continue;
      const p = it.payload || {};
      if (p.callMode && (!pc || pc.signalingState === "stable")) {
        applyCallModeUI(p.callMode);
        if (!localStream) {
          try {
            await stopVoiceBeforeCall();
            const constraints = p.callMode === "video" ? { video: { facingMode: "user" }, audio: true } : { video: false, audio: true };
            localStream = await requestMediaWithAudioFallback(constraints, "Incoming WebRTC call");
            if (p.callMode === "video" && $("local-vid")) { $("local-vid").srcObject = localStream; $("local-vid").play().catch(() => {}); }
          } catch (err) {
            if (localStream) { localStream.getTracks().forEach((track) => track.stop()); localStream = null; }
            if ($("rtc-err")) $("rtc-err").textContent = `Входящий медиа-запрос: ${err.name || ""} ${err.message || err}`;
          }
        }
      }
      let peer = ensurePC();
      if (p.sdp) {
        if (p.sdp.type === "offer" && peer.signalingState !== "stable") {
          if (clientId < it.from) { pc.close(); pc = null; peer = ensurePC(); }
          else continue;
        }
        await peer.setRemoteDescription(new RTCSessionDescription(p.sdp));
        while (pendingIce.length) {
          try { await peer.addIceCandidate(new RTCIceCandidate(pendingIce.shift())); } catch {}
        }
        if (p.sdp.type === "offer") {
          const ans = await peer.createAnswer();
          await peer.setLocalDescription(ans);
          await sendSig({ sdp: peer.localDescription });
          if ($("rtc-state")) $("rtc-state").textContent = "answered";
        }
      } else if (p.candidate) {
        if (peer.remoteDescription) {
          try { await peer.addIceCandidate(new RTCIceCandidate(p.candidate)); } catch {}
        } else {
          pendingIce.push(p.candidate);
        }
      }
    }
  } catch {}
}

function renderSystemEvent(evt){const box=$("msgs");if(!box||!evt||typeof evt.text!=="string")return;const node=document.createElement("div");node.className="msg system";node.textContent=evt.text;box.appendChild(node)} async function initNewDeviceFlow(){try{const response=await fetch("/api/state",{cache:"no-store"});if(!response.ok)return;const state=await response.json();if(state.device?.is_new!==true)return;const hubTab=$("tab-btn-hub")||$("tab-hub")||document.querySelector('[data-tab="hub"]');if(hubTab&&typeof hubTab.click==="function")hubTab.click();const log=$("chatLog")||$("chat-log")||$("msgs");if(log)log.scrollTop=log.scrollHeight;const welcome=$("welcome-overlay")||$("welcome-screen");if(welcome)welcome.hidden=true;await pollState();const currentLog=$("chatLog")||$("chat-log")||$("msgs");for(const evt of(Array.isArray(state.systemEvents)?state.systemEvents:[]))renderSystemEvent(evt);if(currentLog)currentLog.scrollTop=currentLog.scrollHeight}catch(error){console.warn("New device flow unavailable",error)}} initNewDeviceFlow().finally(()=>{pollState();setInterval(pollState,2000);setInterval(pollSignals,1000)});
</script>
</body>
</html>
"""

class HubHandler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, fmt, *args):
        print(f"[LAN] {self.address_string()} - " + (fmt % args))
    def _send_bytes(self, code: int, ctype: str, payload: bytes, extra_headers=None):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(payload)))
        self.send_header("Cache-Control", "no-store")
        for name, value in (extra_headers or []):
            self.send_header(name, value)
        self.end_headers()
        self.wfile.write(payload)
    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        path, qs = parsed.path, urllib.parse.parse_qs(parsed.query)
        if path in ("/", "/index.html"):
            self._send_bytes(200, "text/html; charset=utf-8", HTML_PAGE.encode("utf-8"))
            return
        if path == "/api/state":
            req_dir = qs.get("dir", [""])[0]
            clean_dir, entries = list_dir_entries(req_dir)
            with LOCK:
                msgs = list(MESSAGES[-300:])
            self._send_state_response(clean_dir, entries, msgs, qs)
            return
        if path == "/api/signal":
            room = (qs.get("room", ["lan-room"])[0] or "lan-room")[:64]
            after = int((qs.get("after", ["0"])[0] or "0"))
            with LOCK:
                items = [s for s in SIGNALS if s["room"] == room and s["id"] > after]
            self._send_bytes(200, "application/json; charset=utf-8", json.dumps(items).encode("utf-8"))
            return
        if path.startswith("/files/"):
            rel = urllib.parse.unquote(path[len("/files/"):])
            full, _ = resolve_sdcard_path(rel)
            base = os.path.realpath(MEDIA_ROOT)
            if not full or full == base or not os.path.isfile(full):
                self._send_bytes(404, "text/plain; charset=utf-8", b"Not found")
                return
            safe_name = os.path.basename(full)
            ext = os.path.splitext(safe_name)[1].lower()
            inline = qs.get("inline", ["0"])[0] == "1"
            ctype = MIME_MAP.get(ext, "application/octet-stream") if inline else "application/octet-stream"
            size = os.path.getsize(full)
            disp = "inline" if (inline and ctype != "application/octet-stream") else f"attachment; filename*=UTF-8''{urllib.parse.quote(safe_name)}"
            self.send_response(200)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(size))
            self.send_header("Content-Disposition", disp)
            self.end_headers()
            with open(full, "rb") as f:
                while True:
                    chunk = f.read(65536)
                    if not chunk:
                        break
                    self.wfile.write(chunk)
            return
        self._send_bytes(404, "text/plain; charset=utf-8", b"Not found")
    def do_POST(self):
        parsed = urllib.parse.urlparse(self.path)
        path = parsed.path
        length = int(self.headers.get("Content-Length", "0") or "0")
        if length < 0 or length > MAX_UPLOAD_BYTES * 2:
            self._send_bytes(413, "application/json; charset=utf-8", b'{"ok":false}')
            return
        body = self.rfile.read(length)
        if path == "/api/msg":
            try:
                data = json.loads(body.decode("utf-8", errors="replace"))
            except json.JSONDecodeError:
                self._send_bytes(400, "application/json; charset=utf-8", b'{"ok":false}')
                return
            text = str(data.get("text", "")).strip()
            if not text:
                self._send_bytes(400, "application/json; charset=utf-8", b'{"ok":false}')
                return
            author = str(data.get("author", "Гость")).strip()[:24] or "Гость"
            with LOCK:
                MESSAGES.append({"author": author, "text": text[:2000], "time": time.strftime("%H:%M:%S")})
                if len(MESSAGES) > 300:
                    del MESSAGES[:-300]
            self._send_bytes(200, "application/json; charset=utf-8", b'{"ok":true}')
            return
        if path == "/api/signal":
            global SIG_SEQ
            try:
                data = json.loads(body.decode("utf-8", errors="replace"))
            except json.JSONDecodeError:
                self._send_bytes(400, "application/json; charset=utf-8", b'{"ok":false}')
                return
            room = str(data.get("room", "lan-room")).strip()[:64] or "lan-room"
            sender = str(data.get("from", "")).strip()[:32]
            payload = data.get("payload")
            if isinstance(payload, dict):
                with LOCK:
                    SIG_SEQ += 1
                    SIGNALS.append({"id": SIG_SEQ, "room": room, "from": sender, "payload": payload})
                    if len(SIGNALS) > 500:
                        del SIGNALS[:-500]
            self._send_bytes(200, "application/json; charset=utf-8", b'{"ok":true}')
            return
        if path == "/api/upload":
            ctype = self.headers.get("Content-Type", "")
            if "multipart/form-data" not in ctype:
                self._send_bytes(400, "application/json; charset=utf-8", b'{"ok":false}')
                return
            _, files = parse_multipart(ctype, body)
            saved = []
            os.makedirs(UPLOAD_DIR, exist_ok=True)
            for _, fname, payload in files:
                if len(payload) > MAX_UPLOAD_BYTES:
                    continue
                target = os.path.join(UPLOAD_DIR, fname)
                if os.path.exists(target):
                    stem, ext = os.path.splitext(fname)
                    fname = f"{stem}_{int(time.time())}{ext}"
                    target = os.path.join(UPLOAD_DIR, fname)
                with open(target, "wb") as f:
                    f.write(payload)
                saved.append(fname)
            self._send_bytes(200, "application/json; charset=utf-8", json.dumps({"ok": True, "saved": saved}, ensure_ascii=False).encode("utf-8"))
            return
        if path in ("/api/chat-media", "/api/voice"):
            ctype = self.headers.get("Content-Type", "")
            if "multipart/form-data" not in ctype:
                self._send_bytes(400, "application/json; charset=utf-8", b'{"ok":false,"error":"multipart required"}')
                return
            fields, files = parse_multipart(ctype, body)
            uploads = [item for item in files if item[0] == "file"]
            if not uploads:
                self._send_bytes(400, "application/json; charset=utf-8", b'{"ok":false,"error":"file required"}')
                return
            _, original_name, payload = uploads[0]
            if not payload or len(payload) > MAX_UPLOAD_BYTES:
                self._send_bytes(413 if len(payload) > MAX_UPLOAD_BYTES else 400, "application/json; charset=utf-8", b'{"ok":false}')
                return
            author = fields.get("author", "Гость").strip()[:24] or "Гость"
            ext = os.path.splitext(original_name)[1].lower()
            if path == "/api/chat-media":
                kind = fields.get("kind", "")
                allowed = IMAGE_EXTS if kind == "image" else VIDEO_EXTS if kind == "video" else set()
                if not allowed or ext not in allowed:
                    self._send_bytes(400, "application/json; charset=utf-8", b'{"ok":false,"error":"invalid media kind"}')
                    return
                save_dir = "/sdcard/Download/ChatMedia"
                unique_name = f"{kind}_{int(time.time() * 1000)}_{uuid.uuid4().hex[:10]}{ext}"
            else:
                if ext not in {".webm", ".m4a", ".mp3", ".ogg", ".wav", ".aac"}:
                    self._send_bytes(400, "application/json; charset=utf-8", b'{"ok":false,"error":"invalid audio type"}')
                    return
                kind = "voice"
                save_dir = "/sdcard/Download/Voice"
                unique_name = f"voice_{int(time.time() * 1000)}_{uuid.uuid4().hex[:10]}{ext}"
            os.makedirs(save_dir, exist_ok=True)
            full_path = os.path.join(save_dir, unique_name)
            with open(full_path, "wb") as f:
                f.write(payload)
            rel_path = os.path.relpath(full_path, MEDIA_ROOT).replace("\\", "/")
            message = {"author": author, "time": time.strftime("%H:%M:%S")}
            if path == "/api/chat-media":
                message.update({"media_path": rel_path, "media_kind": kind})
            else:
                duration = fields.get("duration", "0:00")[:12]
                message.update({"voice_path": rel_path, "duration": duration})
            with LOCK:
                MESSAGES.append(message)
                if len(MESSAGES) > 300:
                    del MESSAGES[:-300]
            self._send_bytes(200, "application/json; charset=utf-8", json.dumps({"ok": True}, ensure_ascii=False).encode("utf-8"))
            return
        self._send_bytes(404, "application/json; charset=utf-8", b'{"ok":false}')


    def _send_state_response(self, clean_dir, entries, msgs, qs):
        device_id = None
        for item in self.headers.get("Cookie", "").split(";"):
            key, sep, value = item.strip().partition("=")
            if sep and key == "device_id" and value:
                device_id = value[:128]
                break
        if not device_id:
            device_id = (self.headers.get("X-Device-Id", "").strip() or qs.get("device_id", [""])[0].strip())[:128] or None
        if device_id and (not device_id.isascii() or not all(ch.isalnum() or ch in "._-" for ch in device_id)):
            device_id = None
        set_cookie = not bool(device_id)
        if set_cookie:
            device_id = str(uuid.uuid4())
        devices_file = "/sdcard/Download/.lanhub/devices.json"
        with LOCK:
            try:
                os.makedirs(os.path.dirname(devices_file), exist_ok=True)
                with open(devices_file, "r", encoding="utf-8") as f:
                    devices = json.load(f)
                if not isinstance(devices, dict):
                    devices = {}
            except (OSError, ValueError, TypeError):
                devices = {}
            is_new = device_id not in devices
            system_events = []
            if is_new:
                devices[device_id] = {"first_seen": int(time.time() * 1000)}
                tmp_file = devices_file + ".tmp"
                try:
                    with open(tmp_file, "w", encoding="utf-8") as f:
                        json.dump(devices, f, ensure_ascii=False)
                    os.replace(tmp_file, devices_file)
                except OSError:
                    try:
                        os.unlink(tmp_file)
                    except OSError:
                        pass
                system_events = [{"id": "sys-" + str(uuid.uuid4()), "type": "system", "text": "Новое устройство подключено", "ts": int(time.time() * 1000)}]
        response = {"dir": clean_dir, "messages": msgs, "files": entries,
                    "device": {"is_new": is_new, "id": device_id}, "systemEvents": system_events}
        headers = [("Set-Cookie", f"device_id={device_id}; Path=/; SameSite=Lax; Max-Age=31536000")] if set_cookie else []
        self._send_bytes(200, "application/json; charset=utf-8", json.dumps(response, ensure_ascii=False).encode("utf-8"), headers)

class ReusableThreadingTCPServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    allow_reuse_address = True
    daemon_threads = True

if __name__ == "__main__":
    os.makedirs(UPLOAD_DIR, exist_ok=True)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(certfile=os.path.join(CERT_DIR, "cert.pem"), keyfile=os.path.join(CERT_DIR, "key.pem"))
    with ReusableThreadingTCPServer(("0.0.0.0", PORT), HubHandler) as srv:
        srv.socket = ctx.wrap_socket(srv.socket, server_side=True)
        print(f"LAN Hub HTTPS running on https://0.0.0.0:{PORT} -> {MEDIA_ROOT}")
        try:
            srv.serve_forever()
        except KeyboardInterrupt:
            print("\nStopped.")
