# `lhtrk-milestones` — Advancement Milestone Broadcasts

- **Mod ID:** `lhtrk_milestones`
- **Source:** `mods/lhtrk-milestones/src/main/java/lhtrk_sndct/milestones/LhtrkMilestonesMod.java`
- **Dependencies:** `lhtrk-core` (JiJ), `lhtrk-access`, `fabric-api`, optional reflective check on `lhtrk_sndct.admin.TestModeManager`.
- **Deployed on:** `MayakFabric` only.
- **Mixins / Commands:** None.

---

## 1. Behavior

- Polls online full players (`LhtrkAccessMod.isFullPlayer`) every `Math.max(20, checkIntervalSeconds * 20)` ticks (default `60s`), skipping anyone in `/testmode`.
- Counts visible completed advancements (`holder.value().display().isPresent() && progress.isDone()`).
- On `JOIN`, silently seeds/updates the player's stored tier in `config/lhtrk_milestones_state.json` without spamming old milestones.
- When `done / step > prevTier`, broadcasts `<msgPrefix><msgTemplate>` to all players and sends a tiered `ClientboundSoundPacket`:
  - `< 100`: `EXPERIENCE_ORB_PICKUP`
  - `< 200`: `PLAYER_LEVELUP`
  - `< 300`: `BEACON_POWER_SELECT`
  - `< 500`: `BEACON_ACTIVATE`
  - `>= 500`: `UI_TOAST_CHALLENGE_COMPLETE`

---

## 2. Config & State Files

- **`config/lhtrk_milestones.json`:** `step` (`50`), `checkIntervalSeconds` (`60`), `soundVolume` (`0.55F`), `soundPitch` (`1.0F`), `msgPrefix` (`"✦ "`), `msgTemplate` (`"{player} досягнув(ла) {count} виконаних досягнень!"`).
- **`config/lhtrk_milestones_state.json`:** `Map<UUID, Integer>` of highest announced tier per player.
