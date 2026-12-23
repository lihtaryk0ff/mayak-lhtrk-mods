# `lhtrk-zones` — Mayak Zones v2, Coops & BlueMap Integration

- **Mod ID:** `lhtrk_zones`
- **Source:** `mods/lhtrk-zones/src/main/java/lhtrk_sndct/zones/`
- **Dependencies:** `lhtrk-core` (JiJ), `lhtrk-access`, `sgui` (`2.2.1+26.3`), `fabric-api`, optional `bluemap-api` (`2.8.4`).
- **Deployed on:** `MayakFabric` only (operates exclusively in `mayak:mayak`).
- **Mixins:** None.

---

## 1. Classes

| File | Responsibility |
| :--- | :--- |
| `LhtrkZonesMod.java` | Zone storage (`config/lhtrk_zones.json`), levels `0..3`, sub-slots, self-renew, grants, conflict & spawn-protection checks, 15s red-particle border preview, zone entry/exit `ActionBarBus` (`CH_ZONE`, prio `60`, 10-min anti-spam), `/zone` & `/coop` commands, injects Creative zone/coop predicate into `LhtrkAccessMod.setCreativeAccessZoneCheck(...)`. |
| `CoopManager.java` | Leaderless coops (`config/lhtrk_coops.json`), unanimous 24h votes (`INVITE`/`KICK`), auto-disband on 2→1 leave, 7-day leave cooldown & 7-day newbie guard for level >1 coops. |
| `BlueMapBridge.java` | Publishes 5 BlueMap `MarkerSet`s (`lhtrk_zones_temp`, `lhtrk_zones_perm`, `lhtrk_zones_buffer`, `lhtrk_zones_icons`, `lhtrk_zones_infra`) with HTML detail popups and custom SVG icons. |
| `ZoneMenuGui.java` | SGUI (`GENERIC_9x5`) interactive zone creation menu: 14 styles, 3 base statuses, optional purpose tag cycler, border preview, confirm/cancel. |
| `MayakZonesAPI.java` | Public read-only API (`PlayerRegionSummary`, `getOwnMaxZoneLevel`, `getEffectiveZoneLevel`, `getPlayerCoop`, `getPlayerRegionSummary`, snapshots) consumed by `lhtrk-profile`. |
| `ZonePurpose.java` | Configurable optional zone purpose tags (`Житловий`, `Порт`, `Ринок`, `Ферми`, `Івент-зона`, `Логістика`). |
| `ZoneStyle.java` | Enum of 14 build styles with Ukrainian display names, GUI item icons, hex colors, and BlueMap SVG paths. |

---

## 2. Zones v2 Progression & Rules

| Level | Label | Persistence | Max Sub-Slots (`32×32`) | Extras |
| :---: | :--- | :--- | :---: | :--- |
| `0` | Тимчасова | Temporary (`14d`) | `0` | Self-renew `/zone renew` (`+7d`, max `1` time within `0..5d` before expiry) |
| `1` | Постійна | Permanent | `3` | Members can claim temp `32×32` sub-slots (`14d`, approved via `/zone admin approve-subs`) |
| `2` | Розвинена | Permanent (or Grant) | `6` | Unlocks 2nd temporary zone `>= 256` blocks away |
| `3` | Центр | Permanent (or Grant) | `12` | Full 4×4 sub-slot ring |

- **Creative / Project Grants:** `/zone admin grant <player> <2|3> <days:1..180> <name>` creates a temporary high-level zone (`isGrant = true`) that can be extended (`/zone admin extend`) or promoted to permanent (`/zone admin promote`).
- **Grey Buffer Zones (`bufferBlocksConflict = false`):** `32`-block player buffer and `16`-block sub-zone buffer render on BlueMap for visual planning, but **do not block** other zones from overlapping them.
- **Leaderless Coops (`/coop` / `/кооп`):** Up to `4` members, no leader. 2-player coop starts via direct `invite` + `accept`; adding 3rd/4th member or kicking requires a **unanimous 24h vote** (`vote yes|no`). Leaving a 2-player coop auto-disbands it. Anti-abuse: `7d` leave cooldown + `7d` account age required to join a coop with zone level `> 1`.

---

## 3. Commands & Permissions

- **Players (`isFullPlayer`):** `/zone` (`/zn`) `create <name>`, `move`, `rename`, `style`, `purpose`, `renew`, `open`, `status`, `add`, `remove`, `sub [delete]`, `leave`, `show`, `info`, `delete`, `list`; `/coop` (`/кооп`) `info`, `invite <p> [name]`, `accept`, `kick <p>`, `vote <yes|no|так|ні>`, `leave`.
- **Staff (`hasStaffAccess`):** `/zone permanent`, `unpermanent`, `adminremove`, `adminkick`, `poi add|remove`, `reload`, `admin promote|setlevel|approve-subs|grant|extend`.

---

## 4. Config & Unit Tests

- **`config/lhtrk_zones.json`** & **`config/lhtrk_coops.json`** (legacy `permanent` and `SubZone.permanent == null` migrate automatically).
- **Unit tests:** `ZoneNameAndBoundsTest`, `ZonesV2AndCoopTest`.
