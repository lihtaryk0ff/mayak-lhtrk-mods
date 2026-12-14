# LHTRK-Mods

![Minecraft](https://img.shields.io/badge/Minecraft-26.3-62B47A?style=flat-square)
![Fabric](https://img.shields.io/badge/Fabric-Loader%200.20.1-DBB69C?style=flat-square)
![Java](https://img.shields.io/badge/Java-25-ED8B00?style=flat-square)
![Version](https://img.shields.io/badge/Version-1.1.0-EF7FAA?style=flat-square)
![License](https://img.shields.io/badge/License-MIT-00F5D4?style=flat-square)

Серверні моди на Fabric для сервера **Маяк** та серверний ресурс-пак. Проєкт зібрано під Minecraft 26.3, Java 25 і Gradle. Усі модулі використовують спільну внутрішню бібліотеку `lhtrk-core`, яка вшивається в кожен `.jar` через **Jar-in-Jar** (`META-INF/jars/`).

## Модулі

| # | Модуль | Призначення |
|---|--------|-------------|
| 1 | `lhtrk-access` | Ролі Гість/Гравець/Медіа/Модер, обмеження для Гостей, команди керування доступом. |
| 2 | `lhtrk-admin` | Адмін-команди, плановий і технічний рестарт, тест-режим, ремонт heightmap. |
| 3 | `lhtrk-afk` | Визначення AFK, пауза статистики, індикація в табі та частинки. |
| 4 | `lhtrk-milestones` | Оголошення рубежів за кожні 50 виконаних досягнень. |
| 5 | `lhtrk-night-skipper` | Плавний пропуск ночі за адаптивним відсотком гравців, що сплять. |
| 6 | `lhtrk-placeholders` | Плейсхолдери `placeholder-api` для чату, табу й HUD. |
| 7 | `lhtrk-portals` | Зони порталів, телепортація, частинки та захист від гріфу. |
| 8 | `lhtrk-profile` | Профіль гравця v3 на нативному Dialog UI: статистика, друзі, ПП, стіна. |
| 9 | `lhtrk-rofl` | Жартівливий title під дощем і режим «PeaceMode». |
| 10 | `lhtrk-zones` | Районування забудови Маяка з інтеграцією BlueMap і GUI. |

> Усі 10 модів містять вшиту бібліотеку `lhtrk-core` (Jar-in-Jar): спільні утиліти для атомарного JSON, безпечного тексту/PUA та перевірок прав. Окремого `lhtrk-core.jar` у релізі немає.

### lhtrk-access
Розділяє гравців на Гостей, Гравців (`subscribers.json`), Медіа (`media.json`) і Модерів (`moder.json`). Гості можуть гуляти Маяком і відкривати двері, але не ламають/ставлять блоки, не топтать грядки, не б'ють мобів і не підбирають предмети/досвід; для них діє безсмертя, нескінченна ситість і пацифікація мобів. Вихід за межі `mayak:mayak` повертає Гостя на спавн. На Маяку заборонено політ на елітрах у виживанні.

Команди: `/sub`, `/unsub`, `/media` (`/md`), `/unmedia` (`/unmd`), `/moder` (`/mod`), `/unmoder` (`/unmod`), `/moderlist` (`/modlist`), `/media link|unlink`, `/stream`, `/sublist` (`/sl`), `/medialist` (`/ml`), `/subreload` (`/sr`), `/k`, `/stuck`.

### lhtrk-admin
Швидкі телепорти між вимірами: `/mayak [target]` (`/mk`), `/overworld [target]` (`/ow`), `/setmayakspawn` (`/sms`). Керує щоденним рестартом о 04:00 з попередженнями за 15 хв / 1 хв / 15 с, технічним рестартом `/techrestart [секунди]` (`/trestart`, `/tr`) із скасуванням, а також тест-режимом `/testmode` (`/tm`): `on`, `off [stay]`, `stay`, `keep` (`sandbox on|off`), `clear`. Тест-режим зберігає й відновлює інвентар, броню, ендер-скриню, режим гри, позицію, досвід, здоров'я, їжу, вогонь та ефекти; відкат скринь працює до виходу (окрім `/tm keep`), а після виходу діє 8 секунд невразливості. `/lhtrkreload` (`/lr`) перечитує `config/lhtrk_*.json`, `/fixmayakmap` (`/fmm`) перераховує heightmap Маяка. На Маяку заблоковано створення Візера (череп вручну або з роздавача).

### lhtrk-afk
Переводить гравця в AFK після 5 хвилин без активності. У табі з'являється індикатор AFK, над головою крутяться частинки, а `PLAY_TIME`, `TOTAL_WORLD_TIME` і зарахування досягнень призупиняються. Вихід з AFK — рух, поворот камери, чат, команда або клік. Команда `/afk [target]`.

### lhtrk-milestones
Вітання в чат і урочистий звук для всього сервера за кожні 50 досягнень гравця. Рубежі зберігаються в `config/lhtrk_milestones_state.json`; тест-режим пропускається.

### lhtrk-night-skipper
Плавно перемотує ніч до світанку замість різкого стрибка часу. Рахує лише Гравців без AFK в `overworld` і `mayak:mayak`, а поріг сну адаптивно змінюється від 20% до 90% (старт 50%). Під час денної грози пропуск одразу завершується.

### lhtrk-placeholders
Плейсхолдери `placeholder-api`: `%lhtrk:playtime_ua%`, `%lhtrk:sub_badge%`, `%lhtrk:role_hover%`, `%lhtrk:world_ua%`, `%lhtrk:world_icon%`, `%lhtrk:advancements%`, `%lhtrk:afk_badge%`, `%lhtrk:test_badge%`, `%lhtrk:tab_name%`, `%lhtrk:online_players%`.

### lhtrk-portals
Зони порталів із частинками, телепортацією між світами, вимогами до досягнень і обмеженням для Гостей. Захист від гріфу: вибухи, поршні, розтікання рідин, роздавачі (вода/лава/TNT/вогонь/кристали). Команди `/portal` (`/pt`): `pos1`, `pos2`, `box`, `setbox`, `create`, `target`, `color`, `guest`, `protect`, `req`, `remove`, `list`, `reload`.

### lhtrk-profile
Профіль гравця **v3** на нативному Dialog UI (`/profile [нік]`, `/p [нік]`): HD-аватарка 256×256 (зі скіна або HTTPS-URL через `/p avatar <url|clear>`), статус онлайн/AFK і світ, біо та RP-біо, 5 слотів вітрин для досягнень і бейджів, 5 тем оформлення з наборами акцентів, детальна статистика без AFK, друзі й запити, приватні повідомлення та стіна коментарів із модерацією. Бейджі: `/badge give|take|list|reload`.

### lhtrk-rofl
Якщо гравець довго дивиться вгору під дощем, показує жартівливий title із звуком (з кулдауном). Також керує «PeaceMode» (`/peacemode`) для вибраних гравців: знімає OP і статус Модера, щоб ті не мали прав під час мирної гри.

### lhtrk-zones
Районування світу `mayak:mayak` з відображенням територій і буферів на **BlueMap**. Гравець може зарезервувати 1 тимчасову зону `64×64` на 14 днів (`/zone claim`), додати до 4 учасників і зайняти до 3 буферних слотів `32×32` (`/zone subclaim`). Для модерації та постійних полігональних регіонів є `/zone admin ...`; інфраструктурні POI (мости, порти, метро) теж синхронізуються з картою.

## Ресурс-пак

`resourcepack/` містить клієнтські ресурси під `pack_format: 97`:

- **192×16 HUD spritesheet** з іконками світів, ролей, AFK, тест-режиму, часу та елементів профілю.
- **5 тем профілю** (dark, light, midnight, book, grimoire) з графічними плитками, рамками, кнопками й вікнами.
- Шрифти та гліфи для кастомного інтерфейсу.
- Повна **українська локалізація** для BlazeandCave's Advancements Pack (BACAP).
- **Lossless-оптимізація PNG** без втрати якості.

Ресурс-пак пакується автоматично таскою `packageResourcePack` у `build/mods/mayak-resourcepack.zip` з максимальним Deflate-стисненням.

## Структура проєкту

```
mayak-lhtrk-mods/
├── mods/
│   ├── lhtrk-core/
│   ├── lhtrk-access/
│   ├── lhtrk-admin/
│   ├── lhtrk-afk/
│   ├── lhtrk-milestones/
│   ├── lhtrk-night-skipper/
│   ├── lhtrk-placeholders/
│   ├── lhtrk-portals/
│   ├── lhtrk-profile/
│   ├── lhtrk-rofl/
│   └── lhtrk-zones/
├── resourcepack/
├── .github/workflows/
│   ├── build.yml
│   └── release.yml
├── gradle/
│   └── libs.versions.toml
├── build.gradle
├── settings.gradle
└── gradle.properties
```

## Збірка та релізи

Локальна збірка:

```bash
./gradlew clean build
```

Результат у `build/mods/`:

- 10 серверних `.jar` (`lhtrk-<name>-1.1.0.jar`), кожен із вшитим `lhtrk-core`;
- `mayak-resourcepack.zip` та `mayak-resourcepack.zip.sha1`.

GitHub Releases створюються по тегу `v*` (`.github/workflows/release.yml`) і містять `LHTRK-Mods-all.zip`, окремі `.jar`, `mayak-resourcepack.zip` та SHA-1.

Для роздачі ресурс-паку клієнтам у `server.properties`:

```properties
resource-pack=<URL до mayak-resourcepack.zip>
resource-pack-sha1=<вміст mayak-resourcepack.zip.sha1>
```

## Ліцензія

MIT.
