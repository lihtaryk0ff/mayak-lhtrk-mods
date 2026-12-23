# `lhtrk-night-skipper` — Smooth Adaptive Night Skip

- **Mod ID:** `lhtrk_night_skipper`
- **Source:** `mods/lhtrk-night-skipper/src/main/java/lhtrk_sndct/sleep/LhtrkNightSkipperMod.java`
- **Dependencies:** `lhtrk-core` (JiJ), `lhtrk-access`, `lhtrk-afk`, `fabric-api`.
- **Deployed on:** `MayakFabric` only.
- **Mixins / Commands:** None.

---

## 1. Behavior & Mechanics

- **Vanilla Override:** Continuously keeps `GameRules.PLAYERS_SLEEPING_PERCENTAGE = 101` on Overworld and `mayak:mayak` so vanilla Minecraft never instantly skips the night in a single dimension.
- **Eligible Players:** Counts non-spectator full players (`LhtrkAccessMod.isFullPlayer`) who are not AFK (when `ignoreAfkPlayers = true`) across **both** `minecraft:overworld` and `mayak:mayak`.
- **Disconnect Anti-Abuse:** Players who disconnect while eligible remain counted in the denominator for `disconnectGraceSeconds` (default `60s`, configured to `180s` on production) so players cannot log out briefly to force a night skip.
- **Adaptive Sleep Threshold:**
  - Starts at `defaultSleepPercentage` (`50%`).
  - On each successful skip: increases by `percentageStep` (`+10%`, capped at `maxSleepPercentage = 90%`).
  - After a failed sleep attempt lasting `>= 100` ticks (5s): decreases by `percentageStep` (`-10%`, floored at `minSleepPercentage = 20%`), at most **once per night**.
- **Smooth Time Warp:** Advances Overworld (and Mayak if it has a separate clock) smoothly via `ServerClockManager#addTicks` over up to `maxWarpDurationTicks` (`1200`) to `targetMorningTime` (`0`). Daytime thunderstorms (`dayTime < 12541`) finish immediately without warping; resets weather at dawn if `clearWeatherOnDawn = true`.
- **HUD:** Publishes sleeping progress / warping status to `ActionBarBus` (`CH_SLEEP`, prio `40`).

---

## 2. Config & Tests

- **`config/lhtrk_night_skipper.json`:** `minSleepPercentage` (`0.20`), `defaultSleepPercentage` (`0.50`), `maxSleepPercentage` (`0.90`), `percentageStep` (`0.10`), `targetMorningTime` (`0`), `maxWarpDurationTicks` (`1200`), `ignoreAfkPlayers` (`true`), `clearWeatherOnDawn` (`true`), `disconnectGraceSeconds` (`60`), `msgSleepingPrefix`, `msgSleepingNeeded`, `msgDawnChat`, `msgWarpingActionBar`.
- **Unit tests:** `PluralPlayersTest` — verifies Ukrainian pluralization (`pluralPlayers(int)`).
