# `lhtrk-admin` — Staff Tools, Restarts, Test Mode & Chat Logger

- **Mod ID:** `lhtrk_admin`
- **Source:** `mods/lhtrk-admin/src/main/java/lhtrk_sndct/admin/`
- **Dependencies:** `lhtrk-core` (JiJ), `lhtrk-access`, `lhtrk-portals`, `sgui` (`2.2.1+26.3`), `fabric-api`.
- **Deployed on:** `MayakFabric` only (NOT `MayakCreative`).

---

## 1. Classes & Mixins

| File | Responsibility |
| :--- | :--- |
| `LhtrkAdminMod.java` | Staff teleport commands (`/mayak`, `/overworld`, `/setmayakspawn`), global `/lhtrkreload`, queued Mayak heightmap repair (`16` chunks/tick + automatic on `CHUNK_LOAD`), Wither entity discard in `mayak:mayak`, PUA/blocked-glyph chat & command filter, post-testmode damage immunity hook. |
| `TestModeManager.java` | Isolated Creative `/testmode` (`/tm`) with full survival backup, persistent test inventory, advancements backup, container sandbox rollback, 8s post-exit invulnerability, OP grant/revoke for other players, default-OFF portal level check, fake advancement/XP overrides, role simulation, and flight speed toggle. Injects 4 hooks into `LhtrkAccessMod` (`setTestModeCheck`, `setTestModePortalCheckHook`, `setTestModeAdvancementsOverride`, `setTestModeRoleOverride`). |
| `TestModeGui.java` | Pure-vanilla 9×6 SGUI chest GUI (NO custom textures or resource-pack glyphs) grouping session controls, portal level check toggle + advancement presets, role simulation + XP + cooldown clear, quick dimension/proxy teleports + GameMode switcher, testing utilities (Night Vision, flight speed 1x–3x, heal/feed, invisibility, clear hostile mobs 24b, OP `/lhtrkreload`), and OP-only online player picker (`openPlayerPicker`). |
| `RestartScheduler.java` | Daily scheduled restart (`04:00 Europe/Kyiv`) and `/techrestart` countdowns with `ActionBarBus` (`CH_RESTART`, prio `100`) and Pelican/Pterodactyl Client API restart trigger. |
| `ChatLogger.java` | Append-only daily chat/whisper/join/leave logger writing to `logs/chat/YYYY-MM-DD.log` (`Europe/Kyiv`). |

### Mixins (`lhtrk_admin.mixins.json`)
| Mixin | Target | Purpose |
| :--- | :--- | :--- |
| `PlayerAdvancementsMixin` | `PlayerAdvancements#award` (`HEAD`) | Blocks advancement awards while `TestModeManager.isInTestMode(player)` is true. |
| `DistanceManagerMixin` | `DistanceManager#removePlayer` (`HEAD`) | Guards against NPE when `pos == null` or chunk player set is missing on disconnect. |
| `WitherSkullBlockMixin` | `WitherSkullBlock#checkSpawn`, `#canSpawnMob` (`HEAD`) | Blocks Wither summoning (manual & dispenser) in `mayak:mayak` and alerts players within 8 blocks via `ActionBarBus` (`CH_ALERT`). |

---

## 2. Critical Invariants

- **Seamless Proxy Restart Hold (`RestartScheduler`):**
  - Before restarting, calls `server.saveEverything(false, true, true)` and then triggers either Pelican `POST <url>/api/client/servers/<id>/power` (`{"signal":"restart"}`, falling back to `server.halt(false)` on error/HTTP>=400) or `server.halt(false)`.
  - **Does NOT disconnect players in a loop** — an abrupt backend stop allows the proxy's `[restart]` hold to keep players connected with a bossbar and reconnect them automatically.
- **Test Mode Container Rollback (`TestModeManager`):**
  - On `/tm on`, snapshots survival inventory, armor, offhand, ender chest, XP, `bac_advancements` score, GameMode, position/dim, health/food/effects to `config/lhtrk_testmode/<uuid>.nbt` and copies world advancements JSON to `<uuid>_adv.json`.
  - Any container right-clicked during test mode (including both halves of double chests) is snapshotted into `<uuid>_containers.nbt` and rolled back on `/tm off` unless `/tm keep` or `/tm sandbox off` is enabled.
  - On `/tm off`, grants `8000ms` (`POST_EXIT_INVULN_MS`) damage immunity.

---

## 3. Commands & Permissions

| Command & Aliases | Permission | Behavior |
| :--- | :--- | :--- |
| `/mayak [target]` (`/mk`) | Staff | Teleports self or target to Mayak spawn (`config/lhtrk_mayak.json`). |
| `/overworld [target]` (`/ow`) | Staff | Teleports self or target to Overworld spawn. |
| `/setmayakspawn` (`/sms`) | Staff | Saves caller's coordinates as new Mayak spawn. |
| `/techrestart [seconds:1..3600 \| cancel]` (`/trestart`, `/tr`) | Staff | Starts tech restart countdown (default `15s`) or cancels active/scheduled restart. |
| `/lhtrkreload` (`/lr`) | Staff | Reloads configs across all LHTRK modules without restarting the server. |
| `/fixmayakmap [radiusChunks:1..64]` (`/fmm`) | Staff | Queues `Heightmap.primeHeightmaps` around Mayak spawn (default radius `32`, `16` chunks/tick). |
| `/testmode [gui \| menu \| list \| players \| on [player] \| off [stay \| player [stay]] \| stay \| keep \| sandbox <on\|off> \| clear \| reset \| portalcheck <on\|off> \| level <0..2000\|reset> \| xp <0..1000> \| role <none\|guest\|sub\|media\|moder>]` (`/tm`) | OP / Console (or player currently in Test Mode for self-controls) | Opens vanilla chest GUI (`/tm`) and manages isolated Creative test mode, default-OFF portal level check, virtual advancements/XP, role simulation, container sandbox, and OP granting to other players. |

---

## 4. Configuration & Data Files

- **`config/lhtrk_admin.json`:** `mayakWorldName` (`"Маяк"`), `overworldName` (`"Великі Землі"`), `teleportPrefix`, `reloadSuccess`, `blockPrivateUseChatGlyphs` (`true`), `blockedChatChars` (`"\uE001\uE002\uE003\uE004"`), `blockedChatMessage`.
- **`config/lhtrk_restart.json`:** `enabled` (`true`), `scheduledHour` (`4`), `scheduledMinute` (`0`), `timezone` (`"Europe/Kyiv"`), `defaultTechSeconds` (`15`), `pelicanApiUrl`, `pelicanServerId`, `pelicanApiToken`, plus Ukrainian title/chat/actionbar message templates.
- **`config/lhtrk_testmode/`:** `<uuid>.nbt`, `<uuid>_testinv.nbt`, `<uuid>_adv.json`, `<uuid>_containers.nbt`, `<uuid>_keep.flag`.
- **`logs/chat/YYYY-MM-DD.log`:** Lines formatted `[HH:mm:ss] [CHAT|MSG|JOIN|LEAVE] ...`.
