# LAN Hub HTTPS

Локальный чат, обмен файлами и WebRTC-звонки для устройств в одной сети. Сервер работает по HTTPS на порту `8080`; файлы обслуживаются из `/sdcard`.

## Требования

- Android/Termux с Python 3 и OpenSSL для запуска сервера.
- `termux-setup-storage`, чтобы Termux мог читать и писать `/sdcard`.
- Активный Wi-Fi или Ethernet с IPv4 адресом.
- Для APK: GitHub Actions. Локальная сборка в Termux не требуется.

## Быстрый старт

В Termux из каталога проекта:

```bash
pkg install python openssl iproute2
termux-setup-storage
bash scripts/start_termux.sh
```

Скрипт создаёт самоподписанный сертификат в `~/lan_cert`, проверяет Python и Bash синтаксис, затем запускает `local_hub.py`. Откройте напечатанный `https://<IPv4>:8080` на устройстве той же сети. Браузер покажет предупреждение о самоподписанном сертификате.

Проверить конфигурацию без запуска сервера:

```bash
bash scripts/start_termux.sh --check
```

Проверка требует активный IPv4 и уже созданный сертификат с этим IP в SAN. Для штатной остановки сервера используйте `Ctrl-C` в его Termux-сессии.

## Структура

| Путь | Назначение |
| --- | --- |
| `local_hub.py` | HTTPS сервер, чат, файлы, медиа и WebRTC signaling |
| `scripts/start_termux.sh` | сертификат, проверки и запуск/остановка Termux сервера |
| `android/` | Android экран подключения и foreground service, управляющий Termux |
| `docs/audit_before.md` | аудит ID, маршрутов и медиа-рендера до изменений |
| `.github/workflows/build-apk.yml` | сборка APK и публикация GitHub Release для тегов `v*` |

## Эндпоинты

| Путь | Метод | Контракт |
| --- | --- | --- |
| `/` | GET | HTML интерфейс |
| `/api/state` | GET | `dir`, `messages`, `files`; дополнительно `device` и `systemEvents` для нового устройства. `dir` — query-параметр относительно `/sdcard` |
| `/api/msg` | POST | JSON `{ "author": "...", "text": "..." }`; ответ `{ "ok": true }` |
| `/api/signal` | GET | Query `room`, `after`; выдаёт накопленные сигналы комнаты |
| `/api/signal` | POST | JSON `{ "room": "...", "from": "...", "payload": {...} }` |
| `/api/upload` | POST | multipart/form-data с полем `file`; сохраняет обычную загрузку в `/sdcard/Download` |
| `/api/voice` | POST | multipart/form-data: `author`, `duration`, `file`; сохраняет голосовое в `/sdcard/Download/Voice` и добавляет сообщение с `voice_path` и `duration` |
| `/api/chat-media` | POST | multipart/form-data: `author`, `kind` (`image` или `video`), `file`; сохраняет в `/sdcard/Download/ChatMedia` и добавляет сообщение с `media_path`/`media_kind` |
| `/files/<path>` | GET | Файл внутри `/sdcard`; `?inline=1` разрешает показ браузером для известных медиа MIME типов |

Пути файлов проверяются после canonicalization, поэтому `/files/` и файловый список не позволяют выйти за `/sdcard`.

## Android-приложение

Приложение использует путь B, Termux-subprocess. Сам Python сервер уже реализует существующие маршруты; APK вызывает его через официальный Termux `RUN_COMMAND`, затем опрашивает `https://127.0.0.1:8080/api/state` каждые 300 мс до 15 секунд. Статус `RUNNING` ставится только после HTTP 200. При отсутствии ответа отображается `ERROR` с последней причиной probe.

Перед первым запуском:

1. Установите Termux и Termux:API из одного совместимого источника сборки.
2. В Termux установите Python/OpenSSL и выполните `termux-setup-storage`.
3. В `~/.termux/termux.properties` добавьте `allow-external-apps = true`, затем выполните `termux-reload-settings`.
4. Положите этот репозиторий в `/data/data/com.termux/files/home`.
5. В приложении нажмите «Запустить сервер».

Путь запуска из APK — кнопка «Запустить сервер»: она выполняет `bash scripts/start_termux.sh` через Termux, после чего ждёт реальный HTTPS probe. «Остановить» просит Termux завершить процесс `local_hub.py`; статус меняется на `STOPPED`. «Открыть в браузере» открывает локальный URL. QR генерируется библиотекой ZXing внутри приложения без CDN. «Дать доступ к /sdcard» открывает системную настройку доступа приложения и показывает команду `termux-setup-storage`; доступ Termux настраивается отдельно в Termux.

## Ограничения Android

- Обычный LAN доступ работает между устройствами в одной Wi-Fi/Ethernet сети.
- Для доступа извне настройте проброс порта или VPN; сам сервер не настраивает маршрутизатор.
- APK управляет Termux, но не встраивает Python и не копирует серверный файл в приватное хранилище приложения. Termux должен быть установлен, настроен и иметь репозиторий в указанном каталоге.
- На Android 11+ доступ APK к общему хранилищу требует специального разрешения. Для самого сервера нужен отдельный доступ Termux через `termux-setup-storage`.
- После смены сети перезапустите сервер, чтобы сертификат содержал новый IPv4 адрес.

## Безопасность

Сертификат самоподписанный и хранится в `~/lan_cert/cert.pem` вместе с приватным `key.pem`. Браузер предупреждает о неизвестном издателе; перед продолжением проверьте адрес устройства и порт `8080`. Не публикуйте приватный ключ. Не открывайте порт в Интернет без VPN или дополнительной защиты.

## Сборка APK

Основная сборка выполняется GitHub Actions из `.github/workflows/build-apk.yml`. Workflow запускается при push в `main`, push тега `v*` и вручную через `workflow_dispatch`; публикует debug/release APK как artifact и создаёт GitHub Release для `v*`.

Если в окружении есть исполняемый `android/gradlew`, `ANDROID_HOME` и Java, можно запустить локально:

```bash
cd android
./gradlew :app:assembleDebug :app:assembleRelease
```

Если Android SDK/Java в Termux нет, сборка остаётся в GitHub Actions. Release variant собирается без подписи релизным ключом; для публикации в магазин настройте собственную подпись отдельно.

## Новое устройство

При первом запросе `/api/state` сервер читает cookie `device_id`; для отладки также принимает `X-Device-Id` или query `device_id`. Если ID неизвестен, сервер создаёт UUID, сохраняет его и ставит cookie на год. Только в этом первом ответе `device.is_new` равен `true`, а `systemEvents` содержит «Новое устройство подключено». Браузер автоматически открывает вкладку чата и добавляет строку в ленту. При следующих запросах с тем же cookie `is_new` равен `false`, `systemEvents` пуст. Событие не сохраняется в истории сообщений и не отправляется через `/api/msg`, `/api/voice` или `/api/chat-media`.

`device_id` идентифицирует профиль браузера через cookie; очистка cookie или приватное окно создаёт новое устройство.
