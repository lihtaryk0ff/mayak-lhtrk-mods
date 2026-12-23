# `lhtrk-afk` — Auto-AFK & Stat/Advancement Pause

- **Mod ID:** `lhtrk_afk`
- **Source:** `mods/lhtrk-afk/src/main/java/lhtrk_sndct/afk/`
- **Dependencies:** `lhtrk-core` (JiJ), `lhtrk-access`, `fabric-api`.
- **Deployed on:** Both `MayakFabric` and `MayakCreative`.

---

## 1. Classes & Mixins

| File | Responsibility |
| :--- | :--- |
| `LhtrkAfkMod.java` | Tracks player activity, auto-marks AFK after `afkTimeoutSeconds`, renders orbiting silver dust (`0x9EA7B3`) + `END_ROD` particles, refreshes TAB display name via `ClientboundPlayerInfoUpdatePacket(UPDATE_DISPLAY_NAME)`. Exposes `isAfk(ServerPlayer)`, `notifyActivity(ServerPlayer)`, `getConfig()`, `reloadConfig()`. |

### Mixins (`lhtrk_afk.mixins.json`)
| Mixin | Target | Purpose |
| :--- | :--- | :--- |
| `ServerPlayerMixin` | `ServerPlayer#awardStat(Stat, int)` (`HEAD`) | Cancels `Stats.PLAY_TIME`, `Stats.TOTAL_WORLD_TIME`, `Stats.TIME_SINCE_REST` (prevents phantom spawning), and `Stats.TIME_SINCE_DEATH` while `pausePlayTime && isAfk`. |
| `PlayerAdvancementsMixin` | `PlayerAdvancements#award` (`HEAD`) | Blocks advancement awards while AFK. |

---

## 2. Anti-Push Activity Detection

To prevent water currents, mobs, or other players pushing an AFK player out of AFK, position deltas are **not** used. Activity is registered only on genuine client input:
- Every 5 ticks: `player.getLastClientInput()` (WASD/jump/sneak/sprint) or camera yaw/pitch change `> 0.1F`.
- Event hooks: chat, commands, block attack/break/use, item use, entity attack/use.

---

## 3. Commands & Config

| Command | Permission | Behavior |
| :--- | :--- | :--- |
| `/afk` | Any player | Toggles caller's own AFK status. |
| `/afk <target>` | Staff (`hasStaffAccess`) | Force-toggles target player's AFK status. |

**`config/lhtrk_afk.json`:**
- `afkTimeoutSeconds` = `300` (clamped `>= 10`)
- `showParticles` = `true`
- `grayTabName` = `true` (read by `lhtrk-placeholders`)
- `pausePlayTime` = `true`
- `msgEnterAfk`, `msgLeaveAfk`, `msgForceEnter`, `msgForceLeave`
