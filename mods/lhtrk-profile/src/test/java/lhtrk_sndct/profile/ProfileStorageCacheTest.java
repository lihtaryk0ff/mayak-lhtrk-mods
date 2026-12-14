package lhtrk_sndct.profile;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfileStorageCacheTest {
    @Test
    void avatarPixelsRoundTripThroughRgbFile() throws Exception {
        Path dir = Files.createTempDirectory("lhtrk-rgb");
        List<Integer> pixels = new ArrayList<>(65536);
        for (int i = 0; i < 65536; i++) {
            pixels.add((i * 31) & 0xFFFFFF);
        }
        Path file = dir.resolve("test.rgb");
        ProfileStorage.writeAvatarPixels(file, pixels);

        assertEquals(pixels, ProfileStorage.readAvatarPixels(file));
    }

    @Test
    void savedJsonExcludesAvatarPixels() {
        ProfileStorage.ProfileData data = new ProfileStorage.ProfileData();
        data.uuid = UUID.randomUUID().toString();
        data.name = "TestPlayer";
        data.avatarPixels = new ArrayList<>(Collections.nCopies(65536, 0x112233));

        String json = ProfileStorage.serializeProfileForSave(data);

        assertFalse(json.contains("avatarPixels"));
        ProfileStorage.ProfileData parsed = new Gson().fromJson(json, ProfileStorage.ProfileData.class);
        assertEquals("TestPlayer", parsed.name);
        assertEquals(data.uuid, parsed.uuid);
    }

    @Test
    void legacySmallAvatarUpscalesTo256() {
        List<Integer> small = new ArrayList<>(256);
        for (int i = 0; i < 256; i++) {
            small.add(i);
        }
        List<Integer> big = ProfileStorage.normalizeAvatarPixels(small);

        assertEquals(65536, big.size());
        assertEquals(small.get(0), big.get(0));
        assertEquals(small.get(255), big.get(65535));
    }

    @Test
    void unreadAndFriendCachesStayConsistent() {
        UUID recipient = UUID.randomUUID();
        UUID sender = UUID.randomUUID();

        ProfileStorage.recordUnread(recipient, sender);
        ProfileStorage.recordUnread(recipient, sender);
        assertEquals(2, ProfileStorage.getUnreadDmCountFrom(recipient, sender));
        assertEquals(2, ProfileStorage.getTotalUnreadDms(recipient));

        Map<UUID, Integer> copy = ProfileStorage.getUnreadDmCountsBySender(recipient);
        copy.clear();
        assertEquals(2, ProfileStorage.getTotalUnreadDms(recipient), "returned map must be a copy");

        ProfileStorage.clearUnread(recipient, sender);
        assertEquals(0, ProfileStorage.getUnreadDmCountFrom(recipient, sender));

        ProfileStorage.ProfileData owner = new ProfileStorage.ProfileData();
        owner.uuid = recipient.toString();
        ProfileStorage.ProfileData other = new ProfileStorage.ProfileData();
        other.uuid = sender.toString();

        assertTrue(ProfileStorage.addFriend(other, owner.uuid));
        assertEquals(1, ProfileStorage.countIncomingFriendRequests(owner));

        assertTrue(ProfileStorage.addFriend(owner, other.uuid));
        assertEquals(0, ProfileStorage.countIncomingFriendRequests(owner));

        assertTrue(ProfileStorage.removeFriend(owner, other.uuid));
        assertEquals(1, ProfileStorage.countIncomingFriendRequests(owner));

        assertTrue(ProfileStorage.removeFriend(other, owner.uuid));
        assertEquals(0, ProfileStorage.countIncomingFriendRequests(owner));
    }
}
