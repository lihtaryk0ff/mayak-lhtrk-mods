package lhtrk_sndct.access;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProxyBridgeTest {
    @AfterEach
    void resetSecret() {
        ProxyBridge.setProxySecret("");
    }

    @Test
    void emptySecretAcceptsAnythingForBackwardCompatibility() {
        ProxyBridge.setProxySecret("");
        assertTrue(ProxyBridge.secretMatches(null));
        assertTrue(ProxyBridge.secretMatches("anything"));
    }

    @Test
    void configuredSecretRejectsWrongOrMissing() {
        ProxyBridge.setProxySecret("s3cret-value");
        assertTrue(ProxyBridge.secretMatches("s3cret-value"));
        assertFalse(ProxyBridge.secretMatches("wrong"));
        assertFalse(ProxyBridge.secretMatches(null));
        assertFalse(ProxyBridge.secretMatches(""));
    }

    @Test
    void sanitizeRemotePlayerClampsAndValidates() {
        ProxyBridge.RemotePlayerInfo rp = new ProxyBridge.RemotePlayerInfo();
        rp.uuid = UUID.randomUUID().toString();
        rp.name = "Steve_1";
        rp.server = "mayak";
        rp.dim = "mayak:mayak";
        rp.role = 99;
        rp.ping = 999_999;
        rp.advancements = -5;

        ProxyBridge.RemotePlayerInfo clean = ProxyBridge.sanitizeRemotePlayer(rp);
        assertNotNull(clean);
        assertEquals(4, clean.role);
        assertEquals(10_000, clean.ping);
        assertEquals(0, clean.advancements);
    }

    @Test
    void sanitizeRemotePlayerRejectsBadUuidAndPuaShortName() {
        ProxyBridge.RemotePlayerInfo badUuid = new ProxyBridge.RemotePlayerInfo();
        badUuid.uuid = "not-a-uuid";
        badUuid.name = "Steve_1";
        assertNull(ProxyBridge.sanitizeRemotePlayer(badUuid));

        ProxyBridge.RemotePlayerInfo puaName = new ProxyBridge.RemotePlayerInfo();
        puaName.uuid = UUID.randomUUID().toString();
        puaName.name = "\uE001\uE002ab";
        assertNull(ProxyBridge.sanitizeRemotePlayer(puaName));
    }

    @Test
    void sanitizeChatMessageStripsPuaAndTruncates() {
        assertEquals("hi there next", ProxyBridge.sanitizeChatMessage("hi \uE001there\nnext"));
        String longText = "a".repeat(300);
        assertEquals(256, ProxyBridge.sanitizeChatMessage(longText).length());
        assertEquals("", ProxyBridge.sanitizeChatMessage(null));
    }

    @Test
    void sanitizeChatPayloadAntiLoopAndValidation() {
        ProxyBridge.ChatSyncPayload own = validChatPayload();
        own.server = "mayak";
        assertNull(ProxyBridge.sanitizeChatPayload(own, "mayak"), "own-server payload must be dropped (anti-loop)");

        ProxyBridge.ChatSyncPayload remote = validChatPayload();
        remote.message = "hello \uE001world";
        ProxyBridge.ChatSyncPayload clean = ProxyBridge.sanitizeChatPayload(remote, "mayak");
        assertNotNull(clean);
        assertEquals("hello world", clean.message);
        assertEquals("creative", clean.server);
    }

    @Test
    void recordTabSnapshotCachesAdvancementsAcrossServers() {
        UUID u = UUID.randomUUID();
        ProxyBridge.RemotePlayerInfo rp = new ProxyBridge.RemotePlayerInfo();
        rp.uuid = u.toString();
        rp.name = "AnarchByte";
        rp.server = "mayak";
        rp.dim = "minecraft:overworld";
        rp.advancements = 208;

        ProxyBridge.recordTabSnapshot("mayak", java.util.List.of(rp));
        assertEquals(208, ProxyBridge.getRemoteAdvancements(null, u));
    }

    private static ProxyBridge.ChatSyncPayload validChatPayload() {
        ProxyBridge.ChatSyncPayload p = new ProxyBridge.ChatSyncPayload();
        p.server = "creative";
        p.senderUuid = UUID.randomUUID().toString();
        p.senderName = "Steve_1";
        p.role = 1;
        p.dim = "creative";
        p.message = "hello";
        return p;
    }
}
