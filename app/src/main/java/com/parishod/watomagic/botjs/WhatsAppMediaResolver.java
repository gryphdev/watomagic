package com.parishod.watomagic.botjs;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.parishod.watomagic.botjs.WhatsAppStorageDiscovery.DiscoveryResult;
import com.parishod.watomagic.botjs.WhatsAppStorageDiscovery.FolderRef;
import com.parishod.watomagic.model.preferences.PreferencesManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves the newest WhatsApp media file of a given kind using the cached folder index,
 * then reads it safely within the policy limits.
 *
 * <p>Only the indexed folders are queried (plus {@code Private/} and the weekly voice-note
 * folders). There is no recursive walk over the whole SAF tree.</p>
 */
public class WhatsAppMediaResolver {

    private static final String TAG = "WhatsAppMediaResolver";

    static final long WINDOW_BEFORE_MS = 5_000L;
    static final long WINDOW_AFTER_MS = 120_000L;
    static final long FALLBACK_RECENT_MS = 10L * 60L * 1_000L;

    static final int MAX_FOLDER_ROWS = 500;
    static final long FOLDER_TIME_BUDGET_MS = 2_000L;
    static final long RESOLVE_TIME_BUDGET_MS = 5_000L;
    static final long MAX_BASE64_READ_BYTES = 20L * 1024L * 1024L;
    static final int MAX_VOICE_NOTE_WEEKS = 3;
    static final int MAX_CONSUMED_IDS = 512;

    public static final long CONFIDENCE_HIGH = 100L;
    public static final long CONFIDENCE_LOW = 10L;

    private static final String PRIVATE_DIR = "Private";
    private static final String SENT_DIR = "Sent";
    private static final int BUFFER_SIZE = 8192;

    private static final String[] FILE_PROJECTION = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE
    };

    private static final String[] DIR_PROJECTION = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
    };

    private static final Pattern DATE_HINT = Pattern.compile(
            "(?<!\\d)((?:19|20)\\d{2})(0[1-9]|1[0-2])(0[1-9]|[12]\\d|3[01])(?!\\d)");

    private static final Set<String> CONSUMED_DOCUMENT_IDS = new LinkedHashSet<>();

    private final Context context;

    public WhatsAppMediaResolver(@NonNull Context context) {
        this.context = context.getApplicationContext();
        AttachmentPolicy.applyAttachmentLimits(this.context);
    }

    /**
     * Returns true only when a tree URI is stored, its READ grant is still persisted and
     * the tree document can be read. Never throws.
     */
    public boolean hasMediaFolderAccess() {
        String treeUriString = PreferencesManager.getPreferencesInstance(context)
                .getBotJsWhatsAppMediaTreeUri();
        if (treeUriString == null || treeUriString.isEmpty()) {
            return false;
        }

        Uri treeUri;
        try {
            treeUri = Uri.parse(treeUriString);
        } catch (Exception e) {
            return false;
        }
        if (!DocumentsContract.isTreeUri(treeUri)) {
            return false;
        }

        try {
            boolean persisted = false;
            for (android.content.UriPermission permission
                    : context.getContentResolver().getPersistedUriPermissions()) {
                if (permission.isReadPermission() && treeUri.equals(permission.getUri())) {
                    persisted = true;
                    break;
                }
            }
            return persisted && canReadTree(treeUri);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean canReadTree(@NonNull Uri treeUri) {
        try {
            String documentId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId);
            try (Cursor cursor = context.getContentResolver().query(documentUri,
                    new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID}, null, null, null)) {
                return cursor != null && cursor.moveToFirst();
            }
        } catch (SecurityException e) {
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Resolves the best candidate for the given kind and notification timestamp.
     */
    @Nullable
    public ResolvedMedia resolveLatest(long notificationTimestamp, @NonNull AttachmentPolicy.Kind kind) {
        if (kind == AttachmentPolicy.Kind.OTHER) {
            return null;
        }
        CancellationSignal signal = new CancellationSignal();
        try {
            Uri treeUri = storedTreeUri();
            if (treeUri == null) {
                return null;
            }
            if (!hasMediaFolderAccess()) {
                // The persisted grant was revoked: drop the stale index so nothing keeps
                // reporting the folder as linked.
                invalidateIndexIfAccessLost();
                return null;
            }

            long deadline = SystemClock.elapsedRealtime() + RESOLVE_TIME_BUDGET_MS;

            DiscoveryResult index = WhatsAppStorageDiscovery.load(context, signal, deadline);
            List<FolderPlan> plans = index != null && index.valid
                    ? folderPlansFor(index, kind)
                    : Collections.emptyList();
            boolean rediscovered = false;

            if (plans.isEmpty()) {
                DiscoveryResult fresh = WhatsAppStorageDiscovery.discoverAndSave(
                        context, treeUri, signal, deadline);
                rediscovered = true;
                if (fresh != null && fresh.valid) {
                    plans = folderPlansFor(fresh, kind);
                }
            }
            if (plans.isEmpty()) {
                return null;
            }

            List<MediaCandidate> candidates = new ArrayList<>();
            collectPlans(treeUri, plans, kind, candidates, signal, deadline);

            if (candidates.isEmpty() && !rediscovered) {
                // The indexed folder may have been moved or emptied: re-discover once.
                DiscoveryResult fresh = WhatsAppStorageDiscovery.discoverAndSave(
                        context, treeUri, signal, deadline);
                if (fresh != null && fresh.valid) {
                    List<FolderPlan> refreshed = folderPlansFor(fresh, kind);
                    candidates.clear();
                    collectPlans(treeUri, refreshed, kind, candidates, signal, deadline);
                }
            }

            Selection selection = selectBest(candidates, notificationTimestamp, snapshotConsumed());
            if (selection == null) {
                return null;
            }

            MediaCandidate best = selection.candidate;
            markConsumed(best.documentId);
            return new ResolvedMedia(best.uri, best.displayName, best.mimeType,
                    best.size, best.lastModified, selection.confidence);
        } catch (SecurityException e) {
            Log.w(TAG, "Permission lost while reading WhatsApp media");
            clearStoredMedia();
            return null;
        } catch (Exception e) {
            Log.w(TAG, "Could not resolve WhatsApp media");
            return null;
        } finally {
            signal.cancel();
        }
    }

    /**
     * Clears the cached index when the stored tree URI no longer has a persisted read grant.
     * The URI itself is kept so the user can relink the same folder.
     *
     * @return {@code true} when a stale index was removed.
     */
    @VisibleForTesting
    boolean invalidateIndexIfAccessLost() {
        if (hasMediaFolderAccess()) {
            return false;
        }
        PreferencesManager preferences = PreferencesManager.getPreferencesInstance(context);
        if (preferences.getBotJsWhatsAppIndexJson() == null
                && preferences.getBotJsWhatsAppProfile() == null) {
            return false;
        }
        preferences.setBotJsWhatsAppIndexJson(null);
        preferences.setBotJsWhatsAppProfile(null);
        return true;
    }

    /**
     * Reads the newest image near the notification timestamp as raw Base64 (no recompression).
     */
    @Nullable
    public String readLatestImageBase64(long notificationTimestamp) {
        ResolvedMedia media = resolveLatest(notificationTimestamp, AttachmentPolicy.Kind.IMAGE);
        if (media == null) {
            return null;
        }
        return readFileAsBase64(media.uri, AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.IMAGE),
                media.size);
    }

    /**
     * Reads a document as Base64, returning {@code null} when it exceeds {@code maxBytes}
     * (checked against the known size first, then enforced while streaming).
     */
    @Nullable
    public String readFileAsBase64(@NonNull Uri uri, long maxBytes) {
        long knownSize = queryKnownSize(uri);
        return readFileAsBase64(uri, maxBytes, knownSize);
    }

    @Nullable
    private String readFileAsBase64(@NonNull Uri uri, long maxBytes, long knownSize) {
        maxBytes = effectiveBase64ReadLimit(maxBytes);
        if (maxBytes <= 0L) {
            return null;
        }
        if (knownSize > maxBytes) {
            Log.w(TAG, "Known size exceeds the configured limit");
            return null;
        }

        try (InputStream inputStream = context.getContentResolver().openInputStream(uri)) {
            if (inputStream == null) {
                return null;
            }
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[BUFFER_SIZE];
            long total = 0L;
            int read;
            while ((read = inputStream.read(chunk)) != -1) {
                total += read;
                if (total > maxBytes) {
                    Log.w(TAG, "Media exceeds the configured limit while reading");
                    return null;
                }
                buffer.write(chunk, 0, read);
            }
            return Base64.encodeToString(buffer.toByteArray(), Base64.NO_WRAP);
        } catch (SecurityException e) {
            Log.w(TAG, "Permission lost while reading a media file");
            clearStoredMedia();
            return null;
        } catch (IOException e) {
            Log.e(TAG, "Error reading media file", e);
            return null;
        }
    }

    /**
     * Caps the number of bytes read for Base64 transport. The configured per-kind limit still
     * applies; this is a hard ceiling independent of the policy defaults.
     */
    @VisibleForTesting
    static long effectiveBase64ReadLimit(long requestedBytes) {
        if (requestedBytes <= 0L) {
            return 0L;
        }
        return Math.min(requestedBytes, MAX_BASE64_READ_BYTES);
    }

    @VisibleForTesting
    static long queryKnownSize(@Nullable ContentResolver resolver, @Nullable Uri uri) {
        if (resolver == null || uri == null) {
            return 0L;
        }
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.SIZE},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (index >= 0 && !cursor.isNull(index)) {
                    long size = cursor.getLong(index);
                    return size > 0L ? size : 0L;
                }
            }
        } catch (Exception e) {
            Log.d(TAG, "Could not read the media size");
        }
        return 0L;
    }

    private long queryKnownSize(@NonNull Uri uri) {
        return queryKnownSize(context.getContentResolver(), uri);
    }

    @Nullable
    private Uri storedTreeUri() {
        String value = PreferencesManager.getPreferencesInstance(context)
                .getBotJsWhatsAppMediaTreeUri();
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            Uri uri = Uri.parse(value);
            return DocumentsContract.isTreeUri(uri) ? uri : null;
        } catch (Exception e) {
            return null;
        }
    }

    @NonNull
    private static List<FolderPlan> folderPlansFor(@NonNull DiscoveryResult index,
                                                   @NonNull AttachmentPolicy.Kind kind) {
        List<FolderPlan> plans = new ArrayList<>(2);
        switch (kind) {
            case IMAGE:
                addPlan(plans, index.folderFor(WhatsAppStorageDiscovery.KEY_IMAGE), false);
                break;
            case DOCUMENT:
                addPlan(plans, index.folderFor(WhatsAppStorageDiscovery.KEY_DOCUMENT), false);
                break;
            case AUDIO:
                addPlan(plans, index.folderFor(WhatsAppStorageDiscovery.KEY_AUDIO), false);
                addPlan(plans, index.folderFor(WhatsAppStorageDiscovery.KEY_VOICE_NOTES), true);
                break;
            case VIDEO:
                addPlan(plans, index.folderFor(WhatsAppStorageDiscovery.KEY_VIDEO), false);
                break;
            case OTHER:
            default:
                break;
        }
        return plans;
    }

    private static void addPlan(@NonNull List<FolderPlan> plans, @Nullable FolderRef folder,
                                boolean weekly) {
        if (folder != null) {
            plans.add(new FolderPlan(folder, weekly));
        }
    }

    private void collectPlans(@NonNull Uri treeUri, @NonNull List<FolderPlan> plans,
                              @NonNull AttachmentPolicy.Kind kind,
                              @NonNull List<MediaCandidate> out,
                              @Nullable CancellationSignal signal, long deadline) {
        for (FolderPlan plan : plans) {
            if (isCancelled(signal)) {
                return;
            }
            collectFromPlan(treeUri, plan, kind, out, signal, deadline);
        }
    }

    private void collectFromPlan(@NonNull Uri treeUri, @NonNull FolderPlan plan,
                                 @NonNull AttachmentPolicy.Kind kind,
                                 @NonNull List<MediaCandidate> out,
                                 @Nullable CancellationSignal signal, long deadline) {
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri, plan.folder.documentId);

        collectFolder(treeUri, childrenUri, kind, out, signal, deadline);

        if (plan.weekly) {
            List<FolderEntry> weeks = listWeekFolders(treeUri, plan.folder.documentId,
                    signal, deadline);
            int limit = Math.min(MAX_VOICE_NOTE_WEEKS, weeks.size());
            for (int i = 0; i < limit; i++) {
                if (isCancelled(signal)) {
                    return;
                }
                Uri weekChildren = DocumentsContract.buildChildDocumentsUriUsingTree(
                        treeUri, weeks.get(i).documentId);
                collectFolder(treeUri, weekChildren, kind, out, signal, deadline);
            }
            return;
        }

        FolderEntry privateDir = findChildDir(treeUri, plan.folder.documentId, PRIVATE_DIR,
                signal, deadline);
        if (privateDir != null) {
            Uri privateChildren = DocumentsContract.buildChildDocumentsUriUsingTree(
                    treeUri, privateDir.documentId);
            collectFolder(treeUri, privateChildren, kind, out, signal, deadline);
        }
    }

    private void collectFolder(@NonNull Uri treeUri, @NonNull Uri childrenUri,
                               @NonNull AttachmentPolicy.Kind kind,
                               @NonNull List<MediaCandidate> out,
                               @Nullable CancellationSignal signal, long deadline) {
        int before = out.size();
        boolean honored = false;

        ContentResolver resolver = context.getContentResolver();
        Bundle queryArgs = buildFileQueryArgs();

        Cursor cursor = null;
        try {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    cursor = resolver.query(childrenUri, FILE_PROJECTION, queryArgs, signal);
                } else {
                    cursor = resolver.query(childrenUri, FILE_PROJECTION, null, null, null, signal);
                }
            } catch (IllegalArgumentException | UnsupportedOperationException e) {
                // Some providers reject the Bundle query arguments; fall back to a plain query.
                cursor = resolver.query(childrenUri, FILE_PROJECTION, null, null, null, signal);
            }
            if (cursor != null) {
                honored = honorsLimit(cursor);
                if (!honored) {
                    Log.d(TAG, "Provider ignored sort/limit; iterating one bounded folder");
                }
                readCandidates(cursor, treeUri, kind, out, maxRowsFor(honored), signal, deadline);
            }
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            Log.w(TAG, "Could not query a media folder");
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }

        // LIMIT=1 may return a newer file of a different kind (e.g. a .docx next to a .pdf).
        // Only then, scan this one folder again without the sort/limit hints, bounded.
        if (honored && out.size() == before) {
            collectFolderWithoutArgs(treeUri, childrenUri, kind, out, signal, deadline);
        }
    }

    /**
     * Query arguments for a top-1 newest-first folder read. The direction is an int because
     * providers read it with {@code Bundle.getInt}; a string silently degrades to ascending
     * and the "newest" candidate becomes the oldest file.
     */
    @VisibleForTesting
    @NonNull
    static Bundle buildFileQueryArgs() {
        Bundle queryArgs = new Bundle();
        queryArgs.putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS,
                new String[]{DocumentsContract.Document.COLUMN_LAST_MODIFIED});
        queryArgs.putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION,
                ContentResolver.QUERY_SORT_DIRECTION_DESCENDING);
        queryArgs.putInt(ContentResolver.QUERY_ARG_LIMIT, 1);
        return queryArgs;
    }

    /**
     * Maximum rows to read from one folder cursor: a single row when the provider honored
     * the limit, otherwise the bounded full-folder budget.
     */
    @VisibleForTesting
    static int maxRowsFor(boolean honored) {
        return honored ? 1 : MAX_FOLDER_ROWS;
    }

    private void collectFolderWithoutArgs(@NonNull Uri treeUri, @NonNull Uri childrenUri,
                                          @NonNull AttachmentPolicy.Kind kind,
                                          @NonNull List<MediaCandidate> out,
                                          @Nullable CancellationSignal signal, long deadline) {
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(childrenUri, FILE_PROJECTION,
                    null, null, null, signal);
            if (cursor != null) {
                readCandidates(cursor, treeUri, kind, out, MAX_FOLDER_ROWS, signal, deadline);
            }
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            Log.w(TAG, "Could not query a media folder without query arguments");
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    private void readCandidates(@NonNull Cursor cursor, @NonNull Uri treeUri,
                                @NonNull AttachmentPolicy.Kind kind,
                                @NonNull List<MediaCandidate> out, int maxRows,
                                @Nullable CancellationSignal signal, long deadline) {
        long limit = deadline > 0L
                ? deadline
                : SystemClock.elapsedRealtime() + FOLDER_TIME_BUDGET_MS;
        int rows = 0;
        while (rows < maxRows
                && !isCancelled(signal)
                && SystemClock.elapsedRealtime() <= limit
                && cursor.moveToNext()) {
            rows++;

            String mime = getString(cursor, DocumentsContract.Document.COLUMN_MIME_TYPE);
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                continue;
            }
            String documentId = getString(cursor,
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            String displayName = getString(cursor,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            if (documentId == null) {
                continue;
            }

            Uri documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId);
            String resolvedMime = AttachmentPolicy.resolveMime(mime, displayName);
            if (AttachmentPolicy.MIME_OCTET_STREAM.equals(resolvedMime)) {
                try {
                    String providerMime = context.getContentResolver().getType(documentUri);
                    if (providerMime != null && !providerMime.isEmpty()) {
                        resolvedMime = AttachmentPolicy.resolveMime(providerMime, displayName);
                    }
                } catch (SecurityException e) {
                    throw e;
                } catch (Exception e) {
                    Log.d(TAG, "Could not resolve the provider MIME type");
                }
            }
            if (!matchesKind(resolvedMime, displayName, kind)) {
                continue;
            }

            long lastModified = getLong(cursor,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED, 0L);
            long size = getLong(cursor, DocumentsContract.Document.COLUMN_SIZE, 0L);
            out.add(new MediaCandidate(documentUri, documentId, displayName,
                    resolvedMime, size, lastModified));
        }
    }

    private static boolean isCancelled(@Nullable CancellationSignal signal) {
        return signal != null && signal.isCanceled();
    }

    @VisibleForTesting
    static boolean honorsLimit(@NonNull Cursor cursor) {
        Bundle extras = cursor.getExtras();
        if (extras == null) {
            return false;
        }
        return honorsQueryArgs(extras.getStringArray(ContentResolver.EXTRA_HONORED_ARGS));
    }

    /**
     * A provider only counts as honoring the query when it reports limit, sort columns and
     * sort direction; otherwise the row order is unknown and the folder is read in full.
     */
    @VisibleForTesting
    static boolean honorsQueryArgs(@Nullable String[] honored) {
        if (honored == null) {
            return false;
        }
        boolean limit = false;
        boolean sort = false;
        boolean direction = false;
        for (String arg : honored) {
            if (ContentResolver.QUERY_ARG_LIMIT.equals(arg)) {
                limit = true;
            } else if (ContentResolver.QUERY_ARG_SORT_COLUMNS.equals(arg)) {
                sort = true;
            } else if (ContentResolver.QUERY_ARG_SORT_DIRECTION.equals(arg)) {
                direction = true;
            }
        }
        return limit && sort && direction;
    }

    @Nullable
    private FolderEntry findChildDir(@NonNull Uri treeUri, @NonNull String parentDocumentId,
                                     @NonNull String wantedName,
                                     @Nullable CancellationSignal signal, long deadline) {
        List<FolderEntry> dirs = listChildDirs(treeUri, parentDocumentId, signal, deadline);
        for (FolderEntry dir : dirs) {
            if (wantedName.equals(dir.displayName)) {
                return dir;
            }
        }
        return null;
    }

    @NonNull
    private List<FolderEntry> listWeekFolders(@NonNull Uri treeUri, @NonNull String parentDocumentId,
                                              @Nullable CancellationSignal signal, long deadline) {
        List<FolderEntry> weeks = new ArrayList<>();
        for (FolderEntry dir : listChildDirs(treeUri, parentDocumentId, signal, deadline)) {
            if (isWeekFolderName(dir.displayName)) {
                weeks.add(dir);
            }
        }
        Collections.sort(weeks, new Comparator<FolderEntry>() {
            @Override
            public int compare(FolderEntry left, FolderEntry right) {
                return right.displayName.compareTo(left.displayName);
            }
        });
        return weeks;
    }

    @NonNull
    private List<FolderEntry> listChildDirs(@NonNull Uri treeUri, @NonNull String parentDocumentId,
                                            @Nullable CancellationSignal signal, long deadline) {
        List<FolderEntry> dirs = new ArrayList<>();
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri, parentDocumentId);
        long limit = deadline > 0L
                ? deadline
                : SystemClock.elapsedRealtime() + FOLDER_TIME_BUDGET_MS;
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(childrenUri, DIR_PROJECTION,
                    null, null, null, signal);
            if (cursor == null) {
                return dirs;
            }
            int rows = 0;
            while (rows < MAX_FOLDER_ROWS
                    && !isCancelled(signal)
                    && SystemClock.elapsedRealtime() <= limit
                    && cursor.moveToNext()) {
                rows++;
                String mime = getString(cursor, DocumentsContract.Document.COLUMN_MIME_TYPE);
                String documentId = getString(cursor,
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                String displayName = getString(cursor,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                if (documentId == null || displayName == null
                        || !DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    continue;
                }
                if (SENT_DIR.equals(displayName)) {
                    continue;
                }
                dirs.add(new FolderEntry(documentId, displayName));
            }
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            Log.w(TAG, "Could not list media subfolders");
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return dirs;
    }

    @VisibleForTesting
    static boolean isWeekFolderName(@Nullable String name) {
        if (name == null || name.length() != 6) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        int year = Integer.parseInt(name.substring(0, 4));
        int week = Integer.parseInt(name.substring(4, 6));
        return year >= 2000 && year <= 2099 && week >= 1 && week <= 53;
    }

    /**
     * Classifies wildcard MIME types ({@code image/*}, {@code audio/*}, {@code video/*}) by
     * their prefix, or returns {@code null} when the MIME is not a known wildcard.
     */
    @VisibleForTesting
    @Nullable
    static AttachmentPolicy.Kind kindForWildcardMime(@Nullable String mime) {
        String normalized = AttachmentPolicy.normalizeMime(mime);
        if (normalized == null) {
            return null;
        }
        switch (normalized.toLowerCase(Locale.US)) {
            case "image/*":
                return AttachmentPolicy.Kind.IMAGE;
            case "audio/*":
                return AttachmentPolicy.Kind.AUDIO;
            case "video/*":
                return AttachmentPolicy.Kind.VIDEO;
            default:
                return null;
        }
    }

    /**
     * Classifies a file by MIME first, using the filename extension only when the MIME is
     * missing or generic. Wildcard MIME types are classified by prefix.
     */
    @VisibleForTesting
    static boolean matchesKind(@Nullable String mime, @Nullable String displayName,
                               @NonNull AttachmentPolicy.Kind kind) {
        AttachmentPolicy.Kind wildcard = kindForWildcardMime(mime);
        if (wildcard != null) {
            return wildcard == kind;
        }
        return AttachmentPolicy.kindForMime(mime, displayName) == kind;
    }

    /**
     * Picks the best candidate for the notification timestamp. Candidates already returned in
     * this process are skipped while an alternative exists.
     */
    @VisibleForTesting
    @Nullable
    static Selection selectBest(@NonNull List<MediaCandidate> candidates, long notificationTimestamp,
                                @Nullable Set<String> consumed) {
        Set<String> excluded = consumed != null ? consumed : Collections.<String>emptySet();
        Selection best = bestFrom(candidates, notificationTimestamp, excluded);
        if (best == null && !excluded.isEmpty()) {
            best = bestFrom(candidates, notificationTimestamp, Collections.<String>emptySet());
        }
        return best;
    }

    @Nullable
    private static Selection bestFrom(@NonNull List<MediaCandidate> candidates,
                                      long notificationTimestamp,
                                      @NonNull Set<String> excluded) {
        MediaCandidate windowBest = null;
        long windowDistance = Long.MAX_VALUE;
        MediaCandidate recentBest = null;
        MediaCandidate datedBest = null;
        MediaCandidate unknownBest = null;
        boolean hasUnknownCandidate = false;

        for (MediaCandidate candidate : candidates) {
            if (candidate.documentId != null && excluded.contains(candidate.documentId)) {
                continue;
            }
            long modified = candidate.lastModified;
            if (modified > 0L
                    && modified >= notificationTimestamp - WINDOW_BEFORE_MS
                    && modified <= notificationTimestamp + WINDOW_AFTER_MS) {
                long distance = Math.abs(modified - notificationTimestamp);
                if (windowBest == null || distance < windowDistance
                        || (distance == windowDistance && isBetterTieBreak(candidate, windowBest))) {
                    windowBest = candidate;
                    windowDistance = distance;
                }
            } else if (modified > 0L
                    && modified >= notificationTimestamp - FALLBACK_RECENT_MS
                    && modified <= notificationTimestamp + FALLBACK_RECENT_MS) {
                if (recentBest == null || modified > recentBest.lastModified
                        || (modified == recentBest.lastModified
                        && isBetterTieBreak(candidate, recentBest))) {
                    recentBest = candidate;
                }
            } else if (modified > 0L) {
                // A real timestamp outside both windows still beats a candidate with no
                // usable timestamp at all. It is never attached when every candidate is dated
                // and all of them are out of range.
                if (datedBest == null || isBetterTieBreak(candidate, datedBest)) {
                    datedBest = candidate;
                }
            } else {
                hasUnknownCandidate = true;
                if (unknownBest == null || isBetterTieBreak(candidate, unknownBest)) {
                    unknownBest = candidate;
                }
            }
        }

        if (windowBest != null) {
            return new Selection(windowBest, CONFIDENCE_HIGH);
        }
        if (recentBest != null) {
            return new Selection(recentBest, CONFIDENCE_LOW);
        }
        if (datedBest != null && hasUnknownCandidate) {
            return new Selection(datedBest, CONFIDENCE_LOW);
        }
        if (unknownBest != null) {
            return new Selection(unknownBest, CONFIDENCE_LOW);
        }
        return null;
    }

    /**
     * Tie-break: newest usable {@code lastModified} first; when both are unknown/equal, the
     * {@code YYYYMMDD} hint in the filename wins. A zero {@code lastModified} never wins or
     * loses on its own, it is simply ignored for the comparison.
     */
    @VisibleForTesting
    static boolean isBetterTieBreak(@NonNull MediaCandidate candidate,
                                    @NonNull MediaCandidate current) {
        long candidateModified = candidate.lastModified > 0L ? candidate.lastModified : 0L;
        long currentModified = current.lastModified > 0L ? current.lastModified : 0L;
        if (candidateModified != currentModified) {
            return candidateModified > currentModified;
        }
        long candidateDate = parseDateHint(candidate.displayName);
        long currentDate = parseDateHint(current.displayName);
        return candidateDate > currentDate;
    }

    /**
     * Extracts the {@code YYYYMMDD} hint from a WhatsApp-style filename, or {@code -1}.
     */
    @VisibleForTesting
    static long parseDateHint(@Nullable String name) {
        if (name == null) {
            return -1L;
        }
        Matcher matcher = DATE_HINT.matcher(name);
        if (!matcher.find()) {
            return -1L;
        }
        try {
            return Long.parseLong(matcher.group(1) + matcher.group(2) + matcher.group(3));
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static synchronized void markConsumed(@Nullable String documentId) {
        if (documentId == null) {
            return;
        }
        CONSUMED_DOCUMENT_IDS.add(documentId);
        if (CONSUMED_DOCUMENT_IDS.size() > MAX_CONSUMED_IDS) {
            Iterator<String> iterator = CONSUMED_DOCUMENT_IDS.iterator();
            if (iterator.hasNext()) {
                iterator.next();
                iterator.remove();
            }
        }
    }

    @NonNull
    private static synchronized Set<String> snapshotConsumed() {
        return new HashSet<>(CONSUMED_DOCUMENT_IDS);
    }

    private void clearStoredMedia() {
        PreferencesManager preferences = PreferencesManager.getPreferencesInstance(context);
        String value = preferences.getBotJsWhatsAppMediaTreeUri();
        if (value != null) {
            try {
                context.getContentResolver().releasePersistableUriPermission(Uri.parse(value),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
                // The grant may already be gone; clearing preferences is still required.
            }
        }
        preferences.clearBotJsWhatsAppMedia();
    }

    @Nullable
    private static String getString(@NonNull Cursor cursor, @NonNull String column) {
        int index = cursor.getColumnIndex(column);
        if (index < 0 || cursor.isNull(index)) {
            return null;
        }
        return cursor.getString(index);
    }

    private static long getLong(@NonNull Cursor cursor, @NonNull String column, long fallback) {
        int index = cursor.getColumnIndex(column);
        if (index < 0 || cursor.isNull(index)) {
            return fallback;
        }
        return cursor.getLong(index);
    }

    /**
     * Metadata of a resolved media file.
     */
    public static final class ResolvedMedia {
        public final Uri uri;
        public final String displayName;
        public final String mime;
        public final long size;
        public final long lastModified;
        public final long confidence;

        ResolvedMedia(@NonNull Uri uri, @Nullable String displayName, @NonNull String mime,
                      long size, long lastModified, long confidence) {
            this.uri = uri;
            this.displayName = displayName;
            this.mime = mime;
            this.size = size;
            this.lastModified = lastModified;
            this.confidence = confidence;
        }
    }

    static final class MediaCandidate {
        final Uri uri;
        final String documentId;
        final String displayName;
        final String mimeType;
        final long size;
        final long lastModified;

        MediaCandidate(@Nullable Uri uri, @Nullable String documentId, @Nullable String displayName,
                       @Nullable String mimeType, long size, long lastModified) {
            this.uri = uri;
            this.documentId = documentId;
            this.displayName = displayName;
            this.mimeType = mimeType;
            this.size = size;
            this.lastModified = lastModified;
        }
    }

    static final class Selection {
        final MediaCandidate candidate;
        final long confidence;

        Selection(@NonNull MediaCandidate candidate, long confidence) {
            this.candidate = candidate;
            this.confidence = confidence;
        }
    }

    private static final class FolderPlan {
        final FolderRef folder;
        final boolean weekly;

        FolderPlan(@NonNull FolderRef folder, boolean weekly) {
            this.folder = folder;
            this.weekly = weekly;
        }
    }

    private static final class FolderEntry {
        final String documentId;
        final String displayName;

        FolderEntry(@NonNull String documentId, @NonNull String displayName) {
            this.documentId = documentId;
            this.displayName = displayName;
        }
    }
}
