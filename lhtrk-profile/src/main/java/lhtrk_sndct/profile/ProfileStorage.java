package lhtrk_sndct.profile;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import lhtrk_sndct.access.LhtrkAccessMod;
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

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public final class ProfileStorage {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final int MAX_WALL_COMMENTS = 21;
    public static final long WALL_COOLDOWN_MS = 24L * 60L * 60L * 1000L;

    private static Path profilesDir;
    private static Path indexPath;
    private static Path badgesPath;

    private static final Map<String, UUID> NAME_INDEX = new LinkedHashMap<>();
    private static final Map<UUID, ProfileData> CACHE = new LinkedHashMap<>();
    private static final Map<String, BadgeDef> BADGES = new LinkedHashMap<>();

    private ProfileStorage() {
    }

    public static class WallComment {
        public String authorUuid = "";
        public String authorName = "";
        public String text = "";
        public long timestampMs = 0L;
        public String authorAvatar64 = ""; // Base64-encoded 64x64 RGB snapshot of author's avatar
    }

    public static class StatsSnapshot {
        public long playTimeMinutes = 0L;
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

    public static class ProfileData {
        public String uuid = "";
        public String name = "";
        public String bio = "";
        public String rpBio = "";
        public String title = "";
        public String pinnedBadge = "";
        public String accentColor = "#EF7FAA";
        public String theme = "dark";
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
        public List<WallComment> wall = new ArrayList<>();
        public Map<String, Long> wallCooldowns = new LinkedHashMap<>();
        public StatsSnapshot stats = new StatsSnapshot();
    }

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

    public static synchronized void init(MinecraftServer server, Logger logger) {
        Path configDir = server.getServerDirectory().resolve("config");
        profilesDir = configDir.resolve("lhtrk_profiles");
        indexPath = profilesDir.resolve("index.json");
        badgesPath = configDir.resolve("lhtrk_profile_badges.json");
        CACHE.clear();
        NAME_INDEX.clear();
        loadBadges(logger);
        loadIndex(logger);
    }

    public static synchronized void reloadBadges(Logger logger) {
        if (badgesPath != null) {
            loadBadges(logger);
        }
    }

    public static synchronized ProfileData getOrCreate(UUID uuid, String name) {
        ProfileData data = CACHE.get(uuid);
        if (data == null) {
            Path file = profileFile(uuid);
            if (file != null && Files.exists(file)) {
                try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    data = GSON.fromJson(r, ProfileData.class);
                } catch (IOException ignored) {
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
            if (data.avatarPixels == null) data.avatarPixels = new ArrayList<>();
            if (data.avatarUrl == null) data.avatarUrl = "";
            if (data.rpBio == null) data.rpBio = "";
            if (data.wall == null) data.wall = new ArrayList<>();
            if (data.wallCooldowns == null) data.wallCooldowns = new LinkedHashMap<>();
            if (data.stats == null) data.stats = new StatsSnapshot();
            if (data.accentColor == null || data.accentColor.isEmpty()) data.accentColor = "#EF7FAA";
            if (data.theme == null || (!data.theme.equals("light") && !data.theme.equals("dark")
                    && !data.theme.equals("midnight") && !data.theme.equals("book") && !data.theme.equals("grimoire"))) {
                data.theme = "dark";
            }
            CACHE.put(uuid, data);
        }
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
        return CACHE.values().stream()
                .map(p -> p.name)
                .filter(n -> n != null && !n.isEmpty())
                .toList();
    }

    public static synchronized void updateSnapshot(ServerPlayer player) {
        MinecraftServer server = player.level().getServer();
        ProfileData data = getOrCreate(player.getUUID(), player.getName().getString());
        long now = System.currentTimeMillis();
        if (data.firstJoinedMs <= 0L) {
            data.firstJoinedMs = now;
        }
        data.lastSeenMs = now;

        ServerStatsCounter sc = player.getStats();
        StatsSnapshot s = data.stats;
        s.playTimeMinutes = sc.getValue(Stats.CUSTOM.get(Stats.PLAY_TIME)) / 1200L;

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
            placed += sc.getValue(Stats.ITEM_USED.get(block.asItem()));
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
        saveIndex();
    }

    public static synchronized void save(ProfileData data) {
        if (profilesDir == null || data.uuid == null || data.uuid.isEmpty()) return;
        try {
            Files.createDirectories(profilesDir);
            Path file = profilesDir.resolve(data.uuid + ".json");
            try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                GSON.toJson(data, w);
            }
        } catch (IOException ignored) {
        }
    }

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
        } catch (IOException e) {
            logger.error("Помилка читання lhtrk_profiles/index.json", e);
        }
    }

    private static void saveIndex() {
        if (indexPath == null) return;
        try {
            Files.createDirectories(profilesDir);
            Map<String, String> out = new LinkedHashMap<>();
            for (var e : NAME_INDEX.entrySet()) {
                out.put(e.getKey(), e.getValue().toString());
            }
            try (Writer w = Files.newBufferedWriter(indexPath, StandardCharsets.UTF_8)) {
                GSON.toJson(out, w);
            }
        } catch (IOException ignored) {
        }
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
            } catch (IOException e) {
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
        try {
            Files.createDirectories(badgesPath.getParent());
            try (Writer w = Files.newBufferedWriter(badgesPath, StandardCharsets.UTF_8)) {
                GSON.toJson(new ArrayList<>(BADGES.values()), w);
            }
        } catch (IOException e) {
            logger.error("Помилка запису config/lhtrk_profile_badges.json", e);
        }
    }
}
