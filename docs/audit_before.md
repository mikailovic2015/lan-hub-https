# Аудит исходного `local_hub.py` до изменений

Файл аудита фиксирует состояние на момент начала работ. Базовый файл: `~/local_hub.py`.

## Маршруты и пути

- `334:   const url = `/files/${encodePath(relPath)}?inline=1`;`
- `345:     const url = `/files/${encodePath(m.voice_path)}?inline=1`;`
- `350:     const url = `/files/${encodePath(m.media_path)}?inline=1`;`
- `354:     const url = `/files/${encodePath(m.media_path)}?inline=1`;`
- `373:     const r = await fetch(`/api/state?dir=${encodeURIComponent(currentDir)}`, { cache: "no-store" });`
- `402:         return `<div class="file-item"><div><div style="font-weight:700;font-size:14px;word-break:break-all">${esc(f.name)}</div><div class="muted">${esc(f.size_human)}</div></div><div class="actions">${prev}<a style="background:var(--accent-2);color:#07150c;font-weight:700" href="/files/${enc}" download>Скачать</a></div></div>`;`
- `425:     await fetch("/api/msg", {`
- `444:     const r = await fetch("/api/chat-media", { method: "POST", body: fd });`
- `487:         const r = await fetch("/api/voice", { method: "POST", body: fd });`
- `509:     xhr.open("POST", "/api/upload");`
- `547:   await fetch("/api/signal", {`
- `619:     const r = await fetch(`/api/signal?room=${room}&after=${lastSigId}`, { cache: "no-store" });`
- `692:         if path == "/api/state":`
- `699:         if path == "/api/signal":`
- `706:         if path.startswith("/files/"):`
- `707:             rel = urllib.parse.unquote(path[len("/files/"):])`
- `740:         if path == "/api/msg":`
- `755:         if path == "/api/signal":`
- `773:         if path == "/api/upload":`
- `794:         if path in ("/api/chat-media", "/api/voice"):`
- `810:             if path == "/api/chat-media":`
- `831:             if path == "/api/chat-media":`

## Все ID в HTML_PAGE

- `audio-call-box`
- `btn-audio-call`
- `btn-mic`
- `btn-photo`
- `btn-spk`
- `btn-stop`
- `btn-video`
- `btn-video-call`
- `btn-voice-rec`
- `chat-status`
- `clock`
- `conn-chip`
- `cur-path`
- `file-input`
- `files`
- `host-chip`
- `local-vid`
- `msg-count`
- `msg-form`
- `msg-text`
- `msgs`
- `photo-input`
- `preview`
- `progress`
- `progress-bar`
- `refresh-btn`
- `remote-audio`
- `remote-vid`
- `room-inp`
- `rtc-err`
- `rtc-state`
- `sender`
- `status`
- `tab-btn-call`
- `tab-btn-hub`
- `tab-call`
- `tab-hub`
- `up-btn`
- `upload-btn`
- `video-call-box`
- `video-input`
- `voice-status`

## Фактические элементы управления

- `<button class="tab" id="tab-btn-call" type="button">` — Звонки (WebRTC)
- `<button class="ok" type="button" id="btn-video-call">` — Видеозвонок
- `<button type="button" id="btn-audio-call">` — Аудиозвонок
- `<button class="sec" type="button" id="btn-mic">` — Мьют
- `<button class="warn" type="button" id="btn-stop">` — Завершить звонок

## Чат и файлы: ID

- `btn-voice-rec`
- `cur-path`
- `file-input`
- `files`
- `msg-form`
- `msg-text`
- `msgs`
- `preview`
- `progress`
- `progress-bar`
- `refresh-btn`
- `sender`
- `status`
- `tab-btn-call`
- `tab-btn-hub`
- `tab-call`
- `tab-hub`
- `up-btn`
- `upload-btn`
- `voice-status`

## Привязки в скрипте

- `const $ = (id) => document.getElementById(id);`

## Функции рендера медиа

- `7: function renderMessage(...)`

В исходнике общий рендер сообщений — `renderMessage(m)`; специализированных функций `renderMedia`, `renderVoice`, `renderPhoto`, `renderVideo`, `renderFile` по заданному шаблону нет.

## Снимки для сравнений

Были сняты из исходного файла ID, маршруты, имена функций `renderMedia`/`renderVoice`/`renderPhoto`/`renderVideo`/`renderFile` и строки маршрутов `/api/voice`/`/api/chat-media`. Среда Termux не разрешила запись в `/tmp` (каталог доступен только системному пользователю `shell`), поэтому содержимое сохранено здесь вместо требуемых `/tmp/*_before.txt`.
