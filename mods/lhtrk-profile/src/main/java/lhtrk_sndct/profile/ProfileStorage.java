package lhtrk_sndct.profile;

import com.google.gson.ExclusionStrategy;
import com.google.gson.FieldAttributes;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.core.LhtrkJson;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementType;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.ServerStatsCounter;
import net.minecraft.stats.Stats;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.Logger;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Persistence, in-memory cache, and social-graph storage for {@code lhtrk-profile}.
 *
 * <p>Files owned under the server's {@code config/} directory:
 * <ul>
 *   <li>{@code config/lhtrk_profiles/<uuid>.json} &mdash; per-player profile JSON (bio, RP bio,
 *       theme, accent, showcases, friends, wall comments, stat snapshot). {@code avatarPixels} is
 *       intentionally excluded from JSON serialization via {@link #GSON_PROFILE_SAVE}.</li>
 *   <li>{@code config/lhtrk_profiles/<uuid>.rgb} &mdash; GZIP-compressed raw 256&times;256 RGB
 *       avatar bitmap (3 bytes/pixel), written atomically on the dedicated {@code lhtrk-profile-io}
 *       single-threaded daemon executor.</li>
 *   <li>{@code config/lhtrk_profiles/index.json} &mdash; lowercase username &rarr; UUID lookup index.</li>
 *   <li>{@code config/lhtrk_profiles/dms/<minUuid>_<maxUuid>.json} &mdash; canonical pair-sorted
 *       DM thread history (capped at {@value #MAX_DM_MESSAGES} messages per thread).</li>
 *   <li>{@code config/lhtrk_profile_badges.json} &mdash; staff-grantable badge definitions
 *       (auto-seeded with 10 default Mayak badges).</li>
 * </ul>
 *
 * <p>Key invariants:
 * <ul>
 *   <li>Stat snapshots ({@link #updateSnapshot}) are debounced to once per 10 s per player unless
 *       forced (e.g., on disconnect), and also sync creative playtime / custom-bio flags with
 *       {@link lhtrk_sndct.access.ProxyBridge}.</li>
 *   <li>Unread DM counts ({@link #UNREAD_DM_CACHE}) and reverse friend requests ({@link #ADDED_BY})
 *       are maintained in memory for O(1) UI badge rendering and rebuilt on server startup.</li>
 *   <li>All disk writes are atomic via {@link LhtrkJson} or temp-file rename, and
 *       {@link #flushAndShutdown()} drains pending async writes cleanly on server stop.</li>
 * </ul>
 */
public final class ProfileStorage {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Gson GSON_COMPACT = new GsonBuilder().disableHtmlEscaping().create();
    private static final Gson GSON_PROFILE_SAVE = new GsonBuilder()
            .disableHtmlEscaping()
            .addSerializationExclusionStrategy(new ExclusionStrategy() {
                @Override
                public boolean shouldSkipField(FieldAttributes f) {
                    return f.getDeclaringClass() == ProfileData.class && "avatarPixels".equals(f.getName());
                }

                @Override
                public boolean shouldSkipClass(Class<?> clazz) {
                    return false;
                }
            })
            .create();
    private static final int MAX_WALL_COMMENTS = 21;
    private static final int MAX_DM_MESSAGES = 60;
    public static final int SHOWCASE_SLOTS = 5;
    public static final long WALL_COOLDOWN_MS = 24L * 60L * 60L * 1000L;

    private static Path profilesDir;
    private static Path dmsDir;
    private static Path indexPath;
    private static Path badgesPath;

    private static final Map<String, UUID> NAME_INDEX = new LinkedHashMap<>();
    private static final Map<UUID, ProfileData> CACHE = new LinkedHashMap<>();
    private static final Map<String, BadgeDef> BADGES = new LinkedHashMap<>();
    private static final Map<UUID, Long> LAST_SNAPSHOT_MS = new LinkedHashMap<>();
    private static final long SNAPSHOT_DEBOUNCE_MS = 10_000L;
    private static ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lhtrk-profile-io");
        t.setDaemon(true);
        return t;
    });
    private static final Map<UUID, Map<UUID, Integer>> UNREAD_DM_CACHE = new ConcurrentHashMap<>();
    private static final Map<UUID, Set<UUID>> ADDED_BY = new ConcurrentHashMap<>();

    private ProfileStorage() {
    }

    // ==================== DATA MODELS ====================

    /** Single guestbook entry posted on a player's profile wall (stores a 64x64 avatar snapshot). */
    public static class WallComment {
        public String authorUuid = "";
        public String authorName = "";
        public String text = "";
        public long timestampMs = 0L;
        public String authorAvatar64 = ""; // Base64-encoded 64x64 RGB snapshot of author's avatar
    }

    /** Single direct-message entry inside a {@link DmThread}. */
    public static class DmMessage {
        public String senderUuid = "";
        public String senderName = "";
        public String text = "";
        public long timestampMs = 0L;
        public boolean read = false;
        public String senderAvatar64 = "";
    }

    /** Persistent 1-on-1 DM conversation between two canonically ordered player UUIDs. */
    public static class DmThread {
        public String userA = "";
        public String userB = "";
        public List<DmMessage> messages = new ArrayList<>();
    }

    /** Snapshot of vanilla Minecraft statistics, role, and cross-server playtime for offline viewing. */
    public static class StatsSnapshot {
        public long playTimeMinutes = 0L;
        public long creativePlayTimeMinutes = 0L;
        public int advancements = 0;
        public int totalAdvancements = 1000;
        public long blocksBroken = 0L;
        public long blocksPlaced = 0L;
        public long walkMeters = 0L;
        public long elytraMeters = 0L;
        public int mobKills = 0;
        public int deaths = 0;
        public int diamondsMined = 0;
        public int debrisMined = 0;
        public long boatSwimMeters = 0L;
        public int fishCaught = 0;
        public int villagerTrades = 0;
        public int jumps = 0;
        public long damageDealt = 0L;
        public int animalsBred = 0;
        public long timeSinceDeathMinutes = 0L;
        public int sleeps = 0;
        public long horseMeters = 0L;
        public long minecartMeters = 0L;
        public int chestsOpened = 0;
        public long itemsCrafted = 0L;
        public long damageTaken = 0L;
        public int itemsEnchanted = 0;
        public String role = "guest";
        public String lastWorld = "mayak:mayak";
    }

    /** Root per-player profile document stored in {@code config/lhtrk_profiles/<uuid>.json}. */
    public static class ProfileData {
        public String uuid = "";
        public String name = "";
        public String bio = "";
        public String rpBio = "";
        public String title = "";
        public String pinnedBadge = "";
        public String accentColor = "#EF7FAA";
        public String theme = "dark";
        public boolean boldHeaders = true;
        public boolean extendedCommands = false;
        public String avatarUrl = "";
        public List<Integer> avatarPixels = new ArrayList<>();
        public long firstJoinedMs = 0L;
        public long lastSeenMs = 0L;
        public List<String> customBadges = new ArrayList<>();
        public List<String> showcaseBadges = new ArrayList<>();
        public List<String> hiddenStats = new ArrayList<>();
        public List<String> pinnedStats = new ArrayList<>();
        public List<String> showcaseAdvancements = new ArrayList<>();
        public List<String> earnedAdvancementIds = new ArrayList<>();
        public List<String> friends = new ArrayList<>();
        public List<WallComment> wall = new ArrayList<>();
        public Map<String, Long> wallCooldowns = new LinkedHashMap<>();
        public StatsSnapshot stats = new StatsSnapshot();
    }

    /** Definition of a custom badge loaded from {@code config/lhtrk_profile_badges.json}. */
    public static class BadgeDef {
        public String id = "";
        public String name = "";
        public String description = "";
        public String iconItem = "minecraft:gold_ingot";
        public String color = "#FEE440";

        public BadgeDef() {
        }

        public BadgeDef(String id, String name, String description, String iconItem, String color) {
            this.id = id;
            this.name = name;
            this.description = description;
            this.iconItem = iconItem;
            this.color = color;
        }
    }

    // ==================== LIFECYCLE & PROFILE LOOKUP ====================

    /**
     * Initializes storage directories, clears in-memory caches, loads badges and the name index,
     * preloads existing profile JSONs (populating {@link #ADDED_BY}), and rebuilds {@link #UNREAD_DM_CACHE}.
     */
    public static synchronized void init(MinecraftServer server, Logger logger) {
        Path configDir = server.getServerDirectory().resolve("config");
        profilesDir = configDir.resolve("lhtrk_profiles");
        dmsDir = profilesDir.resolve("dms");
        indexPath = profilesDir.resolve("index.json");
        badgesPath = configDir.resolve("lhtrk_profile_badges.json");
        CACHE.clear();
        NAME_INDEX.clear();
        ADDED_BY.clear();
        if (IO_EXECUTOR.isShutdown()) {
            IO_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "lhtrk-profile-io");
                t.setDaemon(true);
                return t;
            });
        }
        loadBadges(logger);
        loadIndex(logger);
        preloadExistingProfiles();
        rebuildUnreadDmCache();
    }

    public static synchronized void reloadBadges(Logger logger) {
        if (badgesPath != null) {
            loadBadges(logger);
        }
    }

    /**
     * Returns the cached {@link ProfileData} for {@code uuid}, loading from disk or creating a
     * new default profile if absent, normalizing 5-slot showcases and migrating inline avatars to {@code .rgb}.
     */
    public static synchronized ProfileData getOrCreate(UUID uuid, String name) {
        ProfileData data = CACHE.get(uuid);
        if (data == null) {
            Path file = profileFile(uuid);
            if (file != null && Files.exists(file)) {
                try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    data = GSON.fromJson(r, ProfileData.class);
                } catch (IOException | JsonParseException e) {
                    LhtrkProfileMod.LOGGER.error("Помилка читання профілю " + uuid, e);
                }
            }
            if (data == null) {
                data = new ProfileData();
                data.uuid = uuid.toString();
                data.firstJoinedMs = System.currentTimeMillis();
            }
            if (data.customBadges == null) data.customBadges = new ArrayList<>();
            if (data.showcaseBadges == null) data.showcaseBadges = new ArrayList<>();
            if (data.hiddenStats == null) data.hiddenStats = new ArrayList<>();
            if (data.pinnedStats == null) data.pinnedStats = new ArrayList<>();
            if (data.showcaseAdvancements == null) data.showcaseAdvancements = new ArrayList<>();
            if (data.earnedAdvancementIds == null) data.earnedAdvancementIds = new ArrayList<>();
            if (data.friends == null) data.friends = new ArrayList<>();
            if (data.avatarPixels == null) data.avatarPixels = new ArrayList<>();
            if (data.avatarUrl == null) data.avatarUrl = "";
            if (data.rpBio == null) data.rpBio = "";
            if (data.wall == null) data.wall = new ArrayList<>();
            if (data.wallCooldowns == null) data.wallCooldowns = new LinkedHashMap<>();
            if (data.stats == null) data.stats = new StatsSnapshot();
            if (data.accentColor == null || data.accentColor.isEmpty()) data.accentColor = "#EF7FAA";
            boolean themeMigrated = false;
            if ("grimoire".equals(data.theme)) {
                data.theme = "mono_dark";
                themeMigrated = true;
            } else if (data.theme == null || (!data.theme.equals("light") && !data.theme.equals("dark")
                    && !data.theme.equals("mayak_light") && !data.theme.equals("mono_dark")
                    && !data.theme.equals("midnight") && !data.theme.equals("book"))) {
                data.theme = "mono_dark";
                themeMigrated = true;
            }
            normalizeShowcaseSlots(data.showcaseAdvancements);
            normalizeShowcaseSlots(data.showcaseBadges);
            loadOrMigrateAvatarPixels(data);
            CACHE.put(uuid, data);
            if (themeMigrated) {
                save(data);
            }
        } else {
            if (data.friends == null) data.friends = new ArrayList<>();
            normalizeShowcaseSlots(data.showcaseAdvancements);
            normalizeShowcaseSlots(data.showcaseBadges);
        }
        indexFriends(data);
        if (name != null && !name.isEmpty()) {
            data.name = name;
            NAME_INDEX.put(name.toLowerCase(Locale.ROOT), uuid);
        }
        return data;
    }

    public static synchronized ProfileData findByUuid(UUID uuid) {
        if (uuid == null) return null;
        if (CACHE.containsKey(uuid)) return CACHE.get(uuid);
        Path file = profileFile(uuid);
        if (file != null && Files.exists(file)) {
            return getOrCreate(uuid, null);
        }
        return null;
    }

    public static synchronized ProfileData findByName(String name) {
        if (name == null || name.isEmpty()) return null;
        UUID uuid = NAME_INDEX.get(name.toLowerCase(Locale.ROOT));
        if (uuid == null) return null;
        return getOrCreate(uuid, null);
    }

    public static synchronized List<String> getKnownNames() {
        Map<String, String> unique = new LinkedHashMap<>();
        for (ProfileData p : CACHE.values()) {
            if (p != null && p.name != null && !p.name.isEmpty()) {
                unique.putIfAbsent(p.name.toLowerCase(Locale.ROOT), p.name);
            }
        }
        for (String key : NAME_INDEX.keySet()) {
            if (key != null && !key.isEmpty()) {
                unique.putIfAbsent(key.toLowerCase(Locale.ROOT), key);
            }
        }
        return new ArrayList<>(unique.values());
    }

    // ==================== STATS SNAPSHOT & ATOMIC I/O ====================

    /** Refreshes the player's cached stats snapshot subject to the 10-second debounce window. */
    public static synchronized void updateSnapshot(ServerPlayer player) {
        updateSnapshot(player, false);
    }

    /**
     * Collects vanilla stats, earned advancements (sorted challenges &rarr; goals &rarr; tasks),
     * access role, and creative playtime into {@link ProfileData#stats} and queues an atomic save.
     *
     * @param force bypasses the {@value #SNAPSHOT_DEBOUNCE_MS} ms debounce (used on disconnect)
     */
    public static synchronized void updateSnapshot(ServerPlayer player, boolean force) {
        MinecraftServer server = player.level().getServer();
        UUID uuid = player.getUUID();
        long now = System.currentTimeMillis();
        if (!force && (now - LAST_SNAPSHOT_MS.getOrDefault(uuid, 0L)) < SNAPSHOT_DEBOUNCE_MS && CACHE.containsKey(uuid)) {
            CACHE.get(uuid).lastSeenMs = now;
            return;
        }
        LAST_SNAPSHOT_MS.put(uuid, now);
        String pName = player.getName().getString();
        boolean indexChanged = !uuid.equals(NAME_INDEX.get(pName.toLowerCase(Locale.ROOT)));
        ProfileData data = getOrCreate(uuid, pName);
        if (data.firstJoinedMs <= 0L) {
            data.firstJoinedMs = now;
        }
        data.lastSeenMs = now;

        ServerStatsCounter sc = player.getStats();
        StatsSnapshot s = data.stats;
        s.playTimeMinutes = sc.getValue(Stats.CUSTOM.get(Stats.PLAY_TIME)) / 1200L;
        s.creativePlayTimeMinutes = lhtrk_sndct.access.ProxyBridge.getCreativePlaytimeMinutes(uuid);
        lhtrk_sndct.access.ProxyBridge.setCustomBio(uuid, data.rpBio != null && !data.rpBio.isBlank());

        int advDone = 0;
        int advTotal = 0;
        List<String> challenges = new ArrayList<>();
        List<String> goals = new ArrayList<>();
        List<String> tasks = new ArrayList<>();
        if (server != null) {
            for (AdvancementHolder holder : server.getAdvancements().getAllAdvancements()) {
                if (holder.value().display().isPresent()) {
                    advTotal++;
                    if (player.getAdvancements().getOrStartProgress(holder).isDone()) {
                        advDone++;
                        DisplayInfo disp = holder.value().display().get();
                        String idStr = holder.id().toString();
                        if (disp.type() == AdvancementType.CHALLENGE) {
                            challenges.add(idStr);
                        } else if (disp.type() == AdvancementType.GOAL) {
                            goals.add(idStr);
                        } else {
                            tasks.add(idStr);
                        }
                    }
                }
            }
        }
        s.advancements = advDone;
        if (advTotal > 0) {
            s.totalAdvancements = advTotal;
        }
        List<String> allEarned = new ArrayList<>(advDone);
        allEarned.addAll(challenges);
        allEarned.addAll(goals);
        allEarned.addAll(tasks);
        data.earnedAdvancementIds = allEarned;

        long broken = 0L;
        long placed = 0L;
        for (Block block : BuiltInRegistries.BLOCK) {
            broken += sc.getValue(Stats.BLOCK_MINED.get(block));
        }
        s.blocksBroken = broken;
        s.blocksPlaced = placed;
        s.walkMeters = (sc.getValue(Stats.CUSTOM.get(Stats.WALK_ONE_CM))
                + sc.getValue(Stats.CUSTOM.get(Stats.SPRINT_ONE_CM))) / 100L;
        s.elytraMeters = sc.getValue(Stats.CUSTOM.get(Stats.AVIATE_ONE_CM)) / 100L;
        s.mobKills = sc.getValue(Stats.CUSTOM.get(Stats.MOB_KILLS));
        s.deaths = sc.getValue(Stats.CUSTOM.get(Stats.DEATHS));
        s.diamondsMined = sc.getValue(Stats.BLOCK_MINED.get(Blocks.DIAMOND_ORE))
                + sc.getValue(Stats.BLOCK_MINED.get(Blocks.DEEPSLATE_DIAMOND_ORE));
        s.debrisMined = sc.getValue(Stats.BLOCK_MINED.get(Blocks.ANCIENT_DEBRIS));
        s.boatSwimMeters = (sc.getValue(Stats.CUSTOM.get(Stats.BOAT_ONE_CM))
                + sc.getValue(Stats.CUSTOM.get(Stats.SWIM_ONE_CM))) / 100L;
        s.fishCaught = sc.getValue(Stats.CUSTOM.get(Stats.FISH_CAUGHT));
        s.villagerTrades = sc.getValue(Stats.CUSTOM.get(Stats.TRADED_WITH_VILLAGER));
        s.jumps = sc.getValue(Stats.CUSTOM.get(Stats.JUMP));
        s.damageDealt = sc.getValue(Stats.CUSTOM.get(Stats.DAMAGE_DEALT)) / 10L;
        s.animalsBred = sc.getValue(Stats.CUSTOM.get(Stats.ANIMALS_BRED));
        s.timeSinceDeathMinutes = sc.getValue(Stats.CUSTOM.get(Stats.TIME_SINCE_DEATH)) / 1200L;
        s.sleeps = sc.getValue(Stats.CUSTOM.get(Stats.SLEEP_IN_BED));
        s.horseMeters = sc.getValue(Stats.CUSTOM.get(Stats.HORSE_ONE_CM)) / 100L;
        s.minecartMeters = sc.getValue(Stats.CUSTOM.get(Stats.MINECART_ONE_CM)) / 100L;
        s.chestsOpened = sc.getValue(Stats.CUSTOM.get(Stats.OPEN_CHEST));
        long crafted = 0L;
        for (var item : BuiltInRegistries.ITEM) {
            crafted += sc.getValue(Stats.ITEM_CRAFTED.get(item));
            if (item instanceof net.minecraft.world.item.BlockItem) {
                placed += sc.getValue(Stats.ITEM_USED.get(item));
            }
        }
        s.itemsCrafted = crafted;
        s.damageTaken = sc.getValue(Stats.CUSTOM.get(Stats.DAMAGE_TAKEN)) / 10L;
        s.itemsEnchanted = sc.getValue(Stats.CUSTOM.get(Stats.ENCHANT_ITEM));

        if (LhtrkAccessMod.isModer(player)) {
            s.role = "moder";
        } else if (LhtrkAccessMod.isMedia(player)) {
            s.role = "media";
        } else if (LhtrkAccessMod.isFullPlayer(player)) {
            s.role = "player";
        } else {
            s.role = "guest";
        }
        s.lastWorld = player.level().dimension().identifier().toString();
        save(data);
        if (indexChanged) {
            saveIndex();
        }
    }

    public static synchronized void onDisconnect(UUID uuid) {
        LAST_SNAPSHOT_MS.remove(uuid);
    }

    /** Serializes {@code data} (excluding {@code avatarPixels}) and queues an atomic write to {@code <uuid>.json}. */
    public static synchronized void save(ProfileData data) {
        if (profilesDir == null || data.uuid == null || data.uuid.isEmpty()) return;
        Path file = profilesDir.resolve(data.uuid + ".json");
        String json = GSON_PROFILE_SAVE.toJson(data);
        submitIo(() -> LhtrkJson.writeStringAtomic(file, json, LhtrkProfileMod.LOGGER, "профілю " + data.uuid));
    }

    /** Compresses and queues an atomic write of the 256&times;256 RGB avatar to {@code <uuid>.rgb}. */
    public static synchronized void saveAvatarPixels(ProfileData data) {
        if (profilesDir == null || data == null || data.uuid == null || data.uuid.isEmpty() || data.avatarPixels == null) return;
        UUID uuid = parseUuidOrNull(data.uuid);
        if (uuid == null) return;
        List<Integer> pixels = normalizeAvatarPixels(data.avatarPixels);
        Path file = profilesDir.resolve(uuid + ".rgb");
        submitIo(() -> writeAvatarPixels(file, pixels));
    }

    public static synchronized void deleteAvatarPixels(ProfileData data) {
        if (profilesDir == null || data == null || data.uuid == null || data.uuid.isEmpty()) return;
        UUID uuid = parseUuidOrNull(data.uuid);
        if (uuid == null) return;
        Path file = profilesDir.resolve(uuid + ".rgb");
        submitIo(() -> {
            try {
                Files.deleteIfExists(file);
                Files.deleteIfExists(file.resolveSibling(file.getFileName() + ".tmp"));
            } catch (IOException e) {
                LhtrkProfileMod.LOGGER.error("Помилка видалення аватарки " + file.getFileName(), e);
            }
        });
    }

    private static void submitIo(Runnable task) {
        try {
            IO_EXECUTOR.submit(task);
        } catch (RejectedExecutionException e) {
            // Сервер уже завершується і черга закрита — пишемо синхронно, щоб не втратити дані.
            task.run();
        }
    }

    /** Drains pending async I/O tasks on {@link #IO_EXECUTOR} (up to 10 s) during server shutdown. */
    public static void flushAndShutdown() {
        IO_EXECUTOR.shutdown();
        try {
            if (!IO_EXECUTOR.awaitTermination(10, TimeUnit.SECONDS)) {
                IO_EXECUTOR.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            IO_EXECUTOR.shutdownNow();
        }
    }

    // ==================== WALL COMMENTS, BADGES & SHOWCASES ====================

    /**
     * Returns remaining milliseconds before {@code authorUuid} may post another wall comment on
     * {@code target}'s profile (enforcing the 24-hour {@link #WALL_COOLDOWN_MS} limit).
     */
    public static synchronized long getRemainingWallCooldownMs(ProfileData target, UUID authorUuid) {
        if (target == null || authorUuid == null) return 0L;
        String key = authorUuid.toString();
        long lastMs = target.wallCooldowns != null ? target.wallCooldowns.getOrDefault(key, 0L) : 0L;
        if (target.wall != null) {
            for (WallComment c : target.wall) {
                if (key.equals(c.authorUuid) && c.timestampMs > lastMs) {
                    lastMs = c.timestampMs;
                }
            }
        }
        if (lastMs <= 0L) return 0L;
        long elapsed = System.currentTimeMillis() - lastMs;
        return elapsed < WALL_COOLDOWN_MS ? (WALL_COOLDOWN_MS - elapsed) : 0L;
    }

    public static String formatCooldown(long remainingMs) {
        long totalMins = Math.max(1L, (remainingMs + 59_999L) / 60_000L);
        long h = totalMins / 60L;
        long m = totalMins % 60L;
        return h > 0 ? (h + " год " + m + " хв") : (m + " хв");
    }

    /**
     * Prepends a new wall comment with a 64&times;64 Base64 avatar snapshot, records the author's
     * 24 h cooldown, trims the wall to {@value #MAX_WALL_COMMENTS} entries, and saves.
     */
    public static synchronized void addWallComment(ProfileData target, ServerPlayer author, String text) {
        long now = System.currentTimeMillis();
        String authorId = author.getUUID().toString();
        ProfileData authorProfile = getOrCreate(author.getUUID(), author.getName().getString());
        WallComment c = new WallComment();
        c.authorUuid = authorId;
        c.authorName = author.getName().getString();
        c.text = text;
        c.timestampMs = now;
        c.authorAvatar64 = AvatarManager.snapshotAvatar64Base64(authorProfile);
        target.wall.add(0, c);
        if (target.wallCooldowns == null) {
            target.wallCooldowns = new LinkedHashMap<>();
        }
        target.wallCooldowns.put(authorId, now);
        while (target.wall.size() > MAX_WALL_COMMENTS) {
            target.wall.remove(target.wall.size() - 1);
        }
        save(target);
    }

    public static synchronized Map<String, BadgeDef> getBadges() {
        return BADGES;
    }

    public static synchronized BadgeDef getBadge(String id) {
        return BADGES.get(id);
    }

    public static void normalizeShowcaseSlots(List<String> slots) {
        if (slots == null) return;
        for (int i = 0; i < slots.size(); i++) {
            if (slots.get(i) == null) {
                slots.set(i, "");
            }
        }
        while (slots.size() < SHOWCASE_SLOTS) {
            slots.add("");
        }
        while (slots.size() > SHOWCASE_SLOTS) {
            slots.remove(slots.size() - 1);
        }
    }

    public static int countFilledSlots(List<String> slots) {
        if (slots == null) return 0;
        int c = 0;
        for (int i = 0; i < Math.min(SHOWCASE_SLOTS, slots.size()); i++) {
            String s = slots.get(i);
            if (s != null && !s.isBlank()) c++;
        }
        return c;
    }

    public static void setShowcaseSlot(List<String> slots, int slotIndex, String value) {
        normalizeShowcaseSlots(slots);
        if (slotIndex < 0 || slotIndex >= SHOWCASE_SLOTS) return;
        String clean = (value == null) ? "" : value.trim();
        if (!clean.isEmpty()) {
            for (int i = 0; i < SHOWCASE_SLOTS; i++) {
                if (i != slotIndex && clean.equals(slots.get(i))) {
                    slots.set(i, "");
                }
            }
        }
        slots.set(slotIndex, clean);
    }

    public static void putIntoFirstEmptySlot(List<String> slots, String value) {
        normalizeShowcaseSlots(slots);
        if (value == null || value.isBlank()) return;
        if (slots.contains(value)) return;
        for (int i = 0; i < SHOWCASE_SLOTS; i++) {
            if (slots.get(i) == null || slots.get(i).isBlank()) {
                slots.set(i, value);
                return;
            }
        }
    }

    public static void clearValueFromSlots(List<String> slots, String value) {
        normalizeShowcaseSlots(slots);
        if (value == null || value.isBlank()) return;
        for (int i = 0; i < SHOWCASE_SLOTS; i++) {
            if (value.equals(slots.get(i))) {
                slots.set(i, "");
            }
        }
    }

    public static void clearAllSlots(List<String> slots) {
        normalizeShowcaseSlots(slots);
        for (int i = 0; i < SHOWCASE_SLOTS; i++) {
            slots.set(i, "");
        }
    }

    // ==================== FRIENDS & DIRECTORY ====================

    public static synchronized boolean hasFriend(ProfileData owner, String targetUuid) {
        if (owner == null || owner.friends == null || targetUuid == null || targetUuid.isEmpty()) return false;
        return owner.friends.contains(targetUuid);
    }

    public static synchronized boolean isMutualFriend(UUID a, UUID b) {
        if (a == null || b == null || a.equals(b)) return false;
        ProfileData pa = findByUuid(a);
        ProfileData pb = findByUuid(b);
        if (pa == null || pb == null) return false;
        return hasFriend(pa, b.toString()) && hasFriend(pb, a.toString());
    }

    public static synchronized boolean addFriend(ProfileData owner, String targetUuid) {
        if (owner == null || targetUuid == null || targetUuid.isEmpty() || targetUuid.equals(owner.uuid)) return false;
        if (owner.friends == null) owner.friends = new ArrayList<>();
        if (!owner.friends.contains(targetUuid)) {
            owner.friends.add(targetUuid);
            UUID ownerUuid = parseUuidOrNull(owner.uuid);
            UUID target = parseUuidOrNull(targetUuid);
            if (ownerUuid != null && target != null) {
                ADDED_BY.computeIfAbsent(target, k -> ConcurrentHashMap.newKeySet()).add(ownerUuid);
            }
            save(owner);
            return true;
        }
        return false;
    }

    public static synchronized boolean removeFriend(ProfileData owner, String targetUuid) {
        if (owner == null || owner.friends == null || targetUuid == null) return false;
        boolean removed = owner.friends.remove(targetUuid);
        if (removed) {
            UUID ownerUuid = parseUuidOrNull(owner.uuid);
            UUID target = parseUuidOrNull(targetUuid);
            if (ownerUuid != null && target != null) {
                Set<UUID> addedBy = ADDED_BY.get(target);
                if (addedBy != null) {
                    addedBy.remove(ownerUuid);
                    if (addedBy.isEmpty()) {
                        ADDED_BY.remove(target, addedBy);
                    }
                }
            }
            save(owner);
        }
        return removed;
    }

    public static synchronized int countMutualFriends(ProfileData owner) {
        if (owner == null || owner.friends == null || owner.uuid == null) return 0;
        UUID ownerUuid;
        try {
            ownerUuid = UUID.fromString(owner.uuid);
        } catch (IllegalArgumentException e) {
            return 0;
        }
        int count = 0;
        for (String fStr : owner.friends) {
            try {
                UUID fUuid = UUID.fromString(fStr);
                if (isMutualFriend(ownerUuid, fUuid)) count++;
            } catch (IllegalArgumentException ignored) {
            }
        }
        return count;
    }

    public static synchronized int countIncomingFriendRequests(ProfileData owner) {
        if (owner == null || owner.uuid == null || owner.uuid.isEmpty()) return 0;
        UUID ownerUuid = parseUuidOrNull(owner.uuid);
        if (ownerUuid == null) return 0;
        int count = 0;
        for (UUID otherUuid : ADDED_BY.getOrDefault(ownerUuid, Set.of())) {
            if (!hasFriend(owner, otherUuid.toString())) {
                count++;
            }
        }
        return count;
    }

    public static synchronized List<ProfileData> getAllDirectoryProfiles(MinecraftServer server) {
        Map<UUID, ProfileData> map = new LinkedHashMap<>();
        if (server != null) {
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                ProfileData pd = getOrCreate(sp.getUUID(), sp.getName().getString());
                map.put(sp.getUUID(), pd);
            }
        }
        for (var e : CACHE.entrySet()) {
            if (e.getValue() != null && e.getValue().name != null && !e.getValue().name.isBlank()) {
                map.putIfAbsent(e.getKey(), e.getValue());
            }
        }
        for (String wName : LhtrkAccessMod.getAllWhitelistedNames()) {
            ProfileData byName = findByName(wName);
            if (byName != null && byName.uuid != null && !byName.uuid.isEmpty()) {
                try {
                    map.putIfAbsent(UUID.fromString(byName.uuid), byName);
                } catch (IllegalArgumentException ignored) {
                }
                continue;
            }
            LhtrkAccessMod.SubscriberEntry sub = LhtrkAccessMod.findWhitelistedByName(wName);
            if (sub != null && sub.uuid != null && !sub.uuid.isBlank()) {
                try {
                    UUID u = UUID.fromString(sub.uuid.trim());
                    ProfileData created = getOrCreate(u, sub.name);
                    created.stats.role = LhtrkAccessMod.getRoleForUuidOrName(u, sub.name);
                    save(created);
                    saveIndex();
                    map.putIfAbsent(u, created);
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        return new ArrayList<>(map.values());
    }

    // ==================== PRIVATE MESSAGES (DMs / ПП) ====================

    private static Path dmThreadFile(UUID a, UUID b) {
        if (dmsDir == null || a == null || b == null) return null;
        String sa = a.toString();
        String sb = b.toString();
        String name = (sa.compareTo(sb) <= 0) ? (sa + "_" + sb + ".json") : (sb + "_" + sa + ".json");
        return dmsDir.resolve(name);
    }

    public static synchronized DmThread loadDmThread(UUID a, UUID b) {
        Path file = dmThreadFile(a, b);
        if (file != null && Files.exists(file)) {
            try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                DmThread thread = GSON.fromJson(r, DmThread.class);
                if (thread != null) {
                    if (thread.messages == null) thread.messages = new ArrayList<>();
                    return thread;
                }
            } catch (IOException | JsonParseException e) {
                LhtrkProfileMod.LOGGER.error("Помилка читання ПП " + file.getFileName(), e);
            }
        }
        DmThread empty = new DmThread();
        if (a != null && b != null) {
            String sa = a.toString();
            String sb = b.toString();
            empty.userA = sa.compareTo(sb) <= 0 ? sa : sb;
            empty.userB = sa.compareTo(sb) <= 0 ? sb : sa;
        }
        return empty;
    }

    private static synchronized void saveDmThread(UUID a, UUID b, DmThread thread) {
        Path file = dmThreadFile(a, b);
        if (file == null || thread == null) return;
        LhtrkJson.writeAtomic(file, thread, GSON, LhtrkProfileMod.LOGGER, "ПП " + file.getFileName());
    }

    /**
     * Appends a DM to the canonical pair thread (trimmed to {@value #MAX_DM_MESSAGES}), persists it
     * atomically, and increments {@link #UNREAD_DM_CACHE} for the recipient.
     */
    public static synchronized DmMessage sendDm(ServerPlayer sender, ProfileData recipient, String text) {
        if (sender == null || recipient == null || recipient.uuid == null || text == null || text.isBlank()) return null;
        UUID senderUuid = sender.getUUID();
        UUID recipientUuid;
        try {
            recipientUuid = UUID.fromString(recipient.uuid);
        } catch (IllegalArgumentException e) {
            return null;
        }
        ProfileData senderProfile = getOrCreate(senderUuid, sender.getName().getString());
        DmThread thread = loadDmThread(senderUuid, recipientUuid);
        DmMessage msg = new DmMessage();
        msg.senderUuid = senderUuid.toString();
        msg.senderName = sender.getName().getString();
        msg.text = text;
        msg.timestampMs = System.currentTimeMillis();
        msg.read = false;
        msg.senderAvatar64 = "";
        thread.messages.add(msg);
        while (thread.messages.size() > MAX_DM_MESSAGES) {
            thread.messages.remove(0);
        }
        saveDmThread(senderUuid, recipientUuid, thread);
        recordUnread(recipientUuid, senderUuid);
        return msg;
    }

    static void recordUnread(UUID recipient, UUID sender) {
        if (recipient == null || sender == null) return;
        UNREAD_DM_CACHE.computeIfAbsent(recipient, k -> new ConcurrentHashMap<>())
                .merge(sender, 1, Integer::sum);
    }

    static void clearUnread(UUID reader, UUID partner) {
        if (reader == null || partner == null) return;
        Map<UUID, Integer> fromPartner = UNREAD_DM_CACHE.get(reader);
        if (fromPartner != null) {
            fromPartner.remove(partner);
            if (fromPartner.isEmpty()) {
                UNREAD_DM_CACHE.remove(reader, fromPartner);
            }
        }
    }

    /** Marks all unread messages from {@code partner} to {@code reader} as read and clears the unread cache entry. */
    public static synchronized int markDmsRead(UUID reader, UUID partner) {
        if (reader == null || partner == null) return 0;
        DmThread thread = loadDmThread(reader, partner);
        String partnerStr = partner.toString();
        int marked = 0;
        for (DmMessage m : thread.messages) {
            if (!m.read && partnerStr.equals(m.senderUuid)) {
                m.read = true;
                marked++;
            }
        }
        if (marked > 0) {
            saveDmThread(reader, partner, thread);
            clearUnread(reader, partner);
        }
        return marked;
    }

    public static synchronized int getUnreadDmCountFrom(UUID recipient, UUID partner) {
        if (recipient == null || partner == null) return 0;
        Map<UUID, Integer> unread = UNREAD_DM_CACHE.get(recipient);
        return unread != null ? unread.getOrDefault(partner, 0) : 0;
    }

    public static synchronized long getLastDmTimestamp(UUID a, UUID b) {
        Path file = dmThreadFile(a, b);
        if (file == null || !Files.exists(file)) return 0L;
        DmThread thread = loadDmThread(a, b);
        if (thread.messages.isEmpty()) return 0L;
        return thread.messages.get(thread.messages.size() - 1).timestampMs;
    }

    /**
     * Returns map of senderUuid -> unread message count for all unread DMs addressed to recipient.
     */
    public static synchronized Map<UUID, Integer> getUnreadDmCountsBySender(UUID recipient) {
        if (recipient == null) return new LinkedHashMap<>();
        Map<UUID, Integer> cached = UNREAD_DM_CACHE.get(recipient);
        return cached != null ? new LinkedHashMap<>(cached) : new LinkedHashMap<>();
    }

    public static synchronized int getTotalUnreadDms(UUID recipient) {
        if (recipient == null) return 0;
        int sum = 0;
        Map<UUID, Integer> cached = UNREAD_DM_CACHE.get(recipient);
        if (cached != null) {
            for (int c : cached.values()) {
                sum += c;
            }
        }
        return sum;
    }

    // ==================== INTERNAL PERSISTENCE & AVATAR .RGB MIGRATION ====================

    private static void rebuildUnreadDmCache() {
        UNREAD_DM_CACHE.clear();
        if (dmsDir == null || !Files.exists(dmsDir)) return;
        try (var stream = Files.list(dmsDir)) {
            for (Path p : stream.toList()) {
                if (!p.getFileName().toString().endsWith(".json")) continue;
                try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
                    DmThread thread = GSON.fromJson(r, DmThread.class);
                    if (thread == null || thread.messages == null) continue;
                    UUID a = parseUuidOrNull(thread.userA);
                    UUID b = parseUuidOrNull(thread.userB);
                    for (DmMessage m : thread.messages) {
                        if (m.read) continue;
                        UUID sender = parseUuidOrNull(m.senderUuid);
                        if (sender == null) continue;
                        UUID recipient = sender.equals(a) ? b : (sender.equals(b) ? a : null);
                        if (recipient == null) continue;
                        UNREAD_DM_CACHE.computeIfAbsent(recipient, k -> new ConcurrentHashMap<>())
                                .merge(sender, 1, Integer::sum);
                    }
                } catch (IOException | JsonParseException e) {
                    LhtrkProfileMod.LOGGER.error("Помилка читання ПП " + p.getFileName(), e);
                }
            }
        } catch (IOException e) {
            LhtrkProfileMod.LOGGER.error("Помилка читання папки ПП", e);
        }
    }

    private static void preloadExistingProfiles() {
        if (profilesDir == null || !Files.exists(profilesDir)) return;
        try (var stream = Files.list(profilesDir)) {
            for (Path p : stream.toList()) {
                String fn = p.getFileName().toString();
                if (!fn.endsWith(".json") || fn.equals("index.json")) continue;
                String stem = fn.substring(0, fn.length() - 5);
                try {
                    UUID u = UUID.fromString(stem);
                    getOrCreate(u, null);
                } catch (IllegalArgumentException ignored) {
                }
            }
        } catch (IOException e) {
            LhtrkProfileMod.LOGGER.error("Помилка читання папки профілів", e);
        }
    }

    private static Path profileFile(UUID uuid) {
        return profilesDir == null ? null : profilesDir.resolve(uuid.toString() + ".json");
    }

    private static void loadIndex(Logger logger) {
        if (indexPath == null || !Files.exists(indexPath)) return;
        try (Reader r = Files.newBufferedReader(indexPath, StandardCharsets.UTF_8)) {
            Map<String, String> raw = GSON.fromJson(r, new TypeToken<Map<String, String>>() {}.getType());
            if (raw != null) {
                for (var e : raw.entrySet()) {
                    try {
                        NAME_INDEX.put(e.getKey(), UUID.fromString(e.getValue()));
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
        } catch (IOException | JsonParseException e) {
            logger.error("Помилка читання lhtrk_profiles/index.json", e);
        }
    }

    private static void saveIndex() {
        if (indexPath == null) return;
        Path file = indexPath;
        Map<String, String> out = new LinkedHashMap<>();
        for (var e : NAME_INDEX.entrySet()) {
            out.put(e.getKey(), e.getValue().toString());
        }
        String json = GSON.toJson(out);
        submitIo(() -> LhtrkJson.writeStringAtomic(file, json, LhtrkProfileMod.LOGGER, "lhtrk_profiles/index.json"));
    }

    private static void loadBadges(Logger logger) {
        BADGES.clear();
        if (badgesPath != null && Files.exists(badgesPath)) {
            try (Reader r = Files.newBufferedReader(badgesPath, StandardCharsets.UTF_8)) {
                List<BadgeDef> list = GSON.fromJson(r, new TypeToken<List<BadgeDef>>() {}.getType());
                if (list != null) {
                    for (BadgeDef def : list) {
                        if (def.id != null && !def.id.isEmpty()) {
                            BADGES.put(def.id, def);
                        }
                    }
                }
            } catch (IOException | JsonParseException e) {
                logger.error("Помилка читання config/lhtrk_profile_badges.json", e);
            }
        }
        List<BadgeDef> defaults = List.of(
                new BadgeDef("event_winner", "Переможець івенту", "За перемогу в серверному івенті", "badge:event_winner", "#FEE440"),
                new BadgeDef("builder", "Архітектор", "За круті будівлі та внесок у вигляд сервера", "badge:builder", "#FF9F1C"),
                new BadgeDef("helper", "Опора Маяка", "За активну допомогу гравцям і стафу", "badge:helper", "#00F5D4"),
                new BadgeDef("og", "Старожил", "Гравець зі старту сезону Маяка", "badge:og", "#FF5555"),
                new BadgeDef("bug_hunter", "Шукач багів", "За знайдений та зарепорчений баг", "badge:bug_hunter", "#C77DFF"),
                new BadgeDef("explorer", "Першовідкривач", "За дослідження найвіддаленіших куточків світу", "badge:explorer", "#38BDF8"),
                new BadgeDef("redstoner", "Інженер редстоуну", "За складні механізми, ферми та автоматизацію", "badge:redstoner", "#EF4444"),
                new BadgeDef("trader", "Купець Маяка", "За розвиток торгівлі та економіки сервера", "badge:trader", "#4ADE80"),
                new BadgeDef("artist", "Митець", "За мап-арти, декор і творчий вклад", "badge:artist", "#EF7FAA"),
                new BadgeDef("chronicle", "Літописець", "За яскраву РП-історію та участь у лорі Маяка", "badge:chronicle", "#E8B96A")
        );
        boolean added = false;
        for (BadgeDef def : defaults) {
            if (!BADGES.containsKey(def.id)) {
                BADGES.put(def.id, def);
                added = true;
            }
        }
        if (added) {
            saveBadges(logger);
        }
    }

    private static void saveBadges(Logger logger) {
        if (badgesPath == null) return;
        LhtrkJson.writeAtomic(badgesPath, new ArrayList<>(BADGES.values()), GSON, LhtrkProfileMod.LOGGER, "config/lhtrk_profile_badges.json");
    }

    private static UUID parseUuidOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void indexFriends(ProfileData data) {
        if (data == null || data.friends == null) return;
        UUID owner = parseUuidOrNull(data.uuid);
        if (owner == null) return;
        for (String friend : data.friends) {
            UUID target = parseUuidOrNull(friend);
            if (target != null) {
                ADDED_BY.computeIfAbsent(target, k -> ConcurrentHashMap.newKeySet()).add(owner);
            }
        }
    }

    private static void loadOrMigrateAvatarPixels(ProfileData data) {
        if (profilesDir == null) return;
        UUID uuid = parseUuidOrNull(data.uuid);
        if (uuid == null) return;
        Path rgb = profilesDir.resolve(uuid + ".rgb");
        if (Files.exists(rgb)) {
            List<Integer> loaded = readAvatarPixels(rgb);
            if (loaded != null) {
                data.avatarPixels = loaded;
                return;
            }
        }
        if (data.avatarPixels != null
                && (data.avatarPixels.size() == 65536 || data.avatarPixels.size() == 4096 || data.avatarPixels.size() == 256)) {
            data.avatarPixels = normalizeAvatarPixels(data.avatarPixels);
            saveAvatarPixels(data);
        }
    }

    static List<Integer> normalizeAvatarPixels(List<Integer> pixels) {
        if (pixels == null) return new ArrayList<>();
        if (pixels.size() == 65536 || pixels.isEmpty()) return new ArrayList<>(pixels);
        if (pixels.size() == 4096 || pixels.size() == 256) {
            int oldSide = pixels.size() == 4096 ? 64 : 16;
            int factor = 256 / oldSide;
            List<Integer> out = new ArrayList<>(65536);
            for (int y = 0; y < 256; y++) {
                for (int x = 0; x < 256; x++) {
                    Integer v = pixels.get((y / factor) * oldSide + (x / factor));
                    out.add(v != null ? v : 0);
                }
            }
            return out;
        }
        return new ArrayList<>(pixels);
    }

    static List<Integer> readAvatarPixels(Path file) {
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(Files.newInputStream(file)))) {
            byte[] bytes = in.readAllBytes();
            if (bytes.length % 3 != 0) return null;
            List<Integer> out = new ArrayList<>(bytes.length / 3);
            for (int i = 0; i < bytes.length; i += 3) {
                out.add(((bytes[i] & 0xFF) << 16) | ((bytes[i + 1] & 0xFF) << 8) | (bytes[i + 2] & 0xFF));
            }
            return out;
        } catch (IOException e) {
            LhtrkProfileMod.LOGGER.error("Помилка читання аватарки " + file.getFileName(), e);
            return null;
        }
    }

    static void writeAvatarPixels(Path file, List<Integer> pixels) {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(tmp)))) {
                for (Integer pixel : pixels) {
                    int rgb = pixel != null ? pixel : 0;
                    out.writeByte((rgb >> 16) & 0xFF);
                    out.writeByte((rgb >> 8) & 0xFF);
                    out.writeByte(rgb & 0xFF);
                }
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LhtrkProfileMod.LOGGER.error("Помилка запису аватарки " + file.getFileName(), e);
        }
    }

    static String serializeProfileForSave(ProfileData data) {
        return GSON_PROFILE_SAVE.toJson(data);
    }
}
