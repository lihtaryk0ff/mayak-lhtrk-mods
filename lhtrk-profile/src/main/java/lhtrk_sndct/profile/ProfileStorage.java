package lhtrk_sndct.profile;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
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
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public final class ProfileStorage {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Gson GSON_COMPACT = new GsonBuilder().disableHtmlEscaping().create();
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
    private static final java.util.concurrent.ExecutorService IO_EXECUTOR = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lhtrk-profile-io");
        t.setDaemon(true);
        return t;
    });

    private ProfileStorage() {
    }

    public static class WallComment {
        public String authorUuid = "";
        public String authorName = "";
        public String text = "";
        public long timestampMs = 0L;
        public String authorAvatar64 = ""; // Base64-encoded 64x64 RGB snapshot of author's avatar
    }

    public static class DmMessage {
        public String senderUuid = "";
        public String senderName = "";
        public String text = "";
        public long timestampMs = 0L;
        public boolean read = false;
        public String senderAvatar64 = "";
    }

    public static class DmThread {
        public String userA = "";
        public String userB = "";
        public List<DmMessage> messages = new ArrayList<>();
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
        public List<String> friends = new ArrayList<>();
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
        dmsDir = profilesDir.resolve("dms");
        indexPath = profilesDir.resolve("index.json");
        badgesPath = configDir.resolve("lhtrk_profile_badges.json");
        CACHE.clear();
        NAME_INDEX.clear();
        loadBadges(logger);
        loadIndex(logger);
        preloadExistingProfiles();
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
            if (data.theme == null || (!data.theme.equals("light") && !data.theme.equals("dark")
                    && !data.theme.equals("midnight") && !data.theme.equals("book") && !data.theme.equals("grimoire"))) {
                data.theme = "dark";
            }
            normalizeShowcaseSlots(data.showcaseAdvancements);
            normalizeShowcaseSlots(data.showcaseBadges);
            CACHE.put(uuid, data);
        } else {
            if (data.friends == null) data.friends = new ArrayList<>();
            normalizeShowcaseSlots(data.showcaseAdvancements);
            normalizeShowcaseSlots(data.showcaseBadges);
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

    public static synchronized void updateSnapshot(ServerPlayer player) {
        updateSnapshot(player, false);
    }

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

    public static synchronized void save(ProfileData data) {
        if (profilesDir == null || data.uuid == null || data.uuid.isEmpty()) return;
        Path file = profilesDir.resolve(data.uuid + ".json");
        String json = GSON_COMPACT.toJson(data);
        IO_EXECUTOR.submit(() -> writeStringAtomic(file, json, "профілю " + data.uuid));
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
            save(owner);
            return true;
        }
        return false;
    }

    public static synchronized boolean removeFriend(ProfileData owner, String targetUuid) {
        if (owner == null || owner.friends == null || targetUuid == null) return false;
        boolean removed = owner.friends.remove(targetUuid);
        if (removed) {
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
        int count = 0;
        for (ProfileData other : CACHE.values()) {
            if (other == null || owner.uuid.equals(other.uuid)) continue;
            if (hasFriend(other, owner.uuid) && !hasFriend(owner, other.uuid)) {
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
        writeJsonAtomic(file, thread, "ПП " + file.getFileName());
    }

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
        msg.senderAvatar64 = AvatarManager.snapshotAvatar64Base64(senderProfile);
        thread.messages.add(msg);
        while (thread.messages.size() > MAX_DM_MESSAGES) {
            thread.messages.remove(0);
        }
        saveDmThread(senderUuid, recipientUuid, thread);
        return msg;
    }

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
        }
        return marked;
    }

    public static synchronized int getUnreadDmCountFrom(UUID recipient, UUID partner) {
        if (recipient == null || partner == null) return 0;
        Path file = dmThreadFile(recipient, partner);
        if (file == null || !Files.exists(file)) return 0;
        DmThread thread = loadDmThread(recipient, partner);
        String partnerStr = partner.toString();
        int unread = 0;
        for (DmMessage m : thread.messages) {
            if (!m.read && partnerStr.equals(m.senderUuid)) unread++;
        }
        return unread;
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
        Map<UUID, Integer> result = new LinkedHashMap<>();
        if (recipient == null || dmsDir == null || !Files.exists(dmsDir)) return result;
        String recStr = recipient.toString();
        try (var stream = Files.list(dmsDir)) {
            for (Path p : stream.toList()) {
                String fn = p.getFileName().toString();
                if (!fn.endsWith(".json") || !fn.contains(recStr)) continue;
                try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
                    DmThread thread = GSON.fromJson(r, DmThread.class);
                    if (thread == null || thread.messages == null) continue;
                    for (DmMessage m : thread.messages) {
                        if (!m.read && m.senderUuid != null && !m.senderUuid.equals(recStr)) {
                            try {
                                UUID su = UUID.fromString(m.senderUuid);
                                result.merge(su, 1, Integer::sum);
                            } catch (IllegalArgumentException ignored) {
                            }
                        }
                    }
                } catch (IOException | JsonParseException e) {
                    LhtrkProfileMod.LOGGER.error("Помилка читання ПП " + p.getFileName(), e);
                }
            }
        } catch (IOException e) {
            LhtrkProfileMod.LOGGER.error("Помилка читання папки ПП", e);
        }
        return result;
    }

    public static synchronized int getTotalUnreadDms(UUID recipient) {
        int sum = 0;
        for (int c : getUnreadDmCountsBySender(recipient).values()) {
            sum += c;
        }
        return sum;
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
        IO_EXECUTOR.submit(() -> writeStringAtomic(file, json, "lhtrk_profiles/index.json"));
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
        writeJsonAtomic(badgesPath, new ArrayList<>(BADGES.values()), "config/lhtrk_profile_badges.json");
    }

    private static void writeJsonAtomic(Path file, Object data, String label) {
        writeJsonAtomic(file, data, label, GSON);
    }

    private static void writeStringAtomic(Path file, String content, String label) {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LhtrkProfileMod.LOGGER.error("Помилка запису " + label, e);
        }
    }

    private static void writeJsonAtomic(Path file, Object data, String label, Gson gson) {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                gson.toJson(data, w);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LhtrkProfileMod.LOGGER.error("Помилка запису " + label, e);
        }
    }
}
