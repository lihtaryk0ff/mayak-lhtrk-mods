# LHTRK-Mods 🗼

[![Latest Release](https://img.shields.io/github/v/release/lihtaryk0ff/mayak-lhtrk-mods?style=for-the-badge&color=blue)](https://github.com/lihtaryk0ff/mayak-lhtrk-mods/releases/latest)
[![Minecraft](https://img.shields.io/badge/Minecraft-26.4.1-62B47A?style=for-the-badge)](#встановлення-)
[![Fabric](https://img.shields.io/badge/Fabric-Loader%200.20.1-DBB69C?style=for-the-badge)](#встановлення-)
[![Java](https://img.shields.io/badge/Java-25-ED8B00?style=for-the-badge)](#збірка-з-вихідного-коду-%EF%B8%8F)
[![License](https://img.shields.io/badge/License-CC0--1.0-00F5D4?style=for-the-badge)](LICENSE)

**Набір серверних модів на Fabric та оптимізований серверний ресурс-пак для Minecraft-сервера «Маяк» (`LHTRK sndct`) — під Minecraft `26.4.1` і Java `25`.**

Усі власні модулі працюють зі сторони сервера та використовують спільну внутрішню бібліотеку `lhtrk-core`, яка автоматично вшивається в кожен `.jar` через **Jar-in-Jar** (`META-INF/jars/`).

---

## Документація для розробників та ШІ 📚

> Якщо ви передаєте цей репозиторій новому розробнику або ШІ-агенту — почніть із **`AGENTS.md`**.

- **[AGENTS.md](AGENTS.md)** — концентрований гайд передачі проєкту (стек, граф залежностей, критичні інваріанти, gotchas, команди збірки й тестування).
- **[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)** — системна архітектура, топологія проксі (`MayakFabric` ↔ `MayakCreative`), протокол `ProxyBridge`, мультиплексор `ActionBarBus`, структура файлів на диску та CI/CD.
- **[docs/RESOURCEPACK.md](docs/RESOURCEPACK.md)** — специфікація `resourcepack/` (`pack_format 97`), мапа PUA-гліфів, 6 тем профілю, обмеження `256px` і локалізація BACAP.
- **Детальні специфікації кожного модуля (`docs/mods/`):**
  - [`lhtrk-core`](docs/mods/lhtrk-core.md) · [`lhtrk-access`](docs/mods/lhtrk-access.md) · [`lhtrk-admin`](docs/mods/lhtrk-admin.md) · [`lhtrk-afk`](docs/mods/lhtrk-afk.md) · [`lhtrk-milestones`](docs/mods/lhtrk-milestones.md)
  - [`lhtrk-night-skipper`](docs/mods/lhtrk-night-skipper.md) · [`lhtrk-placeholders`](docs/mods/lhtrk-placeholders.md) · [`lhtrk-portals`](docs/mods/lhtrk-portals.md) · [`lhtrk-profile`](docs/mods/lhtrk-profile.md) · [`lhtrk-zones`](docs/mods/lhtrk-zones.md)

---

## Встановлення 📦

Готові архіви та окремі `.jar` доступні на сторінці **[Releases](https://github.com/lihtaryk0ff/mayak-lhtrk-mods/releases/latest)**.

### Серверні моди
1. Завантажте **`LHTRK-Mods-all.zip`** або потрібні **`lhtrk-*.jar`** з останнього релізу.
2. Покладіть `.jar` файли в папку `mods/` вашого Fabric-сервера (Minecraft `26.4.1`, Fabric Loader `0.20.1+`).
   > Окремого `lhtrk-core.jar` качати не потрібно — він уже вшитий у кожен мод.
3. Переконайтеся, що встановлено **Fabric API** (`0.170.1+26.4.1`).

### Серверний ресурс-пак
1. Завантажте **`mayak-resourcepack.zip`** та **`mayak-resourcepack.zip.sha1`** з того ж релізу.
2. Додайте посилання та хеш у `server.properties`:
   ```properties
   resource-pack=https://github.com/lihtaryk0ff/mayak-lhtrk-mods/releases/download/<TAG>/mayak-resourcepack.zip
   resource-pack-sha1=<вміст mayak-resourcepack.zip.sha1>
   ```

> [!TIP]
> **Додаткові залежності модулів:**
> - `lhtrk-placeholders` потребує **Text Placeholder API** (`3.3.0+26.4`).
> - `lhtrk-profile`, `lhtrk-zones` та `lhtrk-admin` використовують **SGUI** (`2.3.0+26.4`).
> - `lhtrk-zones` підтримує інтеграцію з **BlueMap** (`2.8.4`, опційно).

---

## Модулі 🧩

| Модуль | Призначення | Специфікація |
| :--- | :--- | :--- |
| **`lhtrk-core`** | Спільна бібліотека (JiJ): атомарний JSON, перевірки прав OP/консолі (вкл. `COMMANDS_GAMEMASTER`), очистка PUA та українські відмінки. | [docs/mods/lhtrk-core.md](docs/mods/lhtrk-core.md) |
| **`lhtrk-access`** | Ролі (OP / Гість / Гравець / Медіа / Модер), пісочниця Гостя, поріг 100 досягнень для Маяка, хуки тест-моду, `ProxyBridge`, `ActionBarBus`, трекер стрімів Twitch/YouTube. | [docs/mods/lhtrk-access.md](docs/mods/lhtrk-access.md) |
| **`lhtrk-admin`** | Адмін-телепорти, плановий і безшовний `/techrestart`, тест-мод **v2** (`/tm` із vanilla chest GUI, видачею іншим гравцям, симуляцією ролей, вимкненою за замовчуванням перевіркою рівня порталів), `ChatLogger`, заборона Візера на Маяку, ремонт heightmap. | [docs/mods/lhtrk-admin.md](docs/mods/lhtrk-admin.md) |
| **`lhtrk-afk`** | Авто-AFK (анти-поштовх через `getLastClientInput`), пауза часу гри та досягнень, частинки й індикатор у табі. | [docs/mods/lhtrk-afk.md](docs/mods/lhtrk-afk.md) |
| **`lhtrk-milestones`** | Урочисті оголошення та градація фанфар за кожні 50 виконаних досягнень. | [docs/mods/lhtrk-milestones.md](docs/mods/lhtrk-milestones.md) |
| **`lhtrk-night-skipper`** | Плавна перемотка ночі в Overworld + Маяку з адаптивним порогом сну (20%–90%) і disconnect grace. | [docs/mods/lhtrk-night-skipper.md](docs/mods/lhtrk-night-skipper.md) |
| **`lhtrk-placeholders`** | 13 плейсхолдерів `lhtrk:*`, сортування табу за вимірами й кроссерверна синхронізація табу з Креативом. | [docs/mods/lhtrk-placeholders.md](docs/mods/lhtrk-placeholders.md) |
| **`lhtrk-portals`** | Координатні портали з анімованою поверхнею `ItemDisplay`, захистом від гріфу/вибухів/поршнів/рідин/роздавачів, переносом мобів і кроссерверними порталами. | [docs/mods/lhtrk-portals.md](docs/mods/lhtrk-portals.md) |
| **`lhtrk-profile`** | Профіль гравця **v3** на нативному Dialog UI: 4 основні теми (РП аметист тимчасово на опрацюванні), 24 акценти, HD-аватарки 256×256, вітрини, біографія до 3000 символів, 4-рядкова стіна, друзі, ПП та інтеграція `/msg`. | [docs/mods/lhtrk-profile.md](docs/mods/lhtrk-profile.md) |
| **`lhtrk-zones`** | Районування на Маяку (сітка `2×2` чанки, `/region`, `/регіон`, `/рег`, 7 стилів, спеціалізації, скелетон 5 учасників), `/coop` (`/кооп`, 6 учасників, спеціалізації, голосування за кік) і шари BlueMap. | [docs/mods/lhtrk-zones.md](docs/mods/lhtrk-zones.md) |

---

## Збірка та тестування 🛠️

- **Вимоги:** **JDK 25** (`options.release = 25`), Gradle Wrapper `9.9.0`.
- **Команда збірки та тестів:**
  ```bash
  ./gradlew test build
  ```
- **Артефакти (`build/mods/`):** усі `.jar` модулів (із вшитим `lhtrk-core`), `mayak-resourcepack.zip` та `mayak-resourcepack.zip.sha1`.
- **Git Flow та CI/CD:** див. [CONTRIBUTING.md](CONTRIBUTING.md).

---

## Ліцензія 📄

Проєкт поширюється під ліцензією **CC0 1.0 Universal (Public Domain Dedication)**. Детальніше дивіться у файлі [LICENSE](LICENSE).
