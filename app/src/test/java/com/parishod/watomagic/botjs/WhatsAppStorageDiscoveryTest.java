package com.parishod.watomagic.botjs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.net.Uri;
import android.os.CancellationSignal;

import androidx.test.core.app.ApplicationProvider;

import com.parishod.watomagic.botjs.WhatsAppStorageDiscovery.DiscoveryResult;
import com.parishod.watomagic.botjs.WhatsAppStorageDiscovery.FolderRef;
import com.parishod.watomagic.model.preferences.PreferencesManager;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.LinkedHashMap;
import java.util.Map;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class WhatsAppStorageDiscoveryTest {

    @Before
    public void resetPreferences() {
        PreferencesManager.resetInstance();
    }

    @Test
    public void folderKeyForName_mapsStandardFolders() {
        assertEquals(WhatsAppStorageDiscovery.KEY_IMAGE,
                WhatsAppStorageDiscovery.folderKeyForName("WhatsApp Images"));
        assertEquals(WhatsAppStorageDiscovery.KEY_DOCUMENT,
                WhatsAppStorageDiscovery.folderKeyForName("WhatsApp Documents"));
        assertEquals(WhatsAppStorageDiscovery.KEY_AUDIO,
                WhatsAppStorageDiscovery.folderKeyForName("WhatsApp Audio"));
        assertEquals(WhatsAppStorageDiscovery.KEY_VOICE_NOTES,
                WhatsAppStorageDiscovery.folderKeyForName("WhatsApp Voice Notes"));
    }

    @Test
    public void folderKeyForName_mapsBusinessFolders() {
        assertEquals(WhatsAppStorageDiscovery.PROFILE_BUSINESS,
                WhatsAppStorageDiscovery.profileForFolderName("WhatsApp Business Images"));
        assertEquals(WhatsAppStorageDiscovery.KEY_IMAGE,
                WhatsAppStorageDiscovery.folderKeyForName("WhatsApp Business Images"));
        assertEquals(WhatsAppStorageDiscovery.KEY_DOCUMENT,
                WhatsAppStorageDiscovery.folderKeyForName("WhatsApp Business Documents"));
        assertEquals(WhatsAppStorageDiscovery.KEY_VOICE_NOTES,
                WhatsAppStorageDiscovery.folderKeyForName("WhatsApp Business Voice Notes"));
    }

    @Test
    public void folderKeyForName_recognizesVideoAndStickers() {
        assertEquals(WhatsAppStorageDiscovery.KEY_VIDEO,
                WhatsAppStorageDiscovery.folderKeyForName("WhatsApp Video"));
        assertEquals(WhatsAppStorageDiscovery.KEY_VIDEO,
                WhatsAppStorageDiscovery.folderKeyForName("WhatsApp Business Video"));
        assertEquals(WhatsAppStorageDiscovery.KEY_STICKER,
                WhatsAppStorageDiscovery.folderKeyForName("WhatsApp Stickers"));
        assertEquals(WhatsAppStorageDiscovery.KEY_STICKER,
                WhatsAppStorageDiscovery.folderKeyForName("WhatsApp Business Stickers"));
    }

    @Test
    public void folderKeyForName_ignoresUnknownNames() {
        assertNull(WhatsAppStorageDiscovery.folderKeyForName(null));
        assertNull(WhatsAppStorageDiscovery.folderKeyForName("WhatsApp"));
        assertNull(WhatsAppStorageDiscovery.folderKeyForName("Media"));
        assertNull(WhatsAppStorageDiscovery.folderKeyForName("Photos"));
    }

    @Test
    public void profileForFolderName_defaultsToStandard() {
        assertEquals(WhatsAppStorageDiscovery.PROFILE_STANDARD,
                WhatsAppStorageDiscovery.profileForFolderName("WhatsApp Images"));
        assertEquals(WhatsAppStorageDiscovery.PROFILE_STANDARD,
                WhatsAppStorageDiscovery.profileForFolderName(null));
    }

    @Test
    public void hasSupportedFolderAtValidDepth_requiresSupportedKindWithinTwoLevels() {
        Map<String, FolderRef> supported = new LinkedHashMap<>();
        supported.put(WhatsAppStorageDiscovery.KEY_DOCUMENT, new FolderRef("doc", "WhatsApp Documents"));
        assertTrue(WhatsAppStorageDiscovery.hasSupportedFolderAtValidDepth(supported, 2));
        assertFalse(WhatsAppStorageDiscovery.hasSupportedFolderAtValidDepth(supported, 3));

        Map<String, FolderRef> onlyVideo = new LinkedHashMap<>();
        onlyVideo.put(WhatsAppStorageDiscovery.KEY_VIDEO, new FolderRef("video", "WhatsApp Video"));
        assertFalse(WhatsAppStorageDiscovery.hasSupportedFolderAtValidDepth(onlyVideo, 1));

        Map<String, FolderRef> voiceNotes = new LinkedHashMap<>();
        voiceNotes.put(WhatsAppStorageDiscovery.KEY_VOICE_NOTES,
                new FolderRef("ptt", "WhatsApp Voice Notes"));
        assertTrue(WhatsAppStorageDiscovery.hasSupportedFolderAtValidDepth(voiceNotes, 1));
    }

    @Test
    public void isFresh_usesSevenDayTtl() {
        long now = 1_000_000_000L;
        assertTrue(WhatsAppStorageDiscovery.isFresh(now, now));
        assertTrue(WhatsAppStorageDiscovery.isFresh(now - WhatsAppStorageDiscovery.INDEX_TTL_MS, now));
        assertFalse(WhatsAppStorageDiscovery.isFresh(
                now - WhatsAppStorageDiscovery.INDEX_TTL_MS - 1L, now));
        assertFalse(WhatsAppStorageDiscovery.isFresh(0L, now));
        assertFalse(WhatsAppStorageDiscovery.isFresh(now + 1L, now));
    }

    @Test
    public void suggestionFor_pointsMediaSelectionToTheRoot() {
        assertEquals(WhatsAppStorageDiscovery.SUGGESTION_CHOOSE_WHATSAPP_ROOT,
                WhatsAppStorageDiscovery.suggestionFor(
                        WhatsAppStorageDiscovery.REASON_SELECTED_MEDIA_SUBFOLDER));
        assertEquals(WhatsAppStorageDiscovery.SUGGESTION_CHOOSE_WHATSAPP_ROOT,
                WhatsAppStorageDiscovery.suggestionFor(
                        WhatsAppStorageDiscovery.REASON_NO_KNOWN_FOLDERS));
        assertNull(WhatsAppStorageDiscovery.suggestionFor(
                WhatsAppStorageDiscovery.REASON_NOT_TREE_URI));
    }

    @Test
    public void json_roundTrip_preservesFoldersAndMetadata() throws Exception {
        Map<String, FolderRef> folders = new LinkedHashMap<>();
        folders.put(WhatsAppStorageDiscovery.KEY_IMAGE,
                new FolderRef("doc-images", "WhatsApp Images"));
        folders.put(WhatsAppStorageDiscovery.KEY_DOCUMENT,
                new FolderRef("doc-documents", "WhatsApp Documents"));
        folders.put(WhatsAppStorageDiscovery.KEY_VOICE_NOTES,
                new FolderRef("doc-voice", "WhatsApp Voice Notes"));
        folders.put(WhatsAppStorageDiscovery.KEY_VIDEO,
                new FolderRef("doc-video", "WhatsApp Video"));

        DiscoveryResult original = new DiscoveryResult(WhatsAppStorageDiscovery.VERSION, 1234L,
                WhatsAppStorageDiscovery.PROFILE_BUSINESS, "root-doc", "account-doc",
                folders, true, null, null);

        DiscoveryResult restored = DiscoveryResult.fromJson(original.toJson().toString());

        assertEquals(original.version, restored.version);
        assertEquals(original.timestamp, restored.timestamp);
        assertEquals(original.profile, restored.profile);
        assertEquals(original.rootDocumentId, restored.rootDocumentId);
        assertEquals(original.accountsDir, restored.accountsDir);
        assertEquals(original.valid, restored.valid);
        assertNull(restored.reason);
        assertNull(restored.suggestion);
        assertEquals(4, restored.getFolders().size());
        assertEquals("doc-images",
                restored.folderFor(AttachmentPolicy.Kind.IMAGE).documentId);
        assertEquals("doc-voice",
                restored.folderFor(WhatsAppStorageDiscovery.KEY_VOICE_NOTES).documentId);
        assertEquals(3, restored.availableKindCount());
    }

    @Test
    public void json_roundTrip_preservesInvalidResult() throws Exception {
        JSONObject json = new DiscoveryResult(WhatsAppStorageDiscovery.VERSION, 99L,
                WhatsAppStorageDiscovery.PROFILE_STANDARD, null, null,
                new LinkedHashMap<String, FolderRef>(), false,
                WhatsAppStorageDiscovery.REASON_SELECTED_MEDIA_SUBFOLDER,
                WhatsAppStorageDiscovery.SUGGESTION_CHOOSE_WHATSAPP_ROOT).toJson();

        DiscoveryResult restored = DiscoveryResult.fromJson(json.toString());

        assertFalse(restored.valid);
        assertEquals(WhatsAppStorageDiscovery.REASON_SELECTED_MEDIA_SUBFOLDER, restored.reason);
        assertEquals(WhatsAppStorageDiscovery.SUGGESTION_CHOOSE_WHATSAPP_ROOT,
                restored.suggestion);
        assertNull(restored.rootDocumentId);
        assertTrue(restored.getFolders().isEmpty());
        assertEquals(0, restored.availableKindCount());
    }

    @Test
    public void discover_rejectsNonTreeUri() {
        Context context = ApplicationProvider.getApplicationContext();
        DiscoveryResult result = WhatsAppStorageDiscovery.discover(context,
                Uri.parse("content://com.example.provider/document/1"));

        assertNotNull(result);
        assertFalse(result.valid);
        assertEquals(WhatsAppStorageDiscovery.REASON_NOT_TREE_URI, result.reason);
    }

    @Test
    public void discover_rejectsNullUri() {
        Context context = ApplicationProvider.getApplicationContext();
        DiscoveryResult result = WhatsAppStorageDiscovery.discover(context, null);

        assertFalse(result.valid);
        assertEquals(WhatsAppStorageDiscovery.REASON_NOT_TREE_URI, result.reason);
    }

    // --- Persistence, atomicity and revoked grants (P0-2 / P1-3) ---

    @Test
    public void save_persistsTheIndexThroughTheLockedPath() {
        Context context = ApplicationProvider.getApplicationContext();
        PreferencesManager preferences = PreferencesManager.getPreferencesInstance(context);

        WhatsAppStorageDiscovery.save(context, validResult("root-doc"));

        String json = preferences.getBotJsWhatsAppIndexJson();
        assertNotNull(json);
        assertTrue(json.contains("root-doc"));
        assertEquals(WhatsAppStorageDiscovery.PROFILE_STANDARD,
                preferences.getBotJsWhatsAppProfile());
    }

    @Test
    public void discoverAndSave_neverPersistsAnInvalidResult() {
        Context context = ApplicationProvider.getApplicationContext();
        PreferencesManager preferences = PreferencesManager.getPreferencesInstance(context);
        WhatsAppStorageDiscovery.save(context, validResult("root-doc"));
        String previous = preferences.getBotJsWhatsAppIndexJson();

        DiscoveryResult result = WhatsAppStorageDiscovery.discoverAndSave(context,
                Uri.parse("content://com.example.provider/document/1"), new CancellationSignal());

        assertFalse(result.valid);
        assertEquals(WhatsAppStorageDiscovery.REASON_NOT_TREE_URI, result.reason);
        assertEquals(previous, preferences.getBotJsWhatsAppIndexJson());
    }

    @Test
    public void loadCached_clearsTheIndexWhenTheSafGrantIsGone() {
        Context context = ApplicationProvider.getApplicationContext();
        PreferencesManager preferences = PreferencesManager.getPreferencesInstance(context);
        preferences.setBotJsWhatsAppMediaTreeUri(
                "content://com.android.externalstorage.documents/tree/primary%3AWhatsApp");
        preferences.setBotJsWhatsAppProfile(WhatsAppStorageDiscovery.PROFILE_STANDARD);
        WhatsAppStorageDiscovery.save(context, validResult("root-doc"));

        // Robolectric holds no persisted URI grant, so the cached index must be dropped.
        assertNull(WhatsAppStorageDiscovery.loadCached(context));
        assertNull(preferences.getBotJsWhatsAppIndexJson());
        assertNull(preferences.getBotJsWhatsAppProfile());
    }

    @Test
    public void hasStoredReadGrant_rejectsMissingAndNonTreeUris() {
        Context context = ApplicationProvider.getApplicationContext();
        assertFalse(WhatsAppStorageDiscovery.hasStoredReadGrant(context, null));
        assertFalse(WhatsAppStorageDiscovery.hasStoredReadGrant(context, ""));
        assertFalse(WhatsAppStorageDiscovery.hasStoredReadGrant(context,
                "content://com.example.provider/document/1"));
        // No persisted grant exists for this tree in the Robolectric environment.
        assertFalse(WhatsAppStorageDiscovery.hasStoredReadGrant(context,
                "content://com.android.externalstorage.documents/tree/primary%3AWhatsApp"));
    }

    @Test
    public void discover_acceptsAnAlreadyCancelledSignal() {
        Context context = ApplicationProvider.getApplicationContext();
        CancellationSignal signal = new CancellationSignal();
        signal.cancel();

        DiscoveryResult result = WhatsAppStorageDiscovery.discover(context,
                Uri.parse("content://com.example.provider/document/1"), signal, 1L);

        assertFalse(result.valid);
        assertEquals(WhatsAppStorageDiscovery.REASON_NOT_TREE_URI, result.reason);
    }

    private static DiscoveryResult validResult(String rootDocumentId) {
        Map<String, FolderRef> folders = new LinkedHashMap<>();
        folders.put(WhatsAppStorageDiscovery.KEY_IMAGE,
                new FolderRef("doc-images", "WhatsApp Images"));
        return new DiscoveryResult(WhatsAppStorageDiscovery.VERSION, System.currentTimeMillis(),
                WhatsAppStorageDiscovery.PROFILE_STANDARD, rootDocumentId, null, folders, true,
                null, null);
    }
}
