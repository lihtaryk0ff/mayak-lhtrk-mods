# `lhtrk-core` — Shared Utility Library

- **Mod ID:** `lhtrk_core`
- **Source:** `mods/lhtrk-core/src/main/java/lhtrk_sndct/core/`
- **Distribution:** Bundled via **Jar-in-Jar** (`META-INF/jars/`) into every other `lhtrk-*` module. Not deployed as a standalone JAR.
- **Entrypoints / Mixins / Commands / Config:** None.

---

## Classes & Public API

### `LhtrkJson`
Thread-safe Gson helpers and crash-safe atomic file persistence used by all modules.
- `PRETTY` — Pretty-printed `Gson` with `disableHtmlEscaping()`.
- `COMPACT` — Compact `Gson` with `disableHtmlEscaping()`.
- `read(Path, Class<T>, Logger, String)` / `read(Path, Type, Logger, String)` — UTF-8 JSON reader with graceful error logging.
- `writeAtomic(Path, Object, Gson, Logger, String)` / `writeStringAtomic(Path, String, Logger, String)` — Creates parent directories, writes to `<file>.tmp`, then moves atomically (`StandardCopyOption.ATOMIC_MOVE`, falling back to `REPLACE_EXISTING` on filesystems that reject atomic cross-move).

### `LhtrkPerms`
Centralized OP and console permission checks (prevents command-block / datapack spoofing where `entity == null`).
- `isOp(MinecraftServer, ServerPlayer)` — Checks `server.getPlayerList().isOp(player.nameAndId())`.
- `isConsoleOrOp(CommandSourceStack)` — Returns `true` for OP players (`isOp(server, sp)` OR `Permissions.COMMANDS_GAMEMASTER`) or real server console (`entity == null` with `Permissions.COMMANDS_OWNER`).

### `LhtrkText`
Text sanitization and Ukrainian localization helpers.
- `stripPua(String)` — Strips Unicode Private Use Area characters (`U+E000..U+F8FF`) so user input cannot inject custom UI/HUD glyphs.
- `pluralUa(int, String, String, String)` — Standard Ukrainian 3-form pluralizer (`1 гравець`, `2 гравці`, `5 гравців`).
