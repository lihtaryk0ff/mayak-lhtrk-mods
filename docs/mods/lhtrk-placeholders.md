# `lhtrk-placeholders` — Placeholder API & Cross-Server TAB

- **Mod ID:** `lhtrk_placeholders`
- **Source:** `mods/lhtrk-placeholders/src/main/java/lhtrk_sndct/placeholders/`
- **Dependencies:** `lhtrk-core` (JiJ), `lhtrk-access`, `lhtrk-afk`, `placeholder-api` (`3.2.0+26.3`), `fabric-api`, optional reflective check on `TestModeManager`.
- **Deployed on:** Both `MayakFabric` and `MayakCreative`.

---

## 1. Classes & Mixins

| File | Responsibility |
| :--- | :--- |
| `LhtrkPlaceholdersMod.java` | Registers all 13 `lhtrk:*` placeholders with Text Placeholder API, loads `config/lhtrk_placeholders.json`, initializes `CrossServerTabManager`. |
| `CrossServerTabManager.java` | Enforces dimension/server TAB sort order, broadcasts local player snapshots every 40 ticks via `ProxyBridge`, injects/updates/removes synthetic ghost TAB entries for remote players, and updates StyledPlayerList's `■SPL_OBJ` scoreboard right-column `[★ N]`. |

### Mixins (`lhtrk_placeholders.mixins.json`)
| Mixin | Target | Purpose |
| :--- | :--- | :--- |
| `ServerPlayerTabOrderMixin` | `ServerPlayer#getTabListOrder` (`HEAD`) | Returns `CrossServerTabManager.computeListOrder(this)` to sort local players by dimension/server. |
| `PlayerInfoUpdatePacketAccessor` | `ClientboundPlayerInfoUpdatePacket#entries` (`@Accessor @Mutable`) | Allows `CrossServerTabManager` to construct synthetic `ClientboundPlayerInfoUpdatePacket` batches for remote ghost players. |

---

## 2. Placeholders (`lhtrk:*`)

| Placeholder | Output Example | Description |
| :--- | :--- | :--- |
| `%lhtrk:playtime_ua%` | `12 год 35 хв` | Combined survival + creative playtime (from `ProxyBridge` + local stats, excluding AFK). |
| `%lhtrk:sub_badge%` | `❖` / `◉` / `▶` / `✶` / `✦` / `◇` | Role badge icon (`✶` green player badge when player has custom RP bio; `◉` LIVE when Media is streaming). |
| `%lhtrk:role_hover%` | `✦ Гравець` | Colored role label for hover tooltips. |
| `%lhtrk:world_ua%` | `Маяк` / `Великі Землі` / `Креатив` | Colored localized dimension or Creative server name. |
| `%lhtrk:world_icon%` | `☀` / `☘` / `♨` / `✧` / `✎` | 16×16 dimension/server icon. |
| `%lhtrk:advancements%` | `272` | Completed visible advancements count. |
| `%lhtrk:afk_badge%` | `☾` / `""` | AFK badge icon when AFK. |
| `%lhtrk:test_badge%` | `⚠` / `""` | Test-mode warning icon when in `/testmode`. |
| `%lhtrk:tab_name%` | Styled nickname | Gray if AFK, red if Test Mode, `#FFE66D -> #FF9F1C` gradient on Creative, else default display name. |
| `%lhtrk:tab_advancements%` | `[★ 272]` | Right-column advancement badge (`0` for Guests on Main; synced via `ProxyBridge` on Creative). |
| `%lhtrk:advancements_badge%` | `[★ 272]` | Alias of `%lhtrk:tab_advancements%`. |
| `%lhtrk:total_online%` | `14` | Combined cross-server online count via `ProxyBridge.getTotalOnlineCount`. |
| `%lhtrk:online_players%` | `11` | Local count of full players (`isFullPlayer`). |

---

## 3. Cross-Server TAB Sorting & Ghost Sync

- **Sort Order (higher = top of TAB):**
  `ORDER_MAYAK (500)` > `ORDER_OVERWORLD (400)` > `ORDER_NETHER (300)` > `ORDER_END (200)` > `ORDER_OTHER (150)` > `ORDER_CREATIVE (100)`.
- **Ghost Player Lifecycle:**
  - Every 40 ticks (2s), broadcasts local snapshot via `ProxyBridge.broadcastTabState(...)` and syncs remote players to every local viewer.
  - On `JOIN`, immediately removes any ghost entry for the joining player's UUID (`ClientboundResetScorePacket` + `ClientboundPlayerInfoRemovePacket`) so there is never a duplicate row during server switches.
  - Deduplicates `ClientboundPlayerInfoUpdatePacket` updates with `ghostStateHash` (ping bucketed by 50ms) and always updates `■SPL_OBJ` scoreboard `FixedFormat(" [★ N]")` for StyledPlayerList alignment.

---

## 4. Config & Tests

- **`config/lhtrk_placeholders.json`:** 26 fields for role badges, hover texts, AFK/test badges, localized world names & icons, and `hourLabel`/`minuteLabel`.
- **Unit tests:** `CrossServerTabOrderTest`, `TabAdvancementsTest`, `ResourcePackIntegrityTest`.
