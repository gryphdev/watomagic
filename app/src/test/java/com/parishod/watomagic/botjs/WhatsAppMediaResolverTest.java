package com.parishod.watomagic.botjs;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ContentResolver;
import android.content.Context;
import android.database.MatrixCursor;
import android.os.Bundle;
import android.provider.DocumentsContract;

import androidx.test.core.app.ApplicationProvider;

import com.parishod.watomagic.model.preferences.PreferencesManager;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class WhatsAppMediaResolverTest {

    @Before
    public void resetPreferences() {
        PreferencesManager.resetInstance();
    }

    private static WhatsAppMediaResolver.MediaCandidate candidate(String id, String name,
                                                                   String mime, long modified) {
        return new WhatsAppMediaResolver.MediaCandidate(null, id, name, mime, 0L, modified);
    }

    // --- Kind filtering ---

    @Test
    public void matchesKind_usesMimeBeforeExtension() {
        assertTrue(WhatsAppMediaResolver.matchesKind("application/pdf", "photo.jpg",
                AttachmentPolicy.Kind.DOCUMENT));
        assertFalse(WhatsAppMediaResolver.matchesKind("application/pdf", "photo.jpg",
                AttachmentPolicy.Kind.IMAGE));
        assertTrue(WhatsAppMediaResolver.matchesKind("image/jpeg", "IMG-20260101-WA0001.jpg",
                AttachmentPolicy.Kind.IMAGE));
    }

    @Test
    public void matchesKind_fallsBackToExtensionWhenMimeIsMissing() {
        assertTrue(WhatsAppMediaResolver.matchesKind(null, "DOC-20260101-WA0001.pdf",
                AttachmentPolicy.Kind.DOCUMENT));
        assertTrue(WhatsAppMediaResolver.matchesKind(null, "notes.txt",
                AttachmentPolicy.Kind.DOCUMENT));
        assertTrue(WhatsAppMediaResolver.matchesKind("application/octet-stream",
                "PTT-20260101-WA0001.opus", AttachmentPolicy.Kind.AUDIO));
        assertFalse(WhatsAppMediaResolver.matchesKind(null, "notes.txt",
                AttachmentPolicy.Kind.IMAGE));
    }

    @Test
    public void matchesKind_handlesAudioParameters() {
        assertTrue(WhatsAppMediaResolver.matchesKind("audio/ogg; codecs=opus",
                "PTT-20260101-WA0001.opus", AttachmentPolicy.Kind.AUDIO));
    }

    @Test
    public void matchesKind_doesNotAcceptVideoThroughImageFolder() {
        assertFalse(WhatsAppMediaResolver.matchesKind("video/mp4", "VID-20260101-WA0001.mp4",
                AttachmentPolicy.Kind.IMAGE));
        assertTrue(WhatsAppMediaResolver.matchesKind("video/mp4", "VID-20260101-WA0001.mp4",
                AttachmentPolicy.Kind.VIDEO));
    }

    @Test
    public void matchesKind_classifiesWildcardMimeByPrefix() {
        assertTrue(WhatsAppMediaResolver.matchesKind("image/*", "FILE-20260101-WA0001.bin",
                AttachmentPolicy.Kind.IMAGE));
        assertFalse(WhatsAppMediaResolver.matchesKind("image/*", "FILE-20260101-WA0001.bin",
                AttachmentPolicy.Kind.DOCUMENT));
        assertTrue(WhatsAppMediaResolver.matchesKind("audio/*", "PTT-20260101-WA0001.opus",
                AttachmentPolicy.Kind.AUDIO));
        assertTrue(WhatsAppMediaResolver.matchesKind("video/*", "VID-20260101-WA0001.mp4",
                AttachmentPolicy.Kind.VIDEO));
        assertFalse(WhatsAppMediaResolver.matchesKind("video/*", "VID-20260101-WA0001.mp4",
                AttachmentPolicy.Kind.IMAGE));
        assertNull(WhatsAppMediaResolver.kindForWildcardMime("application/*"));
        assertNull(WhatsAppMediaResolver.kindForWildcardMime("image/jpeg"));
        assertNull(WhatsAppMediaResolver.kindForWildcardMime(null));
    }

    // --- Date hint parsing ---

    @Test
    public void parseDateHint_readsWhatsAppStyleNames() {
        assertEquals(20260101L, WhatsAppMediaResolver.parseDateHint("IMG-20260101-WA0001.jpg"));
        assertEquals(20251231L, WhatsAppMediaResolver.parseDateHint("DOC-20251231-WA0007.pdf"));
        assertEquals(-1L, WhatsAppMediaResolver.parseDateHint("IMG-2026-WA0001.jpg"));
        assertEquals(-1L, WhatsAppMediaResolver.parseDateHint("photo.jpg"));
        assertEquals(-1L, WhatsAppMediaResolver.parseDateHint(null));
    }

    @Test
    public void isWeekFolderName_acceptsSixDigitsOnly() {
        assertTrue(WhatsAppMediaResolver.isWeekFolderName("202601"));
        assertFalse(WhatsAppMediaResolver.isWeekFolderName("20260"));
        assertFalse(WhatsAppMediaResolver.isWeekFolderName("20260A"));
        assertFalse(WhatsAppMediaResolver.isWeekFolderName(null));
    }

    @Test
    public void isWeekFolderName_requiresValidYearAndWeekRange() {
        assertFalse(WhatsAppMediaResolver.isWeekFolderName("999999"));
        assertFalse(WhatsAppMediaResolver.isWeekFolderName("199953"));
        assertFalse(WhatsAppMediaResolver.isWeekFolderName("202600"));
        assertFalse(WhatsAppMediaResolver.isWeekFolderName("202554"));
        assertTrue(WhatsAppMediaResolver.isWeekFolderName("202601"));
        assertTrue(WhatsAppMediaResolver.isWeekFolderName("202652"));
        assertTrue(WhatsAppMediaResolver.isWeekFolderName("202653"));
    }

    // --- Ranking ---

    @Test
    public void selectBest_prefersClosestCandidateInsideWindow() {
        long ts = 1_000_000L;
        List<WhatsAppMediaResolver.MediaCandidate> candidates = new ArrayList<>();
        candidates.add(candidate("a", "IMG-20260101-WA0001.jpg", "image/jpeg", ts - 1_000L));
        candidates.add(candidate("b", "IMG-20260101-WA0002.jpg", "image/jpeg", ts + 500L));

        WhatsAppMediaResolver.Selection selection = WhatsAppMediaResolver.selectBest(
                candidates, ts, Collections.<String>emptySet());

        assertNotNull(selection);
        assertEquals("b", selection.candidate.documentId);
        assertEquals(WhatsAppMediaResolver.CONFIDENCE_HIGH, selection.confidence);
    }

    @Test
    public void selectBest_ignoresCandidatesOlderThanTheWindowWhenABetterOneExists() {
        long ts = 1_000_000L;
        List<WhatsAppMediaResolver.MediaCandidate> candidates = new ArrayList<>();
        candidates.add(candidate("outside", "IMG-20260101-WA0001.jpg", "image/jpeg",
                ts - WhatsAppMediaResolver.WINDOW_BEFORE_MS - 1_000L));
        candidates.add(candidate("inside", "IMG-20260101-WA0002.jpg", "image/jpeg", ts - 1_000L));

        WhatsAppMediaResolver.Selection selection = WhatsAppMediaResolver.selectBest(
                candidates, ts, Collections.<String>emptySet());

        assertNotNull(selection);
        assertEquals("inside", selection.candidate.documentId);
        assertEquals(WhatsAppMediaResolver.CONFIDENCE_HIGH, selection.confidence);
    }

    @Test
    public void selectBest_fallsBackToTheMostRecentTenMinutesWithLowConfidence() {
        long ts = 1_000_000L;
        List<WhatsAppMediaResolver.MediaCandidate> candidates = new ArrayList<>();
        candidates.add(candidate("older", "IMG-20260101-WA0001.jpg", "image/jpeg", ts - 300_000L));
        candidates.add(candidate("newer", "IMG-20260101-WA0002.jpg", "image/jpeg", ts - 60_000L));

        WhatsAppMediaResolver.Selection selection = WhatsAppMediaResolver.selectBest(
                candidates, ts, Collections.<String>emptySet());

        assertNotNull(selection);
        assertEquals("newer", selection.candidate.documentId);
        assertEquals(WhatsAppMediaResolver.CONFIDENCE_LOW, selection.confidence);
    }

    @Test
    public void selectBest_rejectsCandidatesOlderThanTenMinutes() {
        long ts = 1_000_000L;
        List<WhatsAppMediaResolver.MediaCandidate> candidates = new ArrayList<>();
        candidates.add(candidate("tooOld", "IMG-20260101-WA0001.jpg", "image/jpeg",
                ts - WhatsAppMediaResolver.FALLBACK_RECENT_MS - 1_000L));

        assertNull(WhatsAppMediaResolver.selectBest(candidates, ts,
                Collections.<String>emptySet()));
    }

    @Test
    public void selectBest_tieBreaksByDateHintWhenTimestampsMatch() {
        long ts = 1_000_000L;
        List<WhatsAppMediaResolver.MediaCandidate> candidates = new ArrayList<>();
        candidates.add(candidate("old", "IMG-20250101-WA0001.jpg", "image/jpeg", ts - 1_000L));
        candidates.add(candidate("new", "IMG-20260101-WA0001.jpg", "image/jpeg", ts - 1_000L));

        WhatsAppMediaResolver.Selection selection = WhatsAppMediaResolver.selectBest(
                candidates, ts, Collections.<String>emptySet());

        assertNotNull(selection);
        assertEquals("new", selection.candidate.documentId);
    }

    @Test
    public void selectBest_doesNotDiscardZeroLastModifiedAndUsesDateHint() {
        long ts = 1_000_000L;
        List<WhatsAppMediaResolver.MediaCandidate> candidates = new ArrayList<>();
        candidates.add(candidate("old", "IMG-20250101-WA0001.jpg", "image/jpeg", 0L));
        candidates.add(candidate("new", "IMG-20260101-WA0001.jpg", "image/jpeg", 0L));

        WhatsAppMediaResolver.Selection selection = WhatsAppMediaResolver.selectBest(
                candidates, ts, Collections.<String>emptySet());

        assertNotNull(selection);
        assertEquals("new", selection.candidate.documentId);
        assertEquals(WhatsAppMediaResolver.CONFIDENCE_LOW, selection.confidence);
    }

    @Test
    public void selectBest_prefersARealTimestampOutsideTheWindowOverUnknown() {
        long ts = 10_000_000L;
        List<WhatsAppMediaResolver.MediaCandidate> candidates = new ArrayList<>();
        candidates.add(candidate("unknown", "IMG-20260202-WA0001.jpg", "image/jpeg", 0L));
        candidates.add(candidate("dated", "IMG-20260101-WA0001.jpg", "image/jpeg",
                ts - WhatsAppMediaResolver.FALLBACK_RECENT_MS - 600_000L));

        WhatsAppMediaResolver.Selection selection = WhatsAppMediaResolver.selectBest(
                candidates, ts, Collections.<String>emptySet());

        assertNotNull(selection);
        assertEquals("dated", selection.candidate.documentId);
        assertEquals(WhatsAppMediaResolver.CONFIDENCE_LOW, selection.confidence);
    }

    @Test
    public void selectBest_usesAnUnknownTimestampOnlyAsTheLastResort() {
        long ts = 10_000_000L;
        List<WhatsAppMediaResolver.MediaCandidate> candidates = new ArrayList<>();
        candidates.add(candidate("unknown", "IMG-20260202-WA0001.jpg", "image/jpeg", 0L));

        WhatsAppMediaResolver.Selection selection = WhatsAppMediaResolver.selectBest(
                candidates, ts, Collections.<String>emptySet());

        assertNotNull(selection);
        assertEquals("unknown", selection.candidate.documentId);
        assertEquals(WhatsAppMediaResolver.CONFIDENCE_LOW, selection.confidence);
    }

    @Test
    public void selectBest_skipsAlreadyConsumedCandidatesWhenThereIsAnAlternative() {
        long ts = 1_000_000L;
        List<WhatsAppMediaResolver.MediaCandidate> candidates = new ArrayList<>();
        candidates.add(candidate("first", "IMG-20260101-WA0001.jpg", "image/jpeg", ts - 1_000L));
        candidates.add(candidate("second", "IMG-20260101-WA0002.jpg", "image/jpeg", ts + 1_000L));
        Set<String> consumed = new HashSet<>(Collections.singletonList("first"));

        WhatsAppMediaResolver.Selection selection = WhatsAppMediaResolver.selectBest(
                candidates, ts, consumed);

        assertNotNull(selection);
        assertEquals("second", selection.candidate.documentId);
    }

    @Test
    public void selectBest_reusesTheOnlyCandidateWhenAllWereConsumed() {
        long ts = 1_000_000L;
        List<WhatsAppMediaResolver.MediaCandidate> candidates = new ArrayList<>();
        candidates.add(candidate("only", "IMG-20260101-WA0001.jpg", "image/jpeg", ts - 1_000L));
        Set<String> consumed = new HashSet<>(Arrays.asList("only"));

        WhatsAppMediaResolver.Selection selection = WhatsAppMediaResolver.selectBest(
                candidates, ts, consumed);

        assertNotNull(selection);
        assertEquals("only", selection.candidate.documentId);
    }

    @Test
    public void selectBest_returnsNullForAnEmptyCandidateList() {
        assertNull(WhatsAppMediaResolver.selectBest(
                new ArrayList<WhatsAppMediaResolver.MediaCandidate>(), 1_000_000L,
                Collections.<String>emptySet()));
    }

    // --- SAF query arguments (P0-1) ---

    @Test
    public void buildFileQueryArgs_requestsDescendingSortByLastModifiedAndLimitOne() {
        Bundle args = WhatsAppMediaResolver.buildFileQueryArgs();

        assertArrayEquals(
                new String[]{DocumentsContract.Document.COLUMN_LAST_MODIFIED},
                args.getStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS));
        assertNull(args.getString(ContentResolver.QUERY_ARG_SORT_DIRECTION));
        assertEquals(ContentResolver.QUERY_SORT_DIRECTION_DESCENDING,
                args.getInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, -1));
        assertEquals(1, args.getInt(ContentResolver.QUERY_ARG_LIMIT, -1));
    }

    @Test
    public void honorsQueryArgs_requiresLimitSortAndDirection() {
        assertTrue(WhatsAppMediaResolver.honorsQueryArgs(new String[]{
                ContentResolver.QUERY_ARG_LIMIT,
                ContentResolver.QUERY_ARG_SORT_COLUMNS,
                ContentResolver.QUERY_ARG_SORT_DIRECTION}));
        assertFalse(WhatsAppMediaResolver.honorsQueryArgs(new String[]{
                ContentResolver.QUERY_ARG_LIMIT,
                ContentResolver.QUERY_ARG_SORT_COLUMNS}));
        assertFalse(WhatsAppMediaResolver.honorsQueryArgs(new String[]{
                ContentResolver.QUERY_ARG_SORT_COLUMNS,
                ContentResolver.QUERY_ARG_SORT_DIRECTION}));
        assertFalse(WhatsAppMediaResolver.honorsQueryArgs(new String[]{
                ContentResolver.QUERY_ARG_LIMIT,
                ContentResolver.QUERY_ARG_SORT_DIRECTION}));
        assertFalse(WhatsAppMediaResolver.honorsQueryArgs(new String[0]));
        assertFalse(WhatsAppMediaResolver.honorsQueryArgs(null));
    }

    @Test
    public void honorsLimit_usesTheHonoredArgsReportedByTheProvider() {
        MatrixCursor honoring = new MatrixCursor(new String[]{"_id"});
        Bundle extras = new Bundle();
        extras.putStringArray(ContentResolver.EXTRA_HONORED_ARGS, new String[]{
                ContentResolver.QUERY_ARG_LIMIT,
                ContentResolver.QUERY_ARG_SORT_COLUMNS,
                ContentResolver.QUERY_ARG_SORT_DIRECTION});
        honoring.setExtras(extras);
        assertTrue(WhatsAppMediaResolver.honorsLimit(honoring));

        MatrixCursor ignoring = new MatrixCursor(new String[]{"_id"});
        assertFalse(WhatsAppMediaResolver.honorsLimit(ignoring));
    }

    @Test
    public void topOneQuery_readsOnlyTheNewestRowWhenTheProviderHonorsTheArgs() {
        MatrixCursor cursor = new MatrixCursor(new String[]{"_id"});
        // A provider that honors DESCENDING returns the newest document first.
        cursor.addRow(new Object[]{"newest"});
        cursor.addRow(new Object[]{"oldest"});

        assertEquals(1, WhatsAppMediaResolver.maxRowsFor(true));
        assertEquals(WhatsAppMediaResolver.MAX_FOLDER_ROWS,
                WhatsAppMediaResolver.maxRowsFor(false));

        cursor.moveToPosition(-1);
        int rowsRead = 0;
        while (rowsRead < WhatsAppMediaResolver.maxRowsFor(true) && cursor.moveToNext()) {
            rowsRead++;
        }
        assertEquals(1, rowsRead);
        assertEquals("newest", cursor.getString(0));
    }

    // --- Base64 transport cap (P2-6) ---

    @Test
    public void effectiveBase64ReadLimit_capsAtTwentyMegabytesAndKeepsTheDefault() {
        long eightMb = 8L * 1024L * 1024L;
        long twentyMb = 20L * 1024L * 1024L;

        assertEquals(eightMb, WhatsAppMediaResolver.effectiveBase64ReadLimit(eightMb));
        assertEquals(twentyMb, WhatsAppMediaResolver.effectiveBase64ReadLimit(50L * 1024L * 1024L));
        assertEquals(0L, WhatsAppMediaResolver.effectiveBase64ReadLimit(0L));
        assertEquals(0L, WhatsAppMediaResolver.effectiveBase64ReadLimit(-1L));
    }

    // --- Revoked SAF grant (P1-3) ---

    @Test
    public void invalidateIndexIfAccessLost_clearsTheIndexAndKeepsTheUri() {
        Context context = ApplicationProvider.getApplicationContext();
        PreferencesManager preferences = PreferencesManager.getPreferencesInstance(context);
        preferences.setBotJsWhatsAppMediaTreeUri(
                "content://com.android.externalstorage.documents/tree/primary%3AWhatsApp");
        preferences.setBotJsWhatsAppIndexJson("{\"version\":1}");
        preferences.setBotJsWhatsAppProfile(WhatsAppStorageDiscovery.PROFILE_STANDARD);

        WhatsAppMediaResolver resolver = new WhatsAppMediaResolver(context);

        // Robolectric has no persisted URI grants: the stored URI is effectively revoked.
        assertFalse(resolver.hasMediaFolderAccess());
        assertTrue(resolver.invalidateIndexIfAccessLost());
        assertNull(preferences.getBotJsWhatsAppIndexJson());
        assertNull(preferences.getBotJsWhatsAppProfile());
        assertNotNull(preferences.getBotJsWhatsAppMediaTreeUri());
        // Nothing left to invalidate.
        assertFalse(resolver.invalidateIndexIfAccessLost());
    }
}
