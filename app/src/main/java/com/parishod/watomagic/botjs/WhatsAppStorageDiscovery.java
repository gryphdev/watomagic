package com.parishod.watomagic.botjs;

import android.content.ContentResolver;
import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.parishod.watomagic.model.preferences.PreferencesManager;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Bounded discovery of the WhatsApp media folder structure over a SAF tree URI.
 *
 * <p>The scan walks at most {@link #MAX_DEPTH} levels (relative to a recognized profile
 * root such as {@code WhatsApp}, {@code WhatsApp Business} or an {@code accounts/<n>}
 * directory), visits at most {@link #MAX_NODES} documents and stops after
 * {@link #MAX_TIME_MS} milliseconds. Cycles are cut with a set of visited document ids.
 * The result is a small index ({@code kind -> folder}) that is cached in preferences and
 * reused by {@link WhatsAppMediaResolver}.</p>
 *
 * <p>Invalid selections are reported with a stable {@code reason} code and an optional
 * {@code suggestion} code; the UI is responsible for translating them.</p>
 */
public final class WhatsAppStorageDiscovery {

    private static final String TAG = "WhatsAppStorageDiscovery";

    public static final int VERSION = 1;
    public static final long INDEX_TTL_MS = 7L * 24L * 60L * 60L * 1000L;

    public static final int MAX_DEPTH = 3;
    public static final int MAX_NODES = 250;
    public static final long MAX_TIME_MS = 3_000L;

    public static final String PROFILE_STANDARD = "standard";
    public static final String PROFILE_BUSINESS = "business";

    public static final String KEY_IMAGE = "image";
    public static final String KEY_DOCUMENT = "document";
    public static final String KEY_AUDIO = "audio";
    public static final String KEY_VOICE_NOTES = "voice_notes";
    public static final String KEY_VIDEO = "video";
    public static final String KEY_STICKER = "sticker";

    public static final String REASON_NOT_TREE_URI = "not_tree_uri";
    public static final String REASON_NOT_DIRECTORY = "not_directory";
    public static final String REASON_EMPTY_TREE = "empty_tree";
    public static final String REASON_SELECTED_MEDIA_SUBFOLDER = "selected_media_subfolder";
    public static final String REASON_NO_KNOWN_FOLDERS = "no_known_folders";
    public static final String REASON_FOLDERS_TOO_DEEP = "folders_too_deep";
    public static final String REASON_BUDGET_EXHAUSTED = "budget_exhausted";

    public static final String SUGGESTION_CHOOSE_WHATSAPP_ROOT = "choose_whatsapp_root";

    private static final String[] ROOT_PROJECTION = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
    };

    private static final String[] CHILD_PROJECTION = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
    };

    private static final Object DISCOVERY_LOCK = new Object();

    private WhatsAppStorageDiscovery() {
    }

    /**
     * Scans the given tree URI once. Concurrent callers are serialized, so a single scan
     * runs at a time per process.
     */
    @NonNull
    public static DiscoveryResult discover(@NonNull Context context, @Nullable Uri treeUri) {
        return discover(context, treeUri, null, 0L);
    }

    /**
     * Scans the given tree URI, aborting as soon as {@code signal} is cancelled.
     */
    @NonNull
    public static DiscoveryResult discover(@NonNull Context context, @Nullable Uri treeUri,
                                           @Nullable CancellationSignal signal) {
        return discover(context, treeUri, signal, 0L);
    }

    /**
     * Scans the given tree URI sharing a caller-owned deadline. {@code deadlineUptimeMs} is an
     * absolute {@link SystemClock#elapsedRealtime()} value; {@code 0} means "start a fresh
     * budget". The scan never exceeds {@link #MAX_TIME_MS} even when the shared deadline is
     * farther away.
     */
    @NonNull
    public static DiscoveryResult discover(@NonNull Context context, @Nullable Uri treeUri,
                                           @Nullable CancellationSignal signal,
                                           long deadlineUptimeMs) {
        synchronized (DISCOVERY_LOCK) {
            return discoverInternal(context, treeUri, signal, deadlineUptimeMs);
        }
    }

    /**
     * Discovers and persists the index atomically: no other {@code save}/{@code load} can
     * interleave between the scan and the write. Invalid results are never persisted.
     */
    @NonNull
    public static DiscoveryResult discoverAndSave(@NonNull Context context,
                                                  @Nullable Uri treeUri,
                                                  @Nullable CancellationSignal signal) {
        return discoverAndSave(context, treeUri, signal, 0L);
    }

    /**
     * Same as {@link #discoverAndSave(Context, Uri, CancellationSignal)} but sharing the
     * caller deadline (absolute {@link SystemClock#elapsedRealtime()} value).
     */
    @NonNull
    public static DiscoveryResult discoverAndSave(@NonNull Context context,
                                                  @Nullable Uri treeUri,
                                                  @Nullable CancellationSignal signal,
                                                  long deadlineUptimeMs) {
        synchronized (DISCOVERY_LOCK) {
            DiscoveryResult result = discoverInternal(context, treeUri, signal, deadlineUptimeMs);
            if (result.valid) {
                saveInternal(context, result);
            }
            return result;
        }
    }

    /**
     * Returns the cached index while it is fresh, otherwise re-discovers it once using the
     * stored tree URI. Returns {@code null} when no tree URI is stored.
     */
    @Nullable
    public static DiscoveryResult load(@NonNull Context context) {
        return load(context, null, 0L);
    }

    /**
     * Same as {@link #load(Context)} but aborts the rediscovery when {@code signal} is cancelled.
     */
    @Nullable
    public static DiscoveryResult load(@NonNull Context context,
                                       @Nullable CancellationSignal signal) {
        return load(context, signal, 0L);
    }

    /**
     * Same as {@link #load(Context, CancellationSignal)} but sharing the caller deadline.
     */
    @Nullable
    public static DiscoveryResult load(@NonNull Context context,
                                       @Nullable CancellationSignal signal,
                                       long deadlineUptimeMs) {
        synchronized (DISCOVERY_LOCK) {
            PreferencesManager preferences = PreferencesManager.getPreferencesInstance(context);
            String treeUriString = preferences.getBotJsWhatsAppMediaTreeUri();
            if (treeUriString == null || treeUriString.isEmpty()) {
                return null;
            }

            DiscoveryResult cached = loadCached(context);
            if (cached != null && cached.valid) {
                return cached;
            }

            Uri treeUri;
            try {
                treeUri = Uri.parse(treeUriString);
            } catch (Exception e) {
                return cached;
            }

            DiscoveryResult discovered = discoverInternal(context, treeUri, signal, deadlineUptimeMs);
            if (discovered != null && discovered.valid) {
                saveInternal(context, discovered);
            }
            return discovered != null ? discovered : cached;
        }
    }

    /**
     * Returns the cached index only when it exists, is fresh and the SAF grant is still
     * persisted; never scans. A revoked grant clears the cached index so the UI stops
     * reporting the folder as linked.
     */
    @Nullable
    public static DiscoveryResult loadCached(@NonNull Context context) {
        PreferencesManager preferences = PreferencesManager.getPreferencesInstance(context);
        String json = preferences.getBotJsWhatsAppIndexJson();
        if (json == null || json.isEmpty()) {
            return null;
        }
        if (!hasStoredReadGrant(context, preferences.getBotJsWhatsAppMediaTreeUri())) {
            Log.w(TAG, "Discarding the WhatsApp media index: SAF grant is gone");
            preferences.setBotJsWhatsAppIndexJson(null);
            preferences.setBotJsWhatsAppProfile(null);
            return null;
        }
        try {
            DiscoveryResult result = DiscoveryResult.fromJson(json);
            if (result.version != VERSION) {
                return null;
            }
            return isFresh(result.timestamp, System.currentTimeMillis()) ? result : null;
        } catch (JSONException | RuntimeException e) {
            Log.w(TAG, "Discarding invalid WhatsApp media index");
            return null;
        }
    }

    /**
     * Returns true when the stored tree URI still holds a persisted read grant.
     */
    @VisibleForTesting
    static boolean hasStoredReadGrant(@NonNull Context context, @Nullable String treeUriString) {
        if (treeUriString == null || treeUriString.isEmpty()) {
            return false;
        }
        try {
            Uri treeUri = Uri.parse(treeUriString);
            if (!DocumentsContract.isTreeUri(treeUri)) {
                return false;
            }
            for (UriPermission permission
                    : context.getContentResolver().getPersistedUriPermissions()) {
                if (permission.isReadPermission() && treeUri.equals(permission.getUri())) {
                    return true;
                }
            }
        } catch (Exception e) {
            return false;
        }
        return false;
    }

    /**
     * Persists the index under the discovery lock so a concurrent scan cannot overwrite a
     * newer result with an older one.
     */
    public static void save(@NonNull Context context, @NonNull DiscoveryResult result) {
        synchronized (DISCOVERY_LOCK) {
            saveInternal(context, result);
        }
    }

    private static void saveInternal(@NonNull Context context, @NonNull DiscoveryResult result) {
        PreferencesManager preferences = PreferencesManager.getPreferencesInstance(context);
        preferences.setBotJsWhatsAppIndexJson(result.toJson().toString());
        preferences.setBotJsWhatsAppProfile(result.profile);
    }

    @VisibleForTesting
    static boolean isFresh(long timestamp, long now) {
        if (timestamp <= 0L) {
            return false;
        }
        long age = now - timestamp;
        return age >= 0L && age <= INDEX_TTL_MS;
    }

    @NonNull
    private static DiscoveryResult discoverInternal(@NonNull Context context, @Nullable Uri treeUri,
                                                    @Nullable CancellationSignal signal,
                                                    long deadlineUptimeMs) {
        if (treeUri == null || !DocumentsContract.isTreeUri(treeUri)) {
            return invalid(null, REASON_NOT_TREE_URI);
        }

        ContentResolver resolver = context.getContentResolver();
        String rootDocumentId;
        String rootName;
        try {
            rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocumentId);
            try (Cursor cursor = resolver.query(rootUri, ROOT_PROJECTION, null, null, null, signal)) {
                if (cursor == null || !cursor.moveToFirst()) {
                    return invalid(rootDocumentId, REASON_EMPTY_TREE);
                }
                String mime = getString(cursor, DocumentsContract.Document.COLUMN_MIME_TYPE);
                if (!DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    return invalid(rootDocumentId, REASON_NOT_DIRECTORY);
                }
                rootName = getString(cursor, DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            }
        } catch (SecurityException e) {
            Log.w(TAG, "Permission denied reading the selected tree");
            return invalid(null, REASON_EMPTY_TREE);
        } catch (Exception e) {
            Log.w(TAG, "Could not read the selected tree");
            return invalid(null, REASON_EMPTY_TREE);
        }

        if (folderKeyForName(rootName) != null) {
            return invalid(rootDocumentId, REASON_SELECTED_MEDIA_SUBFOLDER);
        }

        Map<String, Workspace> accounts = new LinkedHashMap<>();
        Workspace main = new Workspace(null);
        if ("WhatsApp Business".equals(rootName)) {
            main.profile = PROFILE_BUSINESS;
        }

        Budget budget = new Budget(deadlineUptimeMs);
        Set<String> visited = new HashSet<>();
        visited.add(rootDocumentId);

        Deque<Node> queue = new ArrayDeque<>();
        queue.add(new Node(rootDocumentId, rootName, 0, main));

        boolean budgetExhausted = false;

        while (!queue.isEmpty()) {
            if (budget.exhausted() || isCancelled(signal)) {
                budgetExhausted = true;
                break;
            }
            Node node = queue.removeFirst();
            if (node.depth > MAX_DEPTH) {
                continue;
            }

            Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, node.documentId);
            Cursor cursor = null;
            try {
                cursor = resolver.query(childrenUri, CHILD_PROJECTION, null, null, null, signal);
                if (cursor == null) {
                    continue;
                }
                while (cursor.moveToNext()) {
                    if (!budget.consumeNode() || isCancelled(signal)) {
                        budgetExhausted = true;
                        break;
                    }
                    String documentId = getString(cursor, DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                    String displayName = getString(cursor, DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                    String mime = getString(cursor, DocumentsContract.Document.COLUMN_MIME_TYPE);
                    if (documentId == null || displayName == null
                            || !DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                        continue;
                    }
                    if (!visited.add(documentId)) {
                        continue;
                    }

                    Workspace workspace = node.workspace;
                    int childDepth = node.depth + 1;
                    boolean isAccountDir = isAccountsContainer(node.displayName);
                    if (isAccountDir) {
                        workspace = accounts.get(documentId);
                        if (workspace == null) {
                            workspace = new Workspace(documentId);
                            workspace.profile = node.workspace.profile;
                            accounts.put(documentId, workspace);
                        }
                        // accounts/<n> behaves like a profile root for depth purposes.
                        childDepth = 0;
                    } else if (isProfileRoot(displayName)) {
                        if ("WhatsApp Business".equals(displayName)) {
                            workspace.profile = PROFILE_BUSINESS;
                        }
                        childDepth = 0;
                    }

                    String folderKey = folderKeyForName(displayName);
                    if (folderKey != null) {
                        recordFolder(workspace, folderKey, documentId, displayName, childDepth);
                        // Media folders are indexed, never traversed.
                        continue;
                    }

                    if (childDepth <= MAX_DEPTH) {
                        queue.addLast(new Node(documentId, displayName, childDepth, workspace));
                    }
                }
            } catch (SecurityException e) {
                Log.w(TAG, "Permission denied while scanning the media tree");
                return invalid(rootDocumentId, REASON_EMPTY_TREE);
            } catch (Exception e) {
                Log.w(TAG, "Error while scanning the media tree");
            } finally {
                if (cursor != null) {
                    cursor.close();
                }
            }
            if (budgetExhausted) {
                break;
            }
        }

        Workspace selected = selectWorkspace(main, accounts);
        if (selected == null || selected.folders.isEmpty()) {
            return invalid(rootDocumentId, budgetExhausted
                    ? REASON_BUDGET_EXHAUSTED
                    : REASON_NO_KNOWN_FOLDERS);
        }
        if (!hasSupportedFolder(selected.folders)) {
            return invalid(rootDocumentId, REASON_NO_KNOWN_FOLDERS);
        }
        if (selected.minKnownDepth > 2) {
            return invalid(rootDocumentId, REASON_FOLDERS_TOO_DEEP);
        }

        String profile = selected.profile;
        return new DiscoveryResult(VERSION, System.currentTimeMillis(), profile,
                rootDocumentId, selected.accountId,
                selected.folders, true, null, null);
    }

    @Nullable
    private static Workspace selectWorkspace(@NonNull Workspace main,
                                             @NonNull Map<String, Workspace> accounts) {
        if (hasSupportedFolder(main.folders)) {
            return main;
        }
        for (Workspace workspace : accounts.values()) {
            if (hasSupportedFolder(workspace.folders)) {
                return workspace;
            }
        }
        if (!main.folders.isEmpty()) {
            return main;
        }
        for (Workspace workspace : accounts.values()) {
            if (!workspace.folders.isEmpty()) {
                return workspace;
            }
        }
        return null;
    }

    private static boolean hasSupportedFolder(@NonNull Map<String, FolderRef> folders) {
        return folders.containsKey(KEY_IMAGE)
                || folders.containsKey(KEY_DOCUMENT)
                || folders.containsKey(KEY_AUDIO)
                || folders.containsKey(KEY_VOICE_NOTES);
    }

    private static void recordFolder(@NonNull Workspace workspace, @NonNull String key,
                                     @NonNull String documentId, @NonNull String displayName,
                                     int depth) {
        FolderRef candidate = new FolderRef(documentId, displayName);
        FolderRef existing = workspace.folders.get(key);
        if (existing == null || prefersCandidate(workspace.profile, displayName, existing.displayName)) {
            workspace.folders.put(key, candidate);
        }
        workspace.minKnownDepth = Math.min(workspace.minKnownDepth, depth);
        if (PROFILE_BUSINESS.equals(profileForFolderName(displayName))) {
            workspace.profile = PROFILE_BUSINESS;
        }
    }

    private static boolean prefersCandidate(@NonNull String workspaceProfile,
                                            @NonNull String candidateName,
                                            @NonNull String existingName) {
        String candidateProfile = profileForFolderName(candidateName);
        String existingProfile = profileForFolderName(existingName);
        return candidateProfile.equals(workspaceProfile) && !existingProfile.equals(workspaceProfile);
    }

    private static boolean isProfileRoot(@Nullable String name) {
        return "WhatsApp".equals(name) || "WhatsApp Business".equals(name);
    }

    private static boolean isAccountsContainer(@Nullable String name) {
        return "accounts".equals(name);
    }

    /**
     * Maps an exact WhatsApp folder name to an index key, or {@code null} when unknown.
     */
    @VisibleForTesting
    @Nullable
    static String folderKeyForName(@Nullable String name) {
        if (name == null) {
            return null;
        }
        switch (name) {
            case "WhatsApp Images":
            case "WhatsApp Business Images":
                return KEY_IMAGE;
            case "WhatsApp Documents":
            case "WhatsApp Business Documents":
                return KEY_DOCUMENT;
            case "WhatsApp Audio":
            case "WhatsApp Business Audio":
                return KEY_AUDIO;
            case "WhatsApp Voice Notes":
            case "WhatsApp Business Voice Notes":
                return KEY_VOICE_NOTES;
            case "WhatsApp Video":
            case "WhatsApp Business Video":
                return KEY_VIDEO;
            case "WhatsApp Stickers":
            case "WhatsApp Business Stickers":
                return KEY_STICKER;
            default:
                return null;
        }
    }

    @VisibleForTesting
    @NonNull
    static String profileForFolderName(@Nullable String name) {
        return name != null && name.startsWith("WhatsApp Business")
                ? PROFILE_BUSINESS
                : PROFILE_STANDARD;
    }

    @VisibleForTesting
    static boolean hasSupportedFolderAtValidDepth(@NonNull Map<String, FolderRef> folders,
                                                  int minKnownDepth) {
        return hasSupportedFolder(folders) && minKnownDepth <= 2;
    }

    @NonNull
    private static DiscoveryResult invalid(@Nullable String rootDocumentId, @NonNull String reason) {
        return new DiscoveryResult(VERSION, System.currentTimeMillis(), PROFILE_STANDARD,
                rootDocumentId, null, Collections.emptyMap(), false, reason,
                suggestionFor(reason));
    }

    @Nullable
    @VisibleForTesting
    static String suggestionFor(@Nullable String reason) {
        if (reason == null) {
            return null;
        }
        switch (reason) {
            case REASON_SELECTED_MEDIA_SUBFOLDER:
            case REASON_NO_KNOWN_FOLDERS:
            case REASON_FOLDERS_TOO_DEEP:
            case REASON_BUDGET_EXHAUSTED:
                return SUGGESTION_CHOOSE_WHATSAPP_ROOT;
            default:
                return null;
        }
    }

    @Nullable
    private static String getString(@NonNull Cursor cursor, @NonNull String column) {
        int index = cursor.getColumnIndex(column);
        if (index < 0 || cursor.isNull(index)) {
            return null;
        }
        return cursor.getString(index);
    }

    private static boolean isCancelled(@Nullable CancellationSignal signal) {
        return signal != null && signal.isCanceled();
    }

    private static final class Budget {
        private final long deadline;
        private int nodes;

        Budget(long deadlineUptimeMs) {
            long bounded = SystemClock.elapsedRealtime() + MAX_TIME_MS;
            this.deadline = deadlineUptimeMs > 0L ? Math.min(deadlineUptimeMs, bounded) : bounded;
        }

        boolean exhausted() {
            return nodes >= MAX_NODES || SystemClock.elapsedRealtime() > deadline;
        }

        boolean consumeNode() {
            if (exhausted()) {
                return false;
            }
            nodes++;
            return true;
        }
    }

    private static final class Node {
        final String documentId;
        final String displayName;
        final int depth;
        final Workspace workspace;

        Node(@NonNull String documentId, @Nullable String displayName, int depth,
             @NonNull Workspace workspace) {
            this.documentId = documentId;
            this.displayName = displayName;
            this.depth = depth;
            this.workspace = workspace;
        }
    }

    private static final class Workspace {
        @Nullable
        final String accountId;
        final Map<String, FolderRef> folders = new LinkedHashMap<>();
        int minKnownDepth = Integer.MAX_VALUE;
        String profile = PROFILE_STANDARD;

        Workspace(@Nullable String accountId) {
            this.accountId = accountId;
        }
    }

    /**
     * A durable document id plus the display name of a media folder.
     */
    public static final class FolderRef {
        public final String documentId;
        public final String displayName;

        public FolderRef(@NonNull String documentId, @NonNull String displayName) {
            this.documentId = documentId;
            this.displayName = displayName;
        }

        @NonNull
        JSONObject toJson() throws JSONException {
            JSONObject json = new JSONObject();
            json.put("documentId", documentId);
            json.put("displayName", displayName);
            return json;
        }

        @NonNull
        static FolderRef fromJson(@NonNull JSONObject json) throws JSONException {
            return new FolderRef(json.getString("documentId"), json.getString("displayName"));
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof FolderRef)) {
                return false;
            }
            FolderRef ref = (FolderRef) other;
            return documentId.equals(ref.documentId) && displayName.equals(ref.displayName);
        }

        @Override
        public int hashCode() {
            return 31 * documentId.hashCode() + displayName.hashCode();
        }
    }

    /**
     * Serializable discovery index. {@code reason} and {@code suggestion} are stable codes,
     * not user-facing text.
     */
    public static final class DiscoveryResult {
        public final int version;
        public final long timestamp;
        public final String profile;
        @Nullable
        public final String rootDocumentId;
        @Nullable
        public final String accountsDir;
        private final Map<String, FolderRef> folders;
        public final boolean valid;
        @Nullable
        public final String reason;
        @Nullable
        public final String suggestion;

        public DiscoveryResult(int version, long timestamp, @NonNull String profile,
                               @Nullable String rootDocumentId, @Nullable String accountsDir,
                               @NonNull Map<String, FolderRef> folders, boolean valid,
                               @Nullable String reason, @Nullable String suggestion) {
            this.version = version;
            this.timestamp = timestamp;
            this.profile = profile;
            this.rootDocumentId = rootDocumentId;
            this.accountsDir = accountsDir;
            this.folders = Collections.unmodifiableMap(new LinkedHashMap<>(folders));
            this.valid = valid;
            this.reason = reason;
            this.suggestion = suggestion;
        }

        @Nullable
        public FolderRef folderFor(@NonNull AttachmentPolicy.Kind kind) {
            switch (kind) {
                case IMAGE:
                    return folders.get(KEY_IMAGE);
                case DOCUMENT:
                    return folders.get(KEY_DOCUMENT);
                case AUDIO:
                    FolderRef audio = folders.get(KEY_AUDIO);
                    return audio != null ? audio : folders.get(KEY_VOICE_NOTES);
                case VIDEO:
                    return folders.get(KEY_VIDEO);
                case OTHER:
                default:
                    return null;
            }
        }

        @Nullable
        public FolderRef folderFor(@NonNull String key) {
            return folders.get(key);
        }

        @NonNull
        public Map<String, FolderRef> getFolders() {
            return folders;
        }

        /**
         * Number of distinct media kinds (image, document, audio) present in the index.
         */
        public int availableKindCount() {
            int count = 0;
            if (folders.containsKey(KEY_IMAGE)) {
                count++;
            }
            if (folders.containsKey(KEY_DOCUMENT)) {
                count++;
            }
            if (folders.containsKey(KEY_AUDIO) || folders.containsKey(KEY_VOICE_NOTES)) {
                count++;
            }
            return count;
        }

        @NonNull
        public List<String> availableKindKeys() {
            List<String> keys = new ArrayList<>();
            if (folders.containsKey(KEY_IMAGE)) {
                keys.add(KEY_IMAGE);
            }
            if (folders.containsKey(KEY_DOCUMENT)) {
                keys.add(KEY_DOCUMENT);
            }
            if (folders.containsKey(KEY_AUDIO)) {
                keys.add(KEY_AUDIO);
            }
            if (folders.containsKey(KEY_VOICE_NOTES)) {
                keys.add(KEY_VOICE_NOTES);
            }
            return keys;
        }

        @NonNull
        public JSONObject toJson() {
            JSONObject json = new JSONObject();
            try {
                json.put("version", version);
                json.put("timestamp", timestamp);
                json.put("profile", profile);
                json.put("rootDocumentId", rootDocumentId != null ? rootDocumentId : JSONObject.NULL);
                json.put("accountsDir", accountsDir != null ? accountsDir : JSONObject.NULL);
                json.put("valid", valid);
                json.put("reason", reason != null ? reason : JSONObject.NULL);
                json.put("suggestion", suggestion != null ? suggestion : JSONObject.NULL);

                JSONObject foldersJson = new JSONObject();
                for (Map.Entry<String, FolderRef> entry : folders.entrySet()) {
                    foldersJson.put(entry.getKey(), entry.getValue().toJson());
                }
                json.put("folders", foldersJson);
            } catch (JSONException e) {
                // All keys are non-null literals except the nullable ones guarded above.
                throw new IllegalStateException(e);
            }
            return json;
        }

        @NonNull
        public static DiscoveryResult fromJson(@NonNull String raw) throws JSONException {
            JSONObject json = new JSONObject(raw);
            int version = json.optInt("version", 0);
            long timestamp = json.optLong("timestamp", 0L);
            String profile = json.optString("profile", PROFILE_STANDARD);
            String rootDocumentId = nullableString(json, "rootDocumentId");
            String accountsDir = nullableString(json, "accountsDir");
            boolean valid = json.optBoolean("valid", false);
            String reason = nullableString(json, "reason");
            String suggestion = nullableString(json, "suggestion");

            Map<String, FolderRef> folders = new LinkedHashMap<>();
            JSONObject foldersJson = json.optJSONObject("folders");
            if (foldersJson != null) {
                Iterator<String> keys = foldersJson.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    JSONObject folderJson = foldersJson.optJSONObject(key);
                    if (folderJson != null) {
                        folders.put(key, FolderRef.fromJson(folderJson));
                    }
                }
            }

            return new DiscoveryResult(version, timestamp, profile, rootDocumentId, accountsDir,
                    folders, valid, reason, suggestion);
        }

        @Nullable
        private static String nullableString(@NonNull JSONObject json, @NonNull String key) {
            if (json.isNull(key)) {
                return null;
            }
            String value = json.optString(key, null);
            return value != null && !value.isEmpty() ? value : null;
        }
    }
}
