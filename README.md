# LHTRK-Mods 🗼

[![Latest Release](https://img.shields.io/github/v/release/lihtaryk0ff/mayak-lhtrk-mods?style=for-the-badge&color=blue)](https://github.com/lihtaryk0ff/mayak-lhtrk-mods/releases/latest)
[![Minecraft](https://img.shields.io/badge/Minecraft-26.3-62B47A?style=for-the-badge)](#встановлення-)
[![Fabric](https://img.shields.io/badge/Fabric-Loader%200.20.1-DBB69C?style=for-the-badge)](#встановлення-)
[![Java](https://img.shields.io/badge/Java-25-ED8B00?style=for-the-badge)](#збірка-з-вихідного-коду-%EF%B8%8F)
[![License](https://img.shields.io/badge/License-CC0--1.0-00F5D4?style=for-the-badge)](LICENSE)

**Набір серверних модів на Fabric та оптимізований серверний ресурс-пак для Minecraft-сервера «Маяк» — під Minecraft 26.3 і Java 25.**

Усі 10 модулів працюють зі сторони сервера та використовують спільну внутрішню бібліотеку `lhtrk-core`, яка автоматично вшивається в кожен `.jar` через **Jar-in-Jar** (`META-INF/jars/`).

---

## Встановлення 📦

Готові архіви та окремі `.jar` доступні на сторінці **[Releases](https://github.com/lihtaryk0ff/mayak-lhtrk-mods/releases/latest)**.

### Серверні моди
1. Завантажте **`LHTRK-Mods-all.zip`** (усі 10 модів одним архівом) або потрібні **`lhtrk-*.jar`** з останнього релізу.
2. Покладіть `.jar` файли в папку `mods/` вашого Fabric-сервера (Minecraft `26.3`, Fabric Loader `0.20.1+`).
   > Окремого `lhtrk-core.jar` качати не потрібно — він уже вшитий у кожен мод.
3. Переконайтеся, що на сервері встановлено **Fabric API** (`0.169.4+26.3`).

### Серверний ресурс-пак
1. Завантажте **`mayak-resourcepack.zip`** та **`mayak-resourcepack.zip.sha1`** з того ж релізу.
2. Додайте посилання та хеш у `server.properties`:
   ```properties
   resource-pack=https://github.com/lihtaryk0ff/mayak-lhtrk-mods/releases/download/<TAG>/mayak-resourcepack.zip
   resource-pack-sha1=<вміст mayak-resourcepack.zip.sha1>
   ```

> [!TIP]
> **Додаткові залежності модулів:**
> - `lhtrk-placeholders` потребує **Placeholder API** (`3.2.0+26.3`).
> - `lhtrk-profile` та `lhtrk-zones` використовують **SGUI** (`2.2.1+26.3`) для меню та інтерфейсів.
> - `lhtrk-zones` підтримує інтеграцію з **BlueMap** (опційно, якщо плагін/мод встановлено на сервері).

---

## Модулі 🧩

| # | Модуль | Призначення |
| :--- | :--- | :--- |
| 1 | **`lhtrk-access`** | Ролі Гість / Гравець / Медіа / Модер, обмеження для Гостей, трекінг стрімів Twitch/YouTube. |
| 2 | **`lhtrk-admin`** | Адмін-команди, плановий і технічний рестарт, тест-режим з бекапом, ремонт heightmap. |
| 3 | **`lhtrk-afk`** | Визначення AFK, пауза статистики та досягнень, індикація в табі й частинки. |
| 4 | **`lhtrk-milestones`** | Урочисті оголошення та фанфари за кожні 50 виконаних досягнень. |
| 5 | **`lhtrk-night-skipper`** | Плавна перемотка ночі за адаптивним відсотком гравців, що сплять. |
| 6 | **`lhtrk-placeholders`** | Плейсхолдери `placeholder-api` для чату, табу й HUD. |
| 7 | **`lhtrk-portals`** | Зони порталів, телепортація, частинки та захист від гріфу. |
| 8 | **`lhtrk-profile`** | Профіль гравця **v3** на нативному Dialog UI: статистика, аватарки, вітрини, друзі, ПП, стіна. |
| 9 | **`lhtrk-rofl`** | Жартівливий title під дощем і режим «PeaceMode» (зняття OP/Модера на час гри). |
| 10 | **`lhtrk-zones`** | Районування забудови Маяка (`64×64` та `32×32`) з інтеграцією BlueMap і GUI. |

<details>
<summary><b>Детальний опис модулів та команд</b></summary>

### `lhtrk-access`
Розділяє гравців на Гостей, Гравців (`subscribers.json`), Медіа (`media.json`) і Модерів (`moder.json`). Гості можуть гуляти Маяком і відкривати двері, але не ламають/ставлять блоки, не топтать грядки, не б'ють мобів і не підбирають предмети/досвід; для них діє безсмертя, нескінченна ситість і пацифікація мобів. Вихід за межі `mayak:mayak` повертає Гостя на спавн. На Маяку заборонено політ на елітрах у виживанні.
- **Команди:** `/sub`, `/unsub`, `/media` (`/md`), `/unmedia` (`/unmd`), `/moder` (`/mod`), `/unmoder` (`/unmod`), `/moderlist` (`/modlist`), `/media link|unlink`, `/stream`, `/sublist` (`/sl`), `/medialist` (`/ml`), `/subreload` (`/sr`), `/k`, `/stuck`.

### `lhtrk-admin`
Швидкі телепорти між вимірами, керування рестартами (щоденний о 04:00 і технічний із скасуванням) та тест-режим `/testmode` (`/tm`), який зберігає й відновлює інвентар, броню, ендер-скриню, режим гри, позицію, досвід, здоров'я, їжу, вогонь та ефекти; відкат скринь працює до виходу (окрім `/tm keep`), а після виходу діє 8 секунд невразливості. На Маяку заблоковано створення Візера (череп вручну або з роздавача).
- **Команди:** `/mayak [target]` (`/mk`), `/overworld [target]` (`/ow`), `/setmayakspawn` (`/sms`), `/techrestart [секунди]` (`/trestart`, `/tr`), `/testmode` (`/tm`: `on`, `off [stay]`, `stay`, `keep`, `clear`), `/lhtrkreload` (`/lr`), `/fixmayakmap` (`/fmm`).

### `lhtrk-afk`
Переводить гравця в AFK після 5 хвилин без активності. У табі з'являється індикатор AFK, над головою крутяться частинки, а `PLAY_TIME`, `TOTAL_WORLD_TIME` і зарахування досягнень призупиняються. Вихід з AFK — рух, поворот камери, чат, команда або клік.
- **Команди:** `/afk [target]`.

### `lhtrk-milestones`
Вітання в чат і урочистий звук для всього сервера за кожні 50 досягнень гравця. Рубежі зберігаються в `config/lhtrk_milestones_state.json`; тест-режим пропускається.

### `lhtrk-night-skipper`
Плавно перемотує ніч до світанку замість різкого стрибка часу. Рахує лише Гравців без AFK в `overworld` і `mayak:mayak`, а поріг сну адаптивно змінюється від 20% до 90% (старт 50%). Під час денної грози пропуск одразу завершується.

### `lhtrk-placeholders`
Плейсхолдери `placeholder-api`: `%lhtrk:playtime_ua%`, `%lhtrk:sub_badge%`, `%lhtrk:role_hover%`, `%lhtrk:world_ua%`, `%lhtrk:world_icon%`, `%lhtrk:advancements%`, `%lhtrk:afk_badge%`, `%lhtrk:test_badge%`, `%lhtrk:tab_name%`, `%lhtrk:online_players%`.

### `lhtrk-portals`
Зони порталів із частинками, телепортацією між світами, вимогами до досягнень і обмеженням для Гостей. Захист від гріфу: вибухи, поршні, розтікання рідин, роздавачі (вода/лава/TNT/вогонь/кристали).
- **Команди:** `/portal` (`/pt`): `pos1`, `pos2`, `box`, `setbox`, `create`, `target`, `color`, `guest`, `protect`, `req`, `remove`, `list`, `reload`.

### `lhtrk-profile`
Профіль гравця **v3** на нативному Dialog UI: HD-аватарка 256×256 (зі скіна або HTTPS-URL), статус онлайн/AFK і світ, біо та RP-біо, 5 слотів вітрин для досягнень і бейджів, 5 тем оформлення з наборами акцентів, детальна статистика без AFK, друзі й запити, приватні повідомлення та стіна коментарів із модерацією.
- **Команди:** `/profile [нік]` (`/p`, `/профіль`, `/п`), `/p avatar <url|clear>`, `/вітрини`, `/друзі`, `/пп` (`/повідомлення`), `/badge give|take|list|reload`.

### `lhtrk-rofl`
Якщо гравець довго дивиться вгору під дощем, показує жартівливий title зі звуком (з кулдауном). Також керує «PeaceMode» (`/peacemode`) для вибраних гравців: знімає OP і статус Модера, щоб ті не мали прав під час мирної гри.

### `lhtrk-zones`
Районування світу `mayak:mayak` з відображенням територій і буферів на **BlueMap**. Гравець може зарезервувати 1 тимчасову зону `64×64` на 14 днів (`/zone claim`), додати до 4 учасників і зайняти до 3 буферних слотів `32×32` (`/zone subclaim`). Для модерації та постійних полігональних регіонів є `/zone admin ...`; інфраструктурні POI (мости, порти, метро) теж синхронізуються з картою.

</details>

---

## Ресурс-пак 🎨

Директорія `resourcepack/` містить клієнтські ресурси під **`pack_format: 97`**:

* **HUD Spritesheet (`192×16`):** іконки світів, ролей, AFK, тест-моду, годинника та елементів профілю.
* **5 тем оформлення профілю:** `dark`, `light`, `midnight`, `book`, `grimoire` з графічними плитками, рамками, кнопками та вікнами.
* **Шрифти та гліфи:** кастомні bitmap-шрифти для рендеру Dialog UI та аватарів.
* **Українська локалізація BACAP:** повний переклад досягнень BlazeandCave's Advancements Pack.
* **Lossless-оптимізація PNG:** усі 131 PNG-текстури стиснуто без втрати якості через `oxipng`, а архів пакується з максимальним Deflate-стисненням.

---

## Збірка з вихідного коду 🛠️

### Необхідні інструменти
* **JDK 25** (у проєкті налаштовано `options.release = 25` та Gradle Wrapper `9.9.0`).

### Компіляція та пакування
```bash
./gradlew clean build
```

Усі зібрані файли з'являться в `build/mods/`:
* **10 серверних `.jar`** (`lhtrk-<name>-1.3.1.jar`), кожен із вшитим `lhtrk-core`;
* **`mayak-resourcepack.zip`** та **`mayak-resourcepack.zip.sha1`** (генеруються автоматично таскою `packageResourcePack`).

> [!NOTE]
> **Автоматичні релізи (GitHub Actions):**
> При пуші тегу `v*` або запуску вручну через `workflow_dispatch` workflow [release.yml](.github/workflows/release.yml) одразу створює реліз і поетапно завантажує туди ресурс-пак (`.zip` + `.sha1`), усі 10 окремих `.jar` та загальний архів `LHTRK-Mods-all.zip` із максимальним Deflate-стисненням.

<details>
<summary><b>Структура проєкту</b></summary>

```text
mayak-lhtrk-mods/
├── mods/
│   ├── lhtrk-core/            # Спільні утиліти (Jar-in-Jar)
│   ├── lhtrk-access/          # Ролі, гості, трекер стрімів
│   ├── lhtrk-admin/           # Рестарти, тест-режим, адмін-команди
│   ├── lhtrk-afk/             # AFK-система
│   ├── lhtrk-milestones/      # Рубежі досягнень
│   ├── lhtrk-night-skipper/   # Плавний скіп ночі
│   ├── lhtrk-placeholders/    # Placeholder API
│   ├── lhtrk-portals/         # Портали й захист
│   ├── lhtrk-profile/         # Профілі v3, друзі, ПП, стіна
│   ├── lhtrk-rofl/            # Пасхалка й PeaceMode
│   └── lhtrk-zones/           # Районування та BlueMap
├── resourcepack/              # Серверний ресурс-пак (pack_format 97)
├── .github/workflows/         # CI/CD (build.yml, release.yml)
├── gradle/
│   └── libs.versions.toml     # Централізований каталог залежностей
├── build.gradle
├── settings.gradle
├── gradle.properties
├── CHANGELOG.md
└── LICENSE
```

</details>

---

## Ліцензія 📄

Проєкт поширюється під ліцензією **CC0 1.0 Universal (Public Domain Dedication)** — повна відмова від авторських прав у межах, дозволених законом. Детальніше дивіться у файлі [LICENSE](LICENSE).
