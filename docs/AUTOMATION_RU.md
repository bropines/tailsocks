# ⚡ Руководство по Интеграции с Tasker и Автосценариями

TailSocks поддерживает полнофункциональное фоновое управление через **Android Broadcast Intents**. Это позволяет полностью контролировать подключения, профили, Exit Nodes, прокси ByeDPI и режим TUN из приложений автоматизации, таких как **Tasker**, **MacroDroid**, **Automate** или через консоль **ADB**.

На Android 16+ те же операции доступны on-device ассистентам через **AppFunctions** (см. [Gemini / AppFunctions](#-gemini--appfunctions-android-16) ниже).

## Сетевые профили

В настройках фона откройте **Сетевые профили**. Добавьте профиль, выберите тип сети и отметьте доверенные выходные узлы в порядке предпочтения. Включите автовыбор для этого аккаунта. Внешняя автоматизация для этого не нужна.

Закреплённый профиль действует в любой сети. Без закрепления приоритет имеет точное имя Wi-Fi, затем тип подключения, затем правило для любой сети. Среди равных правил побеждает первое. Для чтения имени сети Android требуется точное местоположение. В фоне система может скрыть имя, тогда действуют общие правила. Одинаковое имя у двух точек доступа не подтверждает, что это одна и та же сеть.

Если узел недоступен не менее 20 секунд, приложение проверит резервный узел через Tailnet. Возврат на более приоритетный узел можно включить отдельно. Он должен оставаться доступным не менее минуты. Проверки идут во время обычного обновления статуса, поэтому переключение может занять больше времени.

Если ни один профиль не подошёл или все узлы недоступны, текущий выбор сохраняется. Пока включён автовыбор, автоматический переход на прямое соединение при отказе узла приостановлен. До первого выбора узла прямой трафик возможен даже при включённом Exit Kill Switch. Если нужна защита, заранее выберите узел, затем включите автовыбор. Ручной выбор узла, включая отключение, выключает автовыбор.

Журнал хранит до 50 последних решений для каждого аккаунта. В обычный экспорт настроек профили и журнал не входят. Полная зашифрованная копия включает их. Кнопка **Проверить выходной узел** запускает отдельную проверку TLS через локальный SOCKS5 до Cloudflare (1.1.1.1). Она не меняет маршрут. Неудача может означать, что заблокирован сам адрес проверки.

---

## 🔒 Безопасность и Защита Токеном

Автоматизация настраивается в приложении: **Настройки → Автоматизация и API**:

* **Разрешить внешнюю автоматизацию:** Главный переключатель. Когда он выключен, все broadcast-сообщения игнорируются, а все изменяющие AppFunctions возвращают ошибку.
* **Секретный токен (обязателен с версии 4.0.0):** Receiver экспортирован без permission, поэтому без токена любое установленное приложение могло остановить VPN или перенаправить трафик. С 4.0.0 receiver **отклоняет все intent-запросы, пока токен не задан**. Кнопка **Сгенерировать** создаёт токен, **Копировать** переносит его в приложение автоматизации.

Каждый intent должен содержать токен в одном из строковых extra (проверяются в этом порядке): **`secret`**, **`token`** или **`key`**. Сравнение выполняется за константное время; отсутствующее или неверное значение записывается в лог и отбрасывается. Токен нужен и для read-only действий, например `GET_STATUS`.

> Если токен пуст, в logcat появится `Automation intent rejected: no secret token configured`, и ничего не произойдёт. Задайте токен — отключить проверку нельзя.

---

## 🎯 Поддерживаемые Intent Команды

### Параметры Целевого Receiver
* **Имя пакета (Package):** `io.github.bropines.tailscaled`
* **Класс компонента (Component):** `io.github.bropines.tailscaled.core.TaskerReceiver` *(опционально; рекомендуется на Android 8+, где неявные broadcast не доставляются manifest-receiver'ам)*
* **Тип назначения:** Broadcast Receiver
* **Всегда добавляйте:** строковый extra `secret` (или `token` / `key`) с вашим токеном.

### Управляющие Действия (Actions)

| Action (Действие) | Короткий псевдоним | Extras / Параметры | Описание |
|-------------------|--------------------|--------------------|----------|
| `io.github.bropines.tailscaled.action.CONNECT` | `io.github.bropines.tailscaled.START` | — | Запускает фоновый демон и подключает TailSocks. |
| `io.github.bropines.tailscaled.action.DISCONNECT` | `io.github.bropines.tailscaled.STOP` | — | Отключает сеть и останавливает демон. Эквивалент ручного **Stop**: после него ничто не оживляет службу (см. [Поведение в фоне](#-поведение-в-фоне)). |
| `io.github.bropines.tailscaled.action.TOGGLE` | `io.github.bropines.tailscaled.TOGGLE` | — | Запускает, если остановлено; останавливает, если работает. |
| `io.github.bropines.tailscaled.action.RESTART` | `io.github.bropines.tailscaled.RESTART` | — | Перезапускает демон на месте. |
| `io.github.bropines.tailscaled.action.GET_STATUS` | `io.github.bropines.tailscaled.GET_STATUS` | — | Обновляет состояние виджетов / плитки. Итоговый broadcast `STATUS_CHANGED` не виден другим приложениям (см. ниже). |
| `io.github.bropines.tailscaled.action.SET_EXIT_NODE` | `io.github.bropines.tailscaled.SET_EXIT_NODE` | `exit_node` (String; псевдоним `exit_node_ip`). Tailscale IP узла, `best` — узел, который Tailscale рекомендует сейчас, или `none` / `disabled` / `off` для сброса. | Устанавливает Exit Node активного профиля и применяет его «на лету», если демон запущен. `best` выбирается один раз, требует запущенного демона и ничего не меняет, если рекомендации нет. |
| `io.github.bropines.tailscaled.action.SWITCH_ACCOUNT` | `io.github.bropines.tailscaled.SWITCH_ACCOUNT` | `account` (String; псевдонимы `account_id`, `account_name`). ID или имя профиля без учёта регистра. | Переключает активный профиль; демон перезапускается, если работал. Неизвестное имя пишется в лог и игнорируется. |
| `io.github.bropines.tailscaled.action.SET_BYEDPI` | `io.github.bropines.tailscaled.SET_BYEDPI` | `enabled` (Boolean, опционально), `flags` (String, опционально) | Включает/выключает обход ByeDPI и/или заменяет его флаги, затем повторно применяет настройки. |
| `io.github.bropines.tailscaled.action.SET_TUN` | `io.github.bropines.tailscaled.SET_TUN` | `enabled` (Boolean, обязателен) | Включает или выключает прозрачный TUN-режим и повторно применяет настройки. Для включения заранее разрешите VPN на устройстве и выключите Root Mode. Для отключения разрешение не требуется. Без extra `enabled` команда игнорируется. |

Длинная форма `…action.X` и короткий псевдоним объявлены в манифесте и работают одинаково.

---

## 📡 Автоматические Уведомления о Статусе (События)

При каждом изменении состояния TailSocks или при получении `GET_STATUS` приложение отправляет broadcast **`io.github.bropines.tailscaled.STATUS_CHANGED`** (псевдоним **`io.github.bropines.tailscaled.STATUS`**). Broadcast ограничен собственным пакетом приложения (`setPackage`), поэтому доставляется только виджетам и плитке быстрых настроек самого TailSocks; **сторонние приложения, например Tasker, получить его не могут**. `GET_STATUS`, соответственно, лишь обновляет встроенные виджеты. Чтобы прочитать состояние из другого приложения, используйте AppFunction `getStatus()` на Android 16+ (см. ниже). Для справки, extras внутреннего broadcast:

| Ключ Extra | Тип | Описание | Пример |
|------------|-----|----------|--------|
| `running` | Boolean | `true`, если демон запущен | `true` |
| `status` | String | Текст статуса | `"ACTIVE"`, `"STOPPED"`, `"STARTING"` |
| `account` | String | Имя активного профиля | `"Personal"` |
| `account_id` | String | ID активного профиля | `"acc_123456"` |
| `exit_node` | String | IP активного Exit Node | `"100.64.0.1"` |
| `tun_enabled` | Boolean | Состояние режима TUN VPN | `true` |
| `byedpi_enabled`| Boolean | Состояние прокси ByeDPI | `true` |

---

## 📱 Примеры Настройки Автоматизации

### 1. MacroDroid / Tasker
* **Тип отправки:** Broadcast Receiver
* **Action:** `io.github.bropines.tailscaled.action.CONNECT`
* **Package:** `io.github.bropines.tailscaled`
* **Class:** `io.github.bropines.tailscaled.core.TaskerReceiver`
* **Extra 1:** Ключ: `secret`, Значение: `YOUR_TOKEN`

### 2. Примеры Команд ADB

```bash
# Отключение (токен обязателен для каждого действия)
adb shell am broadcast -a io.github.bropines.tailscaled.action.DISCONNECT -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN

# Подключение
adb shell am broadcast -a io.github.bropines.tailscaled.action.CONNECT -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN

# Обновить виджеты / плитку (итоговый broadcast STATUS_CHANGED остаётся внутри приложения)
adb shell am broadcast -a io.github.bropines.tailscaled.action.GET_STATUS -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN

# Установка Exit Node / рекомендованный узел / сброс
adb shell am broadcast -a io.github.bropines.tailscaled.action.SET_EXIT_NODE -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN --es exit_node 100.64.0.1
adb shell am broadcast -a io.github.bropines.tailscaled.action.SET_EXIT_NODE -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN --es exit_node best
adb shell am broadcast -a io.github.bropines.tailscaled.action.SET_EXIT_NODE -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN --es exit_node none

# Переключение профиля
adb shell am broadcast -a io.github.bropines.tailscaled.action.SWITCH_ACCOUNT -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN --es account Work

# Переключение TUN / ByeDPI (boolean extras передаются через --ez)
adb shell am broadcast -a io.github.bropines.tailscaled.action.SET_TUN -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN --ez enabled true
adb shell am broadcast -a io.github.bropines.tailscaled.action.SET_BYEDPI -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN --ez enabled true --es flags "-o1 -a1 -r-5+se"
```

---

## 🔗 Ссылки на экраны (`tailsocks://`)

Ссылка `tailsocks://` открывает экран приложения и больше ничего не делает — токен не нужен, потому что ни одна ссылка не меняет настройки и ничего не запускает; это остаётся за действиями выше. `tailcat/add` только заполняет редактор нового подключения TailCat; сохраняет его пользователь.

| Ссылка | Открывает |
|---|---|
| `tailsocks://serve` | Serve & Funnel |
| `tailsocks://exitnode` | Выбор выходного узла на главном экране |
| `tailsocks://scan` | Сканер QR-кодов поверх главного экрана |
| `tailsocks://tailcat` | TailCat |
| `tailsocks://tailcat/add?cmd=<адрес или команда подключения>` | новое подключение TailCat, уже заполненное (`cmd` в URL-кодировке) |
| `tailsocks://logs?category=TAILCAT` | Логи на одной категории (`ALL`, `ERROR`, `CORE`, `TAILSCALE`, `TAILCAT`, …) |
| `tailsocks://settings/<раздел>` | Настройки на разделе: `appearance`, `account`, `tunnel`, `proxies`, `dns`, `bypass`, `sharing`, `background`, `backup`, `automation`, `diagnostics`, `advanced`; `theme` и `root` открывают тему и Root-режим там, где они находятся на этом устройстве |
| `tailsocks://settings/<раздел>/<строка>` | Настройки на одной строке раздела — она прокручивается в поле зрения и подсвечивается: `tunnel/mode_vpn`, `account/exit_node`, `background/autostart`, `appearance/language`, `bypass/byedpi`, … Имена строк — идентификаторы каталога настроек (`ui/SettingsCatalog.kt`); если строки сейчас нет на странице, откроется та, что её включает |
| `tailsocks://settings?q=<слова>` | Настройки с этими словами в строке поиска (в URL-кодировке): `tailsocks://settings?q=kill%20switch` |
| `tailsocks://peers`, `dns`, `netcheck`, `console`, `files`, `taildrive`, `permissions`, `licenses` | этот экран |

```bash
adb shell am start -a android.intent.action.VIEW -d 'tailsocks://logs?category=TAILCAT'
```

**Те же ссылки в QR-кодах.** Сканер QR-кодов приложения — в верхней панели главного экрана, в верхней панели TailCat, в его пустом списке и в редакторе подключения, или по `tailsocks://scan` — читает камеру или картинку из галереи. Прочитанная ссылка `tailsocks://` открывается ровно так, как если бы по ней нажали; адрес TailCat или команда подключения открывает редактор нового подключения, уже заполненный. У QR-кода TailCat (карточки или сервера, «Подключиться к этому телефону») две вкладки: **Ссылка** — `tailsocks://tailcat/add?cmd=…`, которую камера любого телефона откроет в TailSocks, — и **Команда**, строки `tailcat` для компьютера; сканер читает обе. Всё остальное только показывается, с кнопками «Копировать» и, для веб-адреса, «Открыть» — ничего из кода не выполняется без нажатия. Разрешение на камеру запрашивается, когда сканер открывается; галерее оно не нужно.

---

## 🔄 Поведение в фоне

За поведение соединения, когда приложение не на переднем плане, отвечают три настройки — все в **Настройки → Работа в фоне и разрешения**:

* **Автопереподключение** (по умолчанию выключено): перезапускает демон, если соединение не поднимается или обрывается. Перед перезапуском требуется три подряд неудачные проверки, ожидание входа пользователя сбоем не считается, а **число попыток** ограничивает перезапуски (0 = без ограничений, по умолчанию 3).
* **Восстанавливать службу в фоне** (по умолчанию включено): неточный будильник раз в 15 минут проверяет, что служба жива, пока пользователь хочет соединение, и запускает её снова после убийства в фоне (OEM task killers). На прошивках, запрещающих фоновый запуск, отказ пишется в лог — выдайте приложению разрешение на автозапуск.
* **Держать соединение активным** (по умолчанию выключено): держит частичную блокировку сна всю сессию, чтобы демон продолжал обслуживать keepalive WireGuard/DERP в глубоком сне. Стоит батареи. Запускать ли службу после перезагрузки, решает **Автозапуск при загрузке** на той же странице.

Два правила действуют независимо от этих переключателей:

* **Ручная остановка окончательна.** Остановка из приложения, уведомления, плитки быстрых настроек, broadcast `DISCONNECT` или AppFunction `disconnect` сбрасывает флаг «хочу работать» и снимает watchdog до начала любого teardown. Ни sticky-перезапуск, ни 15-минутный watchdog, ни автопереподключение не оживят службу после этого.
* **Смахивание приложения из «Недавних» сохраняет соединение.** Служба сама запрашивает свой перезапуск и заново ставит watchdog, так что удаление задачи не отключает вас.

---

## 🤖 Gemini / AppFunctions (Android 16+)

TailSocks регистрирует в системе **14 AppFunctions** (`android.app.appfunctions`), чтобы on-device ассистент вроде Gemini мог управлять приложением на естественном языке. Требуется **Android 16 (API 36) или новее**; на более старых версиях служба не запускается и ничего не индексируется. Регистрацию можно проверить командой `adb shell dumpsys app_function`.

Функции выполняются вне главного потока. **Все изменяющие функции подчиняются переключателю «Разрешить внешнюю автоматизацию»** — при выключенном переключателе они возвращают `success = false` и сообщение *"External automation is disabled in TailSocks settings."* Read-only функции отвечают всегда. Broadcast-токен для AppFunctions **не** требуется: доступ контролируется системным permission `BIND_APP_FUNCTION_SERVICE`.

| Функция | Тип | Описание |
|---------|-----|----------|
| `getStatus()` | чтение | Состояние соединения, активный аккаунт, IP Exit Node, флаги TUN / ByeDPI / MagicDNS / LAN-доступа. |
| `getAvailableExitNodes()` | чтение | Узлы, объявленные как Exit Node, с online-статусом и отметкой активного. |
| `getTailnetPeers()` | чтение | Все узлы tailnet: имя, IP, ОС, online-статус. |
| `getAccounts()` | чтение | Настроенные профили и активный. |
| `connect(exitNodeIp)` | изменение | Принимает известный IP Exit Node или `""`, чтобы оставить текущий выбор. Отклоняет `best`, строку из пробелов или неизвестный IP до запуска. После запроса запуска ждёт около 6 с и возвращает успех только при `BackendState = Running`. Для рекомендации вызовите `selectExitNode("best")` после подключения. |
| `disconnect()` | изменение | Запрашивает остановку, как ручной Stop. При успешной отправке запроса `isConnected` может ещё быть истинным. |
| `toggle()` | изменение | `disconnect()`, если работает, иначе `connect("")`. |
| `selectExitNode(exitNodeIp)` | изменение | Устанавливает Exit Node по Tailscale IP (`best` берёт узел, рекомендованный Tailscale; `off` / `none` / пустая строка сбрасывает) и передаёт его работающему демону. |
| `clearExitNode()` | изменение | То же, что `selectExitNode("")`. |
| `switchAccount(accountNameOrId)` | изменение | Переключает активный профиль по имени или ID; перезапускает демон, если он работал. |
| `setByeDpi(enabled, flags)` | изменение | Включает/выключает обход ByeDPI, при необходимости заменяя флаги. |
| `setTunMode(enabled)` | изменение | Для включения нужны разрешение VPN и выключенный Root Mode. Для отключения разрешение не требуется. |
| `setAllowLanAccess(enabled)` | изменение | Переключает **Доступ из локальной сети** (привязка SOCKS5/HTTP/DNS к `0.0.0.0`). |
| `setMagicDns(enabled)` | изменение | Переключает MagicDNS (`accept_dns`). |

Если Android отклоняет запуск службы, функция возвращает `success = false`. Уже сохранённый профиль или настройка остаются в силе. Сообщение указывает, что удалось сохранить и удалось ли запросить применение.
