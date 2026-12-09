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
    }

    public static class StatsSnapshot {
        public long playTimeMinutes = 0L;
        public int advancements = 0;
        public long blocksBroken = 0L;
        public long blocksPlaced = 0L;
        public long walkMeters = 0L;
        public long elytraMeters = 0L;
        public int mobKills = 0;
        public int deaths = 0;
        public int diamondsMined = 0;
        public int debrisMined = 0;
        public String role = "guest";
        public String lastWorld = "mayak:mayak";
    }

    public static class ProfileData {
        public String uuid = "";
        public String name = "";
        public String bio = "";
        public String title = "";
        public String pinnedBadge = "";
        public String accentColor = "#00F5D4";
        public long firstJoinedMs = 0L;
        public long lastSeenMs = 0L;
        public List<String> customBadges = new ArrayList<>();
        public List<String> hiddenStats = new ArrayList<>();
        public List<String> showcaseAdvancements = new ArrayList<>();
        public List<String> earnedAdvancementIds = new ArrayList<>();
        public List<WallComment> wall = new ArrayList<>();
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
            if (data.hiddenStats == null) data.hiddenStats = new ArrayList<>();
            if (data.showcaseAdvancements == null) data.showcaseAdvancements = new ArrayList<>();
            if (data.earnedAdvancementIds == null) data.earnedAdvancementIds = new ArrayList<>();
            if (data.wall == null) data.wall = new ArrayList<>();
            if (data.stats == null) data.stats = new StatsSnapshot();
            if (data.accentColor == null || data.accentColor.isEmpty()) data.accentColor = "#00F5D4";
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
        List<String> challenges = new ArrayList<>();
        List<String> goals = new ArrayList<>();
        List<String> tasks = new ArrayList<>();
        if (server != null) {
            for (AdvancementHolder holder : server.getAdvancements().getAllAdvancements()) {
                if (holder.value().display().isPresent() && player.getAdvancements().getOrStartProgress(holder).isDone()) {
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
        s.advancements = advDone;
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

    public static synchronized void addWallComment(ProfileData target, ServerPlayer author, String text) {
        WallComment c = new WallComment();
        c.authorUuid = author.getUUID().toString();
        c.authorName = author.getName().getString();
        c.text = text;
        c.timestampMs = System.currentTimeMillis();
        target.wall.add(0, c);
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
        if (BADGES.isEmpty()) {
            BADGES.put("event_winner", new BadgeDef("event_winner", "🏆 Переможець івенту", "За перемогу в серверному івенті", "minecraft:gold_ingot", "#FEE440"));
            BADGES.put("builder", new BadgeDef("builder", "🧱 Архітектор", "За круті будівлі та внесок у вигляд сервера", "minecraft:bricks", "#FF9F1C"));
            BADGES.put("helper", new BadgeDef("helper", "💎 Опора Маяка", "За активну допомогу гравцям і стафу", "minecraft:diamond", "#00F5D4"));
            BADGES.put("og", new BadgeDef("og", "🔥 Старожил", "Гравець зі старту сезону Маяка", "minecraft:campfire", "#FF5555"));
            BADGES.put("bug_hunter", new BadgeDef("bug_hunter", "🐛 Шукач багів", "За знайдений та зарепорчений баг", "minecraft:spider_eye", "#C77DFF"));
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
