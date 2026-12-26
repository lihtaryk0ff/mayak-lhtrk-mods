package lhtrk_sndct.zones;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import lhtrk_sndct.core.LhtrkJson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Leaderless cooperative system ({@code /coop}, {@code /кооп}) owned by {@code lhtrk-zones}.
 *
 * <p><b>Data file owned:</b> {@code config/lhtrk_coops.json} (written atomically via {@link LhtrkJson}).
 *
 * <p><b>Key invariants &amp; anti-abuse rules:</b>
 * <ul>
 *   <li><b>Leaderless &amp; 1 coop per player:</b> Up to {@code maxMembers} (default 4) equal
 *       members; no leader role exists. Disbands automatically if membership drops to &le; 1.</li>
 *   <li><b>2-player creation vs. unanimous voting:</b> Creating a new 2-player coop uses a direct
 *       in-memory {@link PendingInvite} ({@code /coop invite} &rarr; {@code /coop accept}).
 *       Adding a 3rd/4th member or kicking a member ({@code /coop kick}) requires a 100% unanimous
 *       {@link CoopVote} among all eligible members within {@code voteHours} (default 24 h);
 *       any single {@code no} vote immediately cancels the proposal.</li>
 *   <li><b>7-day anti-abuse cooldowns:</b> Leaving or being kicked applies a configurable
 *       {@code leaveCooldownDays} (default 7 days) join cooldown in {@code leaveCooldowns}.
 *       New players (&lt; {@code newbieMinDays}, default 7 days since {@code firstSeenMs}) cannot
 *       join a cooperative whose effective max zone level exceeds Level 1.</li>
 * </ul>
 *
 * <p>All state-mutating and query methods are {@code synchronized} on this manager instance.
 */
public final class CoopManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("lhtrk_zones_coop");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final long DAY_MS = 86_400_000L;
    private static final long HOUR_MS = 3_600_000L;

    /** Persisted root state serialized to {@code config/lhtrk_coops.json}. */
    public static class CoopsState {
        public List<CoopEntry> coops = new ArrayList<>();
        public Map<String, Long> leaveCooldowns = new HashMap<>(); // uuid -> expiresAtMs
        public Map<String, Long> firstSeenMs = new HashMap<>();    // uuid -> first join timestamp
    }

    /** Single cooperative record with organizer, members (up to 6), and active unanimous votes. */
    public static class CoopEntry {
        public String id;
        public String name;
        public String leaderUuid;
        public long createdAtMs;
        public List<String> memberUuids = new ArrayList<>();
        public Map<String, String> memberNames = new LinkedHashMap<>();
        public Map<String, Long> memberJoinedAtMs = new HashMap<>();
        public Map<String, String> memberSpecs = new HashMap<>();
        public List<CoopVote> activeVotes = new ArrayList<>();
        public Map<String, Long> kickVoteCooldowns = new HashMap<>(); // targetUuid -> expiresAtMs (24h)

        public boolean hasMember(UUID uuid) {
            return uuid != null && memberUuids != null && memberUuids.contains(uuid.toString());
        }

        public boolean isLeader(UUID uuid) {
            return uuid != null && leaderUuid != null && leaderUuid.equals(uuid.toString());
        }

        public String displayNameOf(String uuidStr) {
            if (memberNames != null && memberNames.containsKey(uuidStr)) {
                return memberNames.get(uuidStr);
            }
            return uuidStr;
        }
    }

    /** Active unanimous {@code INVITE} or {@code KICK} proposal with a 24 h default TTL. */
    public static class CoopVote {
        public String id;
        public String type; // "INVITE" or "KICK"
        public String targetUuid;
        public String targetName;
        public String initiatorUuid;
        public long createdAtMs;
        public long expiresAtMs;
        public Set<String> yesVotes = new HashSet<>();
        public Set<String> noVotes = new HashSet<>();
    }

    /** In-memory pending invite awaiting {@code /coop accept} from the target player. */
    public static class PendingInvite {
        public String coopId; // null if creating a new 2-player coop
        public String coopName;
        public String inviterUuid;
        public String inviterName;
        public String targetUuid;
        public String targetName;
        public long expiresAtMs;
    }

    public record ActionResult(boolean ok, String message, CoopEntry coop, CoopVote vote, PendingInvite invite) {
        public static ActionResult fail(String msg) {
            return new ActionResult(false, msg, null, null, null);
        }

        public static ActionResult ok(String msg) {
            return new ActionResult(true, msg, null, null, null);
        }

        public static ActionResult ok(String msg, CoopEntry coop) {
            return new ActionResult(true, msg, coop, null, null);
        }
    }

    private Path storagePath;
    private CoopsState state = new CoopsState();
    private final Map<String, PendingInvite> pendingInvitesByTarget = new HashMap<>();

    public synchronized void init(Path path) {
        this.storagePath = path;
        this.pendingInvitesByTarget.clear();
        reload();
    }

    public synchronized void reload() {
        if (storagePath == null) return;
        if (!Files.exists(storagePath)) {
            save();
            return;
        }
        try (Reader reader = Files.newBufferedReader(storagePath, StandardCharsets.UTF_8)) {
            CoopsState loaded = GSON.fromJson(reader, CoopsState.class);
            if (loaded != null) {
                if (loaded.coops == null) loaded.coops = new ArrayList<>();
                if (loaded.leaveCooldowns == null) loaded.leaveCooldowns = new HashMap<>();
                if (loaded.firstSeenMs == null) loaded.firstSeenMs = new HashMap<>();
                for (CoopEntry c : loaded.coops) {
                    if (c.memberUuids == null) c.memberUuids = new ArrayList<>();
                    if (c.memberNames == null) c.memberNames = new LinkedHashMap<>();
                    if (c.memberJoinedAtMs == null) c.memberJoinedAtMs = new HashMap<>();
                    if (c.memberSpecs == null) c.memberSpecs = new HashMap<>();
                    if (c.activeVotes == null) c.activeVotes = new ArrayList<>();
                    if (c.kickVoteCooldowns == null) c.kickVoteCooldowns = new HashMap<>();
                    for (String mu : c.memberUuids) {
                        c.memberJoinedAtMs.putIfAbsent(mu, c.createdAtMs);
                    }
                    if ((c.leaderUuid == null || !c.memberUuids.contains(c.leaderUuid)) && !c.memberUuids.isEmpty()) {
                        c.leaderUuid = c.memberUuids.get(0);
                    }
                }
                this.state = loaded;
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Помилка читання config/lhtrk_coops.json", e);
        }
    }

    public synchronized void save() {
        if (storagePath == null) return;
        LhtrkJson.writeAtomic(storagePath, state, GSON, LOGGER, "config/lhtrk_coops.json");
    }

    public synchronized void recordFirstSeen(UUID uuid, String name, long nowMs, long externalFirstJoinedMs) {
        if (uuid == null) return;
        String u = uuid.toString();
        boolean changed = false;
        long existing = state.firstSeenMs.getOrDefault(u, 0L);
        long candidate = externalFirstJoinedMs > 0 ? externalFirstJoinedMs : nowMs;
        if (existing <= 0L || (externalFirstJoinedMs > 0 && externalFirstJoinedMs < existing)) {
            state.firstSeenMs.put(u, candidate);
            changed = true;
        }
        CoopEntry coop = findByMember(uuid);
        if (coop != null && name != null && !name.isBlank() && !name.equals(coop.memberNames.get(u))) {
            coop.memberNames.put(u, name);
            changed = true;
        }
        if (changed) save();
    }

    public synchronized long getFirstSeenMs(UUID uuid) {
        if (uuid == null) return 0L;
        return state.firstSeenMs.getOrDefault(uuid.toString(), 0L);
    }

    public synchronized long getLeaveCooldownRemainingMs(UUID uuid, long nowMs) {
        if (uuid == null) return 0L;
        long until = state.leaveCooldowns.getOrDefault(uuid.toString(), 0L);
        return Math.max(0L, until - nowMs);
    }

    public synchronized CoopEntry findByMember(UUID uuid) {
        if (uuid == null) return null;
        String u = uuid.toString();
        for (CoopEntry c : state.coops) {
            if (c.memberUuids != null && c.memberUuids.contains(u)) {
                return c;
            }
        }
        return null;
    }

    public synchronized CoopEntry findById(String id) {
        if (id == null) return null;
        for (CoopEntry c : state.coops) {
            if (id.equals(c.id)) return c;
        }
        return null;
    }

    public synchronized List<CoopEntry> getCoopsSnapshot() {
        return List.copyOf(state.coops);
    }

    public synchronized boolean areCoopMates(UUID a, UUID b) {
        if (a == null || b == null) return false;
        if (a.equals(b)) return true;
        CoopEntry ca = findByMember(a);
        return ca != null && ca.hasMember(b);
    }

    public synchronized boolean cleanupExpired(long nowMs) {
        boolean changed = false;
        for (CoopEntry c : state.coops) {
            if (c.activeVotes != null && c.activeVotes.removeIf(v -> v.expiresAtMs > 0 && v.expiresAtMs <= nowMs)) {
                changed = true;
            }
            if (c.kickVoteCooldowns != null && c.kickVoteCooldowns.entrySet().removeIf(e -> e.getValue() <= nowMs)) {
                changed = true;
            }
        }
        pendingInvitesByTarget.entrySet().removeIf(e -> e.getValue().expiresAtMs <= nowMs);
        if (state.leaveCooldowns.entrySet().removeIf(e -> e.getValue() <= nowMs)) {
            changed = true;
        }
        if (changed) save();
        return changed;
    }

    /**
     * Immediately creates a 1-member cooperative with {@code creatorUuid} as organizer.
     */
    public synchronized ActionResult createCoop(UUID creatorUuid, String creatorName, String requestedName, long nowMs) {
        cleanupExpired(nowMs);
        if (findByMember(creatorUuid) != null) {
            return ActionResult.fail("◇ Ти вже перебуваєш у кооперативі.");
        }
        long cd = getLeaveCooldownRemainingMs(creatorUuid, nowMs);
        if (cd > 0) {
            long days = Math.max(1L, (cd + DAY_MS - 1) / DAY_MS);
            return ActionResult.fail("◇ У тебе діє кулдаун після виходу з кооперативу (~" + days + " дн.).");
        }
        String cleanName = requestedName == null ? "" : requestedName.trim();
        if (cleanName.length() < 2 || cleanName.length() > 32) {
            return ActionResult.fail("◇ Назва кооперативу має містити від 2 до 32 символів.");
        }
        CoopEntry coop = new CoopEntry();
        coop.id = "coop_" + UUID.randomUUID().toString().substring(0, 8);
        coop.name = cleanName;
        coop.leaderUuid = creatorUuid.toString();
        coop.createdAtMs = nowMs;
        coop.memberUuids.add(creatorUuid.toString());
        coop.memberNames.put(creatorUuid.toString(), creatorName);
        coop.memberJoinedAtMs.put(creatorUuid.toString(), nowMs);
        state.coops.add(coop);
        save();
        return ActionResult.ok("✦ Кооператив «" + coop.name + "» створено! Ти — організатор.", coop);
    }

    /** Updates a coop member's chosen specialization (or clears it when blank). */
    public synchronized ActionResult setMemberSpec(UUID actorUuid, String spec) {
        CoopEntry coop = findByMember(actorUuid);
        if (coop == null) {
            return ActionResult.fail("◇ Ти не перебуваєш у кооперативі.");
        }
        if (coop.memberSpecs == null) coop.memberSpecs = new HashMap<>();
        String clean = (spec == null) ? "" : spec.trim();
        if (clean.isEmpty()) {
            coop.memberSpecs.remove(actorUuid.toString());
            save();
            return ActionResult.ok("◇ Спеціалізацію очищено.", coop);
        }
        coop.memberSpecs.put(actorUuid.toString(), clean.length() > 24 ? clean.substring(0, 24) : clean);
        save();
        return ActionResult.ok("✦ Твоя спеціалізація в коопі: " + clean, coop);
    }

    /**
     * Organizer-only rename of an existing cooperative.
     */
    public synchronized ActionResult renameCoop(UUID actorUuid, String newName, long nowMs) {
        cleanupExpired(nowMs);
        CoopEntry coop = findByMember(actorUuid);
        if (coop == null) {
            return ActionResult.fail("◇ Ти не перебуваєш у кооперативі.");
        }
        if (!coop.isLeader(actorUuid)) {
            return ActionResult.fail("◇ Перейменувати кооператив може лише організатор.");
        }
        String clean = newName == null ? "" : newName.trim();
        if (clean.length() < 2 || clean.length() > 32) {
            return ActionResult.fail("◇ Назва кооперативу має містити від 2 до 32 символів.");
        }
        coop.name = clean;
        save();
        return ActionResult.ok("✦ Кооператив перейменовано на «" + clean + "».", coop);
    }

    /**
     * Organizer-only manual leadership transfer to another member of the cooperative.
     */
    public synchronized ActionResult transferLeadership(UUID actorUuid, String targetNameOrUuid) {
        CoopEntry coop = findByMember(actorUuid);
        if (coop == null) {
            return ActionResult.fail("◇ Ти не перебуваєш у кооперативі.");
        }
        if (!coop.isLeader(actorUuid)) {
            return ActionResult.fail("◇ Передати лідерство може лише поточний організатор.");
        }
        String targetUuidStr = resolveMemberUuid(coop, targetNameOrUuid);
        if (targetUuidStr == null) {
            return ActionResult.fail("◇ Гравця '" + targetNameOrUuid + "' немає у твоєму кооперативі.");
        }
        if (targetUuidStr.equals(actorUuid.toString())) {
            return ActionResult.fail("◇ Ти вже є організатором цього кооперативу.");
        }
        coop.leaderUuid = targetUuidStr;
        save();
        return ActionResult.ok("✦ Лідерство в кооперативі «" + coop.name + "» передано гравцю " + coop.displayNameOf(targetUuidStr) + ".", coop);
    }

    /**
     * Initiates a direct invite (organizer or new 2-player coop) or starts a unanimous
     * {@code INVITE} vote (non-organizer inside an existing coop), enforcing member cap (default 6),
     * 7-day leave cooldowns, and the 7-day newbie guard for coops with Level 2+ zones.
     */
    public synchronized ActionResult invite(
            UUID inviterUuid, String inviterName,
            UUID targetUuid, String targetName,
            String requestedCoopName,
            int maxMembers, int voteHours, int newbieMinDays,
            int coopMaxZoneLevel, long nowMs
    ) {
        cleanupExpired(nowMs);
        if (inviterUuid.equals(targetUuid)) {
            return ActionResult.fail("◇ Не можна запросити самого себе в кооператив.");
        }
        if (findByMember(targetUuid) != null) {
            return ActionResult.fail("◇ Гравець " + targetName + " вже перебуває в іншому кооперативі.");
        }
        long targetCd = getLeaveCooldownRemainingMs(targetUuid, nowMs);
        if (targetCd > 0) {
            long days = Math.max(1L, (targetCd + DAY_MS - 1) / DAY_MS);
            return ActionResult.fail("◇ У гравця " + targetName + " діє кулдаун після виходу з кооперативу (~" + days + " дн.).");
        }

        CoopEntry existing = findByMember(inviterUuid);
        if (existing == null) {
            long inviterCd = getLeaveCooldownRemainingMs(inviterUuid, nowMs);
            if (inviterCd > 0) {
                long days = Math.max(1L, (inviterCd + DAY_MS - 1) / DAY_MS);
                return ActionResult.fail("◇ У тебе діє кулдаун після виходу з кооперативу (~" + days + " дн.).");
            }
            String cleanName = requestedCoopName == null ? "" : requestedCoopName.trim();
            if (cleanName.length() < 2 || cleanName.length() > 32) {
                return ActionResult.fail("◇ Вкажи назву нового кооперативу (2–32 символи): /coop invite <нік> <назва>");
            }
            if (coopMaxZoneLevel > 1 && isNewbie(targetUuid, newbieMinDays, nowMs)) {
                return ActionResult.fail("◇ Гравець " + targetName + " ще новачок (< " + newbieMinDays + " дн. на сервері) і не може вступити в кооп із зоною рівня > 1.");
            }
            PendingInvite inv = new PendingInvite();
            inv.coopId = null;
            inv.coopName = cleanName;
            inv.inviterUuid = inviterUuid.toString();
            inv.inviterName = inviterName;
            inv.targetUuid = targetUuid.toString();
            inv.targetName = targetName;
            inv.expiresAtMs = nowMs + Math.max(1, voteHours) * HOUR_MS;
            pendingInvitesByTarget.put(targetUuid.toString(), inv);
            return new ActionResult(true, "✦ Запрошення до нового кооперативу «" + cleanName + "» надіслано гравцю " + targetName + "!", null, null, inv);
        }

        // Existing coop: organizer can invite directly up to maxMembers (default 6)!
        if (existing.memberUuids.size() >= Math.max(2, maxMembers)) {
            return ActionResult.fail("◇ У кооперативі вже максимум учасників (" + maxMembers + "/" + maxMembers + ").");
        }
        if (coopMaxZoneLevel > 1 && isNewbie(targetUuid, newbieMinDays, nowMs)) {
            return ActionResult.fail("◇ Гравець " + targetName + " ще новачок (< " + newbieMinDays + " дн. на сервері) і не може вступити в кооп із зоною рівня > 1.");
        }
        if (existing.isLeader(inviterUuid) || existing.memberUuids.size() <= 1) {
            PendingInvite inv = new PendingInvite();
            inv.coopId = existing.id;
            inv.coopName = existing.name;
            inv.inviterUuid = inviterUuid.toString();
            inv.inviterName = inviterName;
            inv.targetUuid = targetUuid.toString();
            inv.targetName = targetName;
            inv.expiresAtMs = nowMs + Math.max(1, voteHours) * HOUR_MS;
            pendingInvitesByTarget.put(targetUuid.toString(), inv);
            return new ActionResult(true, "✦ Запрошення до кооперативу «" + existing.name + "» надіслано гравцю " + targetName + "!", existing, null, inv);
        }
        for (CoopVote v : existing.activeVotes) {
            if ("INVITE".equals(v.type) && targetUuid.toString().equals(v.targetUuid)) {
                return ActionResult.fail("◇ Голосування щодо запрошення " + targetName + " вже триває.");
            }
        }

        CoopVote vote = new CoopVote();
        vote.id = UUID.randomUUID().toString().substring(0, 8);
        vote.type = "INVITE";
        vote.targetUuid = targetUuid.toString();
        vote.targetName = targetName;
        vote.initiatorUuid = inviterUuid.toString();
        vote.createdAtMs = nowMs;
        vote.expiresAtMs = nowMs + Math.max(1, voteHours) * HOUR_MS;
        vote.yesVotes.add(inviterUuid.toString());
        existing.activeVotes.add(vote);
        save();
        return new ActionResult(true,
                "✦ Запущено голосування за запрошення " + targetName + " до «" + existing.name + "» (потрібно 100% голосів /coop vote yes).",
                existing, vote, null);
    }

    /**
     * Starts a unanimous {@code KICK} vote against an existing coop member (once per 24h per target!).
     * For 2-member coops, only the organizer may remove directly (or either can leave).
     */
    public synchronized ActionResult startKickVote(
            UUID initiatorUuid, String targetNameOrUuid, int voteHours, long nowMs
    ) {
        cleanupExpired(nowMs);
        CoopEntry coop = findByMember(initiatorUuid);
        if (coop == null) {
            return ActionResult.fail("◇ Ти не перебуваєш у кооперативі.");
        }
        String targetUuidStr = resolveMemberUuid(coop, targetNameOrUuid);
        if (targetUuidStr == null) {
            return ActionResult.fail("◇ Гравця '" + targetNameOrUuid + "' немає в твоєму кооперативі.");
        }
        if (targetUuidStr.equals(initiatorUuid.toString())) {
            return ActionResult.fail("◇ Щоб вийти самому, використай /coop leave.");
        }
        if (coop.memberUuids.size() <= 2) {
            return ActionResult.fail("◇ У кооперативі лише 2 учасники — для голосування потрібно щонайменше 3. Використай вихід з коопу.");
        }
        if (coop.kickVoteCooldowns == null) coop.kickVoteCooldowns = new HashMap<>();
        long cdUntil = coop.kickVoteCooldowns.getOrDefault(targetUuidStr, 0L);
        if (cdUntil > nowMs) {
            long hours = Math.max(1L, (cdUntil - nowMs + HOUR_MS - 1) / HOUR_MS);
            return ActionResult.fail("◇ Голосувати за виключення " + coop.displayNameOf(targetUuidStr) + " можна раз на добу (через ~" + hours + " год.).");
        }
        for (CoopVote v : coop.activeVotes) {
            if ("KICK".equals(v.type) && targetUuidStr.equals(v.targetUuid)) {
                return ActionResult.fail("◇ Голосування щодо виключення " + coop.displayNameOf(targetUuidStr) + " вже триває.");
            }
        }
        CoopVote vote = new CoopVote();
        vote.id = UUID.randomUUID().toString().substring(0, 8);
        vote.type = "KICK";
        vote.targetUuid = targetUuidStr;
        vote.targetName = coop.displayNameOf(targetUuidStr);
        vote.initiatorUuid = initiatorUuid.toString();
        vote.createdAtMs = nowMs;
        vote.expiresAtMs = nowMs + Math.max(1, voteHours) * HOUR_MS;
        vote.yesVotes.add(initiatorUuid.toString());
        coop.activeVotes.add(vote);
        coop.kickVoteCooldowns.put(targetUuidStr, nowMs + DAY_MS);
        save();
        return new ActionResult(true,
                "◇ Запущено голосування за виключення " + vote.targetName + " з «" + coop.name + "» (потрібна згода всіх інших; 1 голос ПРОТИ скасовує).",
                coop, vote, null);
    }

    /**
     * Records a {@code yes}/{@code no} vote on the first eligible active vote. Any {@code no}
     * immediately rejects/cancels the vote; reaching 100% {@code yes} executes the invite or kick.
     */
    public synchronized ActionResult castVote(
            UUID voterUuid, boolean approve, int maxMembers, int leaveCooldownDays, int voteHours, long nowMs
    ) {
        return castVote(voterUuid, approve, maxMembers, leaveCooldownDays, voteHours, nowMs, null, null);
    }

    public synchronized ActionResult castVote(
            UUID voterUuid, boolean approve, int maxMembers, int leaveCooldownDays, int voteHours, long nowMs,
            java.util.function.Function<UUID, Integer> regionLevelFn,
            java.util.function.Function<UUID, Long> activityScoreFn
    ) {
        cleanupExpired(nowMs);
        CoopEntry coop = findByMember(voterUuid);
        if (coop == null) {
            return ActionResult.fail("◇ Ти не перебуваєш у кооперативі.");
        }
        if (coop.activeVotes == null || coop.activeVotes.isEmpty()) {
            return ActionResult.fail("◇ У твоєму кооперативі зараз немає активних голосувань.");
        }
        String voterStr = voterUuid.toString();
        // Pick the first vote this player is eligible for
        CoopVote vote = null;
        for (CoopVote v : coop.activeVotes) {
            if ("KICK".equals(v.type) && voterStr.equals(v.targetUuid)) continue;
            vote = v;
            break;
        }
        if (vote == null) {
            return ActionResult.fail("◇ Немає голосувань, у яких ти можеш проголосувати.");
        }

        if (!approve) {
            coop.activeVotes.remove(vote);
            save();
            if ("KICK".equals(vote.type)) {
                return new ActionResult(true,
                        "◇ Гравця " + vote.targetName + " знято з голосування (хтось проголосував проти).",
                        coop, vote, null);
            }
            return new ActionResult(true,
                    "◇ Голосування за запрошення " + vote.targetName + " відхилено.",
                    coop, vote, null);
        }

        vote.yesVotes.add(voterStr);
        int required = "KICK".equals(vote.type) ? (coop.memberUuids.size() - 1) : coop.memberUuids.size();
        if (vote.yesVotes.size() < required) {
            save();
            return new ActionResult(true,
                    "✦ Твій голос «ЗА» враховано (" + vote.yesVotes.size() + "/" + required + ").",
                    coop, vote, null);
        }

        // Unanimous approval reached!
        coop.activeVotes.remove(vote);
        if ("INVITE".equals(vote.type)) {
            if (coop.memberUuids.size() >= Math.max(2, maxMembers)) {
                save();
                return ActionResult.fail("◇ Кооператив уже заповнений.");
            }
            PendingInvite inv = new PendingInvite();
            inv.coopId = coop.id;
            inv.coopName = coop.name;
            inv.inviterUuid = vote.initiatorUuid;
            inv.inviterName = coop.displayNameOf(vote.initiatorUuid);
            inv.targetUuid = vote.targetUuid;
            inv.targetName = vote.targetName;
            inv.expiresAtMs = nowMs + Math.max(1, voteHours) * HOUR_MS;
            pendingInvitesByTarget.put(vote.targetUuid, inv);
            save();
            return new ActionResult(true,
                    "✦ Одноголосно схвалено! Запрошення до «" + coop.name + "» надіслано гравцю " + vote.targetName + ".",
                    coop, vote, inv);
        } else {
            // Execute kick
            coop.memberUuids.remove(vote.targetUuid);
            coop.memberNames.remove(vote.targetUuid);
            state.leaveCooldowns.put(vote.targetUuid, nowMs + Math.max(1, leaveCooldownDays) * DAY_MS);
            boolean disbanded = false;
            String successorNote = "";
            if (coop.memberUuids.isEmpty()) {
                state.coops.remove(coop);
                disbanded = true;
            } else if (vote.targetUuid.equals(coop.leaderUuid)) {
                String nextLeader = pickNextLeader(coop, regionLevelFn, activityScoreFn);
                coop.leaderUuid = nextLeader;
                successorNote = " Новий організатор: " + coop.displayNameOf(nextLeader) + ".";
            }
            save();
            String msg = "◇ Одноголосно схвалено: гравця " + vote.targetName + " виключено з «" + coop.name + "»."
                    + (disbanded ? " Кооператив розпущено." : successorNote);
            return new ActionResult(true, msg, coop, vote, null);
        }
    }

    /**
     * Accepts a pending cooperative invite, re-validating cooldowns, newbie protection, and
     * capacity before creating a new 2-player coop or appending to an existing one.
     */
    public synchronized ActionResult acceptInvite(
            UUID targetUuid, String targetName, int maxMembers, int newbieMinDays,
            int coopMaxZoneLevel, long nowMs
    ) {
        cleanupExpired(nowMs);
        String tStr = targetUuid.toString();
        PendingInvite inv = pendingInvitesByTarget.get(tStr);
        if (inv == null) {
            return ActionResult.fail("◇ У тебе немає активних запрошень у кооператив.");
        }
        if (findByMember(targetUuid) != null) {
            pendingInvitesByTarget.remove(tStr);
            return ActionResult.fail("◇ Ти вже перебуваєш у кооперативі.");
        }
        long cd = getLeaveCooldownRemainingMs(targetUuid, nowMs);
        if (cd > 0) {
            long days = Math.max(1L, (cd + DAY_MS - 1) / DAY_MS);
            return ActionResult.fail("◇ У тебе діє кулдаун після виходу з кооперативу (~" + days + " дн.).");
        }
        if (coopMaxZoneLevel > 1 && isNewbie(targetUuid, newbieMinDays, nowMs)) {
            return ActionResult.fail("◇ Ти ще новачок (< " + newbieMinDays + " дн. на сервері) і не можеш вступити в кооп із зоною рівня > 1.");
        }

        if (inv.coopId == null) {
            // Create new 2-player coop
            UUID inviterUuid = UUID.fromString(inv.inviterUuid);
            if (findByMember(inviterUuid) != null) {
                pendingInvitesByTarget.remove(tStr);
                return ActionResult.fail("◇ Ініціатор " + inv.inviterName + " вже вступив до іншого кооперативу.");
            }
            CoopEntry coop = new CoopEntry();
            coop.id = "coop_" + UUID.randomUUID().toString().substring(0, 8);
            coop.name = inv.coopName;
            coop.leaderUuid = inv.inviterUuid;
            coop.createdAtMs = nowMs;
            coop.memberUuids.add(inv.inviterUuid);
            coop.memberUuids.add(tStr);
            coop.memberNames.put(inv.inviterUuid, inv.inviterName);
            coop.memberNames.put(tStr, targetName);
            coop.memberJoinedAtMs.put(inv.inviterUuid, nowMs);
            coop.memberJoinedAtMs.put(tStr, nowMs);
            state.coops.add(coop);
            pendingInvitesByTarget.remove(tStr);
            save();
            return ActionResult.ok("✦ Кооператив «" + coop.name + "» створено! Учасники: " + inv.inviterName + ", " + targetName + ".", coop);
        }

        CoopEntry coop = findById(inv.coopId);
        if (coop == null) {
            pendingInvitesByTarget.remove(tStr);
            return ActionResult.fail("◇ Цей кооператив більше не існує.");
        }
        if (coop.memberUuids.size() >= Math.max(2, maxMembers)) {
            pendingInvitesByTarget.remove(tStr);
            return ActionResult.fail("◇ У кооперативі «" + coop.name + "» вже максимум учасників.");
        }
        coop.memberUuids.add(tStr);
        coop.memberNames.put(tStr, targetName);
        if (coop.memberJoinedAtMs == null) coop.memberJoinedAtMs = new HashMap<>();
        coop.memberJoinedAtMs.put(tStr, nowMs);
        pendingInvitesByTarget.remove(tStr);
        save();
        return ActionResult.ok("✦ Ти приєднався до кооперативу «" + coop.name + "» (" + coop.memberUuids.size() + "/" + maxMembers + ")!", coop);
    }

    /**
     * Removes {@code playerUuid} from their coop, applies {@code leaveCooldownDays} (default 7 d),
     * cancels any pending kick votes targeting them, auto-transfers leadership to the member with
     * the highest region level (breaking ties by activity score), and disbands only if empty.
     */
    public synchronized ActionResult leave(UUID playerUuid, int leaveCooldownDays, long nowMs) {
        return leave(playerUuid, leaveCooldownDays, nowMs, null, null);
    }

    public synchronized ActionResult leave(
            UUID playerUuid, int leaveCooldownDays, long nowMs,
            java.util.function.Function<UUID, Integer> regionLevelFn,
            java.util.function.Function<UUID, Long> activityScoreFn
    ) {
        cleanupExpired(nowMs);
        CoopEntry coop = findByMember(playerUuid);
        if (coop == null) {
            return ActionResult.fail("◇ Ти не перебуваєш у кооперативі.");
        }
        String u = playerUuid.toString();
        boolean wasLeader = u.equals(coop.leaderUuid);
        coop.memberUuids.remove(u);
        coop.memberNames.remove(u);
        if (coop.activeVotes != null) {
            coop.activeVotes.removeIf(v -> u.equals(v.targetUuid));
        }
        state.leaveCooldowns.put(u, nowMs + Math.max(1, leaveCooldownDays) * DAY_MS);
        boolean disbanded = false;
        String successorNote = "";
        if (coop.memberUuids.isEmpty()) {
            state.coops.remove(coop);
            disbanded = true;
        } else if (wasLeader) {
            String nextLeader = pickNextLeader(coop, regionLevelFn, activityScoreFn);
            coop.leaderUuid = nextLeader;
            successorNote = " Новий організатор: " + coop.displayNameOf(nextLeader) + ".";
        }
        save();
        String msg = "◇ Ти вийшов із кооперативу «" + coop.name + "» (кулдаун на вступ: " + leaveCooldownDays + " дн.)."
                + (disbanded ? " Кооператив розпущено." : successorNote);
        return ActionResult.ok(msg, coop);
    }

    private static String pickNextLeader(
            CoopEntry coop,
            java.util.function.Function<UUID, Integer> regionLevelFn,
            java.util.function.Function<UUID, Long> activityScoreFn
    ) {
        String best = coop.memberUuids.get(0);
        int bestLevel = Integer.MIN_VALUE;
        long bestAct = Long.MIN_VALUE;
        for (String uStr : coop.memberUuids) {
            int lvl = 0;
            long act = 0L;
            try {
                UUID u = UUID.fromString(uStr);
                if (regionLevelFn != null) {
                    Integer r = regionLevelFn.apply(u);
                    if (r != null) lvl = r;
                }
                if (activityScoreFn != null) {
                    Long a = activityScoreFn.apply(u);
                    if (a != null) act = a;
                }
            } catch (IllegalArgumentException ignored) {}
            if (lvl > bestLevel || (lvl == bestLevel && act > bestAct)) {
                bestLevel = lvl;
                bestAct = act;
                best = uStr;
            }
        }
        return best;
    }

    public synchronized PendingInvite getPendingInvite(UUID targetUuid, long nowMs) {
        cleanupExpired(nowMs);
        return targetUuid == null ? null : pendingInvitesByTarget.get(targetUuid.toString());
    }

    public synchronized boolean isNewbie(UUID uuid, int newbieMinDays, long nowMs) {
        if (newbieMinDays <= 0) return false;
        long first = getFirstSeenMs(uuid);
        if (first <= 0L) return true;
        return (nowMs - first) < (long) newbieMinDays * DAY_MS;
    }

    private static String resolveMemberUuid(CoopEntry coop, String query) {
        if (query == null || query.isBlank()) return null;
        String q = query.trim();
        for (String u : coop.memberUuids) {
            if (u.equalsIgnoreCase(q)) return u;
            String n = coop.memberNames.get(u);
            if (n != null && n.equalsIgnoreCase(q)) return u;
        }
        return null;
    }
}
