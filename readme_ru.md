<p align="center">
  <img src="docs/logo.svg" alt="Иконка TailSocks" width="128" height="128" />
</p>

<h1 align="center">TailSocks</h1>

<p align="center">
  <strong>Неофициальный клиент Tailscale для Android — прокси, VPN или root-маршрутизация</strong>
</p>

<p align="center">
  <a href="readme.md">English</a> | <strong>Русский</strong>
</p>

<table align="center">
  <tr>
    <th>Релиз</th>
    <th>Загрузки</th>
    <th>Ядро Tailscale</th>
    <th>Лицензия</th>
    <th>Перевод</th>
  </tr>
  <tr>
    <td align="center"><a href="https://github.com/bropines/tailsocks/releases/latest"><img src="https://img.shields.io/github/v/release/bropines/tailsocks?style=for-the-badge&logo=github&logoColor=white&label=&color=2ea44f" alt="Релиз" /></a></td>
    <td align="center"><a href="https://github.com/bropines/tailsocks/releases"><img src="https://img.shields.io/github/downloads/bropines/tailsocks/total?style=for-the-badge&logo=android&logoColor=white&label=&color=3ddc84" alt="Загрузки" /></a></td>
    <td align="center"><a href="https://github.com/tailscale/tailscale/releases/tag/v1.106.7"><img src="https://img.shields.io/badge/v1.106.7-blue?style=for-the-badge&logo=tailscale&logoColor=white" alt="Ядро Tailscale" /></a></td>
    <td align="center"><a href="LICENSE"><img src="https://img.shields.io/badge/BSD_3--Clause-orange?style=for-the-badge" alt="Лицензия" /></a></td>
    <td align="center"><a href="https://hosted.weblate.org/engage/tailsocks/"><img src="https://img.shields.io/weblate/progress/tailsocks?server=https%3A%2F%2Fhosted.weblate.org&style=for-the-badge&logo=weblate&logoColor=white&label=" alt="Перевод" /></a></td>
  </tr>
</table>

<table align="center">
  <tr>
    <td align="center"><a href="https://github.com/bropines/tailsocks/releases/latest"><img src="https://img.shields.io/badge/⬇_Download_APK-Release-2ea44f?style=for-the-badge&logo=android&logoColor=white" alt="Скачать Release APK" /></a></td>
    <td align="center"><a href="https://f-droid.org/packages/io.github.bropines.tailscaled/"><img src="https://img.shields.io/badge/Установить_из-F--Droid-1976d2?style=for-the-badge&logo=f-droid&logoColor=white" alt="Установить из F-Droid" /></a></td>
    <td align="center"><a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/bropines/tailsocks"><img src="https://img.shields.io/badge/Установить_через-Obtainium-7b5cf5?style=for-the-badge" alt="Установить через Obtainium" /></a></td>
  </tr>
  <tr>
    <td align="center" colspan="3"><a href="https://github.com/bropines/tailsocks/releases"><img src="https://img.shields.io/badge/⬇_Все_Релизы-GitHub-24292e?style=for-the-badge&logo=github&logoColor=white" alt="Все Релизы" /></a> <a href="https://boosty.to/pinus"><img src="https://img.shields.io/badge/❤️_Поддержать-Boosty-f15f2c?style=for-the-badge" alt="Поддержать на Boosty" /></a></td>
  </tr>
</table>

<p align="center">
  <img src="docs/screenshots/ru/hero.webp" alt="TailSocks: главный экран, узлы и проверка сети" width="100%" />
</p>

<p align="center">
  <a href="https://bropines.github.io/tailsocks/ru/"><strong>📖 Руководство: bropines.github.io/tailsocks</strong></a><br/>
  <sub>Установка, режимы подключения, файлы, обход блокировок, автоматизация, решение проблем</sub>
</p>

<p align="center">
  <a href="https://keepandroidopen.org/"><img src="https://img.shields.io/badge/🔓_Keep_Android_Open-поддерживаем-3ddc84?style=for-the-badge&logo=android&logoColor=white" alt="Keep Android Open" /></a><br/>
  <sub>С 2027 года Google собирается блокировать приложения разработчиков, которых он не проверил, даже вне Play.</sub>
</p>

---

## Ваша сеть, ваши правила маршрутизации

TailSocks задумывался как способ подключаться к сети [Tailscale](https://tailscale.com/) через **SOCKS5**, оставляя VPN-слот Android свободным. Так и работает режим **«Прокси»**. TailSocks обрабатывает только те соединения, которые вы направляете на его локальный SOCKS5- или HTTP-прокси. Можно открыть домашний NAS в браузере, а для остального трафика сохранить привычные настройки VPN, фаервола и DNS.

[Как это работает с RethinkDNS, AdGuard и NekoBox ↓](#proxy-examples)

TailSocks запускает полноценный узел Tailscale на телефоне с Android и экспериментально поддерживает Android TV. Можно также выбрать **VPN** с раздельным или полным туннелированием либо **Root** с сетевым интерфейсом ядра и маршрутизацией по правилам. Приложение показывает, с какими устройствами установлено прямое соединение, а с какими связь идёт через ретранслятор.

---

## ✨ Возможности

**Подключение** — [режимы подключения](https://bropines.github.io/tailsocks/ru/connection-modes/)

- **Три режима:** локальный SOCKS5/HTTP-прокси без разрешения VPN, системный VPN (TUN) или Root-режим на настоящем `tailscale0` (экспериментально).
- **[Выходные узлы](https://tailscale.com/kb/1103/exit-nodes), [MagicDNS](https://tailscale.com/kb/1081/magicdns), split DNS** и принятые маршруты подсетей; прокси можно открыть для своего Wi-Fi.
- **Обход блокировок:** встроенный ByeDPI, прокси для Control Plane, порт 443 для канала управления, запуск по сохранённой карте сети — [подробнее](https://bropines.github.io/tailsocks/ru/censorship/).

**Файлы и сервисы**

- **[Taildrop](https://tailscale.com/kb/1106/taildrop):** отправка из меню «Поделиться» любого приложения, приём в выбранную папку — [файлы](https://bropines.github.io/tailsocks/ru/files/).
- **[Taildrive](https://tailscale.com/kb/1369/taildrive):** общие папки, обзор папок других устройств, загрузка очередью — по несколько файлов сразу — и фильмы с перемоткой.
- **[Serve & Funnel](https://tailscale.com/kb/1242/tailscale-serve)** и сервисы Tailscale (`svc:`), с экспортом TLS-сертификатов.

**Управление**

- **Несколько аккаунтов**, Headscale и основной аккаунт, который нельзя удалить.
- **Удалённое управление (экспериментально):** управлять TailSocks другого устройства через tailnet после сопряжения по коду.
- **Консоль администратора:** API Tailscale — устройства, DNS, пользователи, ключи, политика — под биометрической защитой.
- **Автоматизация:** broadcast-команды для Tasker с токеном, AppFunctions для ассистентов на Android 16+, ссылки `tailsocks://` — [автоматизация](https://bropines.github.io/tailsocks/ru/automation/).
- **Резервные копии:** полный зашифрованный бэкап и экспорт отдельных аккаунтов.

**В работе**

- **Честный главный экран:** что не так — и то действие, которое поможет.
- **Android TV (экспериментально):** тот же APK, всё приложение с пульта, вход по QR-коду.
- **Поиск по настройкам** по-русски и по-английски, с опечатками и в неверной раскладке.
- **Material 3:** темы и динамические цвета, две панели на планшетах и раскладушках, виджеты, плитка быстрых настроек.
- **Перевод** на [Hosted Weblate](https://hosted.weblate.org/engage/tailsocks/).

---

<a name="proxy-examples"></a>

## 🔀 TailSocks вместе с другим VPN

В TailSocks выберите режим **«Прокси»** и подключитесь к своей сети. Скопируйте адрес SOCKS5 из раздела **Настройки → Локальные прокси** (по умолчанию `127.0.0.1:48115`). VPN-слот Android остаётся у **одного** из приложений ниже. Убедитесь, что его правила разрешают TailSocks выходить в сеть и не возвращают его собственный трафик обратно в прокси.

Во всех трёх примерах мы открываем один и тот же домашний NAS. Замените `nas.example.ts.net` и `100.101.2.3` на полное имя MagicDNS и IP-адрес вашего устройства в Tailscale.

**Проверка из Termux.** Если веб-интерфейс NAS работает по HTTP на порту `8080`, выполните команду ниже со своим адресом. Вариант `socks5h` передаёт имя устройства прокси.

```sh
curl --proxy socks5h://127.0.0.1:48115 http://nas.example.ts.net:8080/
```

### RethinkDNS · Выбор по сайту

Оставьте [RethinkDNS](https://www.rethinkdns.com/faq) включённым. В браузере с поддержкой правил прокси для отдельных сайтов направьте запросы к NAS через SOCKS5 в TailSocks. Включите **разрешение имён через прокси**, чтобы TailSocks получил само имя. Для остальных сайтов оставьте стандартный маршрут браузера.

Если RethinkDNS направляет трафик через VPN, выберите **Exclude** для **TailSocks**, чтобы приложение выходило в сеть напрямую. Правила DNS и файрвола RethinkDNS для него тоже перестанут действовать. В режиме **Bypass DNS & Firewall** трафик может по-прежнему идти через VPN. Тогда [проверка сети покажет NAT и проброс портов со стороны VPN](https://github.com/bropines/tailsocks/discussions/23#discussioncomment-20528794). Браузер оставьте в RethinkDNS.

![Браузер передаёт имя NAS в TailSocks через SOCKS5. Трафик остальных сайтов проходит через RethinkDNS.](docs/routing/rethinkdns-ru.svg)

### AdGuard · Выбор по приложению

В AdGuard добавьте TailSocks как [исходящий SOCKS5-прокси](https://adguard.com/kb/adguard-for-android/solving-problems/outbound-proxy/). Выберите приложение для доступа к NAS, а сам TailSocks исключите из маршрутизации AdGuard. Через прокси пойдут и другие соединения выбранного приложения. Для доступа по IP проверьте [исключённые диапазоны и настройки DNS в AdGuard](docs/ADGUARD_RU.md).

![AdGuard направляет выбранное приложение к NAS через TailSocks. У остальных приложений остаётся фильтрация AdGuard без прокси.](docs/routing/adguard-ru.svg)

### NekoBox · Выбор по IP-адресу

В [NekoBox](https://github.com/MatsuriDayo/NekoBoxForAndroid) добавьте профиль SOCKS5 с адресом TailSocks. Создайте правило для `100.101.2.3/32`, выберите этот профиль и поставьте правило выше более общих. Используйте `100.64.0.0/10`, только если хотите охватить весь диапазон. В него могут входить и адреса за пределами вашей сети Tailscale.

![NekoBox направляет один IP-адрес NAS в TailSocks. Для остальных адресов сохраняется прежний маршрут напрямую или через прокси.](docs/routing/nekobox-ru.svg)

---

## 📸 Скриншоты

<table>
  <tr>
    <td width="25%" align="center"><img src="docs/screenshots/ru/main.webp" alt="Подключено" /><br/><sub>Подключено, со сводкой tailnet</sub></td>
    <td width="25%" align="center"><img src="docs/screenshots/ru/main-problem.webp" alt="Проблема с реле" /><br/><sub>Что не так — и что поможет</sub></td>
    <td width="25%" align="center"><img src="docs/screenshots/ru/peers.webp" alt="Узлы" /><br/><sub>Узлы с пингом всех разом</sub></td>
    <td width="25%" align="center"><img src="docs/screenshots/ru/netcheck.webp" alt="Проверка сети" /><br/><sub>Домашнее реле и задержки DERP</sub></td>
  </tr>
  <tr>
    <td colspan="2" align="center"><img src="docs/screenshots/ru/settings-wide.webp" alt="Настройки в две панели" /><br/><sub>Настройки в две панели на широком экране</sub></td>
    <td colspan="2" align="center"><img src="docs/screenshots/ru/tablet.webp" alt="Планшет" /><br/><sub>Планшеты и раскладушки — две панели</sub></td>
  </tr>
</table>

<sub>Отрисовано из вымышленного tailnet собственными превью-тестами приложения — см. <a href="scripts/readme_shots.py"><code>scripts/readme_shots.py</code></a>.</sub>

---

## 🚀 Скачать

APK — на странице [релизов](https://github.com/bropines/tailsocks/releases/latest), в [F-Droid](https://f-droid.org/packages/io.github.bropines.tailscaled/) (собран из исходников, с той же подписью, так что они обновляют друг друга), или добавьте репозиторий в [Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/bropines/tailsocks). Тот же APK ставится на Android TV. Первые шаги — в [начале работы](https://bropines.github.io/tailsocks/ru/getting-started/).

Бета-версии следующего релиза выходят на GitHub как pre-release: приложение предлагает их, если включить «Получать бета-версии» (Настройки → Оформление и язык), Obtainium — если включить у него *Include prereleases*.

> **Поддерживаемые архитектуры:** `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`  
> **Минимальная версия Android:** 7.0 (API 24)

---

## 📚 Документация

**Как пользоваться:** [bropines.github.io/tailsocks/ru](https://bropines.github.io/tailsocks/ru/).

**Для разработчиков:** [Сборка](docs/BUILDING_RU.md) · [Архитектура](docs/ARCHITECTURE_RU.md) · [Root](docs/ROOT_RU.md) · [Serve & Funnel](docs/SERVE_FUNNEL_GUIDE_RU.md) · [Участие в разработке](CONTRIBUTING_RU.md) · [Перевод](docs/TRANSLATING_RU.md) · [Планы](docs/ROADMAP_RU.md) · [История изменений](CHANGELOG.md)

---

## 🤝 Благодарности

| | |
|-|-|
| **Приложение и Патчи** | [Bropines](https://github.com/bropines) — разработка приложения, архитектура и большинство патчей ядра |
| **Первичные Android-патчи** | [Asutorufa](https://github.com/Asutorufa) — оригинальные [патчи](https://github.com/Asutorufa/tailscale) сети (`anet`) и мониторинга (`netmon`), послужившие отправной точкой |
| **Обход DPI** | [hufrea/byedpi](https://github.com/hufrea/byedpi) — утилита обхода DPI через локальный HTTP/SOCKS5 прокси |
| **TUN Движок (совместимость)** | [heiher/hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) — нативная библиотека трансляции SOCKS5 в TUN-интерфейс |
| **Ядро Tailscale** | [Tailscale Inc.](https://github.com/tailscale/tailscale) — сетевой движок в пользовательском пространстве (`tsnet`) |
| **ИИ Помощник** | [Google Gemini](https://gemini.google.com/) — разработка интерфейса, исследование LocalAPI и проектирование патчей |
| **ИИ Помощник** | [Claude](https://claude.com/claude-code) от Anthropic, в Claude Code — исправления демона и моста (вход, реакция на смену сети, падения на Android 10), адаптивная вёрстка, скриншоты-превью без устройства и исследование каналов распространения |

---

## 📜 Лицензия

Распространяется под лицензией **BSD 3-Clause License**. Смотрите [`LICENSE`](LICENSE) для подробностей.

*Tailscale, Taildrop, Taildrive, MagicDNS и Funnel являются товарными знаками Tailscale Inc. Этот проект является независимой разработкой с открытым исходным кодом и не связан с Tailscale Inc.*
