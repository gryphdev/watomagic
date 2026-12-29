package com.parishod.watomagic.model.preferences;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.util.Log; // Ensure Log is imported

import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKeys;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.parishod.watomagic.R;
import com.parishod.watomagic.model.App;
import com.parishod.watomagic.model.utils.AppUtils;
import com.parishod.watomagic.model.utils.Constants;

import java.lang.reflect.Type;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.io.IOException;
import java.lang.reflect.Type;
import java.security.GeneralSecurityException;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public class PreferencesManager {
    private final String KEY_SERVICE_ENABLED = "pref_service_enabled";
    private final String KEY_GROUP_REPLY_ENABLED = "pref_group_reply_enabled";
    private final String KEY_AUTO_REPLY_THROTTLE_TIME_MS = "pref_auto_reply_throttle_time_ms";
    private final String KEY_SELECTED_APPS_ARR = "pref_selected_apps_arr";
    private final String KEY_IS_APPEND_watomagic_ATTRIBUTION = "pref_is_append_watomagic_attribution";
    private final String KEY_GITHUB_RELEASE_NOTES_ID = "pref_github_release_notes_id";
    private final String KEY_PURGE_MESSAGE_LOGS_LAST_TIME = "pref_purge_message_logs_last_time";
    private final String KEY_PLAY_STORE_RATING_STATUS = "pref_play_store_rating_status";
    private final String KEY_PLAY_STORE_RATING_LAST_TIME = "pref_play_store_rating_last_time";
    private final String KEY_SHOW_FOREGROUND_SERVICE_NOTIFICATION = "pref_show_foreground_service_notification";
    private final String KEY_REPLY_CONTACTS = "pref_reply_contacts";
    private final String KEY_REPLY_CONTACTS_TYPE = "pref_reply_contacts_type";
    private final String KEY_REPLY_CUSTOM_NAMES = "pref_reply_custom_names";
    private final String KEY_SELECTED_CONTACT_NAMES = "pref_selected_contacts_names";
    // Initialized to the same string values as the string resources they reference,
    // so these keys work correctly even if resources fail to load (e.g. in unit tests).
    private String KEY_IS_SHOW_NOTIFICATIONS_ENABLED = "pref_show_notification_replied_msg";
    private String KEY_SELECTED_APP_LANGUAGE = "pref_app_language";
    private final String KEY_OPENAI_API_KEY = "pref_openai_api_key";
    private final String KEY_OPENAI_API_SOURCE = "pref_openai_api_source";
    private final String KEY_OPENAI_CUSTOM_API_URL = "pref_openai_custom_api_url";
    private final String KEY_ENABLE_OPENAI_REPLIES = "pref_enable_openai_replies"; // Deprecated - kept for migration
    private final String KEY_ENABLE_BYOK_REPLIES = "pref_enable_byok_replies";
    private final String KEY_OPENAI_SELECTED_MODEL = "pref_openai_selected_model";
    private final String KEY_OPENAI_LAST_PERSISTENT_ERROR_MESSAGE = "pref_openai_last_persistent_error_message";
    private final String KEY_OPENAI_LAST_PERSISTENT_ERROR_TIMESTAMP = "pref_openai_last_persistent_error_timestamp";
    private final String KEY_OPENAI_CUSTOM_PROMPT = "pref_openai_prompt";
    private final String KEY_FALLBACK_MESSAGE = "pref_fallback_message";
    private final String KEY_IS_LOGGED_IN = "pref_is_logged_in";
    private final String KEY_IS_GUEST_MODE = "pref_is_guest_mode";
    private final String KEY_FIREBASE_TOKEN = "pref_firebase_token";
    private final String KEY_USER_EMAIL = "pref_user_email";
    private final String KEY_BOT_JS_ENABLED = "pref_bot_js_enabled";
    private final String KEY_BOT_JS_URL = "pref_bot_js_url";
    private final String KEY_BOT_JS_AUTO_UPDATE = "pref_bot_js_auto_update";
    private final String KEY_BOT_JS_SCRIPT_PATH = "pref_bot_js_script_path";
    private final String KEY_BOT_JS_DEBUG_MODE = "pref_bot_js_debug_mode";
    private final String KEY_BOT_JS_ATTACHMENT_ACCESS_ENABLED = "pref_bot_js_attachment_access_enabled";
    private final String KEY_BOT_JS_WHATSAPP_MEDIA_TREE_URI = "pref_bot_js_whatsapp_media_tree_uri";
    private final String KEY_BOT_JS_WHATSAPP_INDEX_JSON = "pref_bot_js_whatsapp_index_json";
    private final String KEY_BOT_JS_WHATSAPP_PROFILE = "pref_bot_js_whatsapp_profile";
    private final String KEY_BOT_JS_LIMIT_IMAGE_BYTES = "pref_bot_js_limit_image_bytes";
    private final String KEY_BOT_JS_LIMIT_DOCUMENT_BYTES = "pref_bot_js_limit_document_bytes";
    private final String KEY_BOT_JS_LIMIT_AUDIO_BYTES = "pref_bot_js_limit_audio_bytes";
    private final String KEY_BOT_JS_LIMIT_BASE64_BYTES = "pref_bot_js_limit_base64_bytes";
    private final String KEY_BOT_JS_ENV_VARS = "pref_bot_js_env_vars";

    /**
     * Storage for the SAF tree URI, the discovery index and the detected WhatsApp profile.
     * It lives in its own file so the backup rules can exclude it: the persisted URI grant
     * itself is never backed up, and restoring a stale URI/index would leave the UI
     * reporting a folder that is no longer readable.
     */
    public static final String WHATSAPP_SAF_PREFS_NAME = "whatsapp_saf_prefs";

    /**
     * Sentinel returned by the limit getters when the user never configured a value,
     * so {@code AttachmentPolicy} can keep its own defaults instead of persisting them.
     */
    public static final long LIMIT_NOT_CONFIGURED = -1L;
    private static PreferencesManager _instance;
    private final SharedPreferences _sharedPrefs;
    private final SharedPreferences _whatsAppSafPrefs;
    private SharedPreferences _encryptedSharedPrefs;
    private final Context thisAppContext;

    private PreferencesManager(Context context) {
        thisAppContext = context;
        _sharedPrefs = PreferenceManager.getDefaultSharedPreferences(context);
        _whatsAppSafPrefs = context.getSharedPreferences(WHATSAPP_SAF_PREFS_NAME, Context.MODE_PRIVATE);
        try {
            String masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC);

            // Corrected order: fileName, masterKeyAlias, context, scheme, scheme
            _encryptedSharedPrefs = EncryptedSharedPreferences.create(
                "watomagic_secure_prefs", // File name (String)
                masterKeyAlias,           // Master Key Alias (String)
                context,                  // Context
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            );
        } catch (GeneralSecurityException | IOException e) {
            Log.e("PreferencesManager", "Error initializing EncryptedSharedPreferences", e);
            _encryptedSharedPrefs = null;
        } catch (Error e) {
            // Catches LinkageError/NoClassDefFoundError which can occur in test environments
            // when the Android Keystore hardware abstraction is not available.
            Log.e("PreferencesManager", "Error initializing EncryptedSharedPreferences (hardware unavailable)", e);
            _encryptedSharedPrefs = null;
        }
        init();
    }

    public static PreferencesManager getPreferencesInstance(Context context) {
        if (_instance == null) {
            _instance = new PreferencesManager(context.getApplicationContext());
        }
        return _instance;
    }

    @androidx.annotation.VisibleForTesting
    public static void resetInstance() {
        _instance = null;
    }

    /**
     * Execute this code when the singleton is first created.
     * when the instance is first created goes here. For example, set specific keys based on new install
     * or app upgrade, etc.
     */
    private void init() {
        // Resolve preference key strings from resources (matches the android:key values in XML).
        // Fields are pre-initialised with the same literal values so they work if resources
        // are unavailable (e.g. in unit-test environments).
        try {
            KEY_SELECTED_APP_LANGUAGE = thisAppContext.getString(R.string.key_pref_app_language);
            KEY_IS_SHOW_NOTIFICATIONS_ENABLED = thisAppContext.getString(R.string.pref_show_notification_replied_msg);
        } catch (android.content.res.Resources.NotFoundException e) {
            Log.w("PreferencesManager", "String resources not available, using default key values", e);
        }

        // For new installs, enable all the supported apps
        boolean newInstall = !_sharedPrefs.contains(KEY_SERVICE_ENABLED)
                && !_sharedPrefs.contains(KEY_SELECTED_APPS_ARR);
        if (newInstall) {
            // Enable all supported apps installed in this profile for new install
            setInstalledAppsAsEnabled(Constants.SUPPORTED_APPS);

            // Set notifications ON for new installs
            setShowNotificationPref(true);
        }

        if (!isFirstInstall(thisAppContext)) {
            //If it's first install, language preference is not set, so we don't have to worry
            //Otherwise, check if language settings contains r, migrate to new language settings key
            updateLegacyLanguageKey();
        }
    }

    public boolean isServiceEnabled() {
        return _sharedPrefs.getBoolean(KEY_SERVICE_ENABLED, false);
    }

    public void setServicePref(boolean enabled) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putBoolean(KEY_SERVICE_ENABLED, enabled);
        editor.apply();
    }

    public boolean isGroupReplyEnabled() {
        return _sharedPrefs.getBoolean(KEY_GROUP_REPLY_ENABLED, false);
    }

    public void setGroupReplyPref(boolean enabled) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putBoolean(KEY_GROUP_REPLY_ENABLED, enabled);
        editor.apply();
    }

    public long getAutoReplyDelay() {
        return _sharedPrefs.getLong(KEY_AUTO_REPLY_THROTTLE_TIME_MS, 0);
    }

    public void setAutoReplyDelay(long delay) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putLong(KEY_AUTO_REPLY_THROTTLE_TIME_MS, delay);
        editor.apply();
    }

    public Set<String> getEnabledApps() {
        String enabledAppsJsonStr = _sharedPrefs.getString(KEY_SELECTED_APPS_ARR, null);

        // Users upgrading from v1.7 and before
        // For upgrading users, preserve functionality by enabling only WhatsApp
        //   (remove this when time most users would have updated. May be in 3 weeks after deploying this?)
        if (enabledAppsJsonStr == null || enabledAppsJsonStr.equals("[]")) {
            enabledAppsJsonStr = setInstalledAppsAsEnabled(Collections.singleton(new App("WhatsApp", "com.whatsapp", false)));
        }

        Type type = new TypeToken<Set<String>>() {
        }.getType();
        return new Gson().fromJson(enabledAppsJsonStr, type);
    }

    public boolean isAppEnabled(App thisApp) {
        return getEnabledApps().contains(thisApp.getPackageName());
    }

    public boolean isAppEnabled(String packageName) {
        return getEnabledApps().contains(packageName);
    }

    private String serializeAndSetEnabledPackageList(Collection<String> packageList) {
        String jsonStr = new Gson().toJson(packageList);
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putString(KEY_SELECTED_APPS_ARR, jsonStr);
        editor.apply();
        return jsonStr;
    }

    public String setAppsAsEnabled(Collection<App> apps) {
        Set<String> packageNames = new HashSet<>();
        for (App app : apps) {
            packageNames.add(app.getPackageName());
        }
        return serializeAndSetEnabledPackageList(packageNames);
    }

    /**
     * Saves only supported apps that are installed in the current profile.
     * Used for new-install defaults and legacy fallback so packages that only exist
     * in another profile (e.g. an Insular work profile) are not enabled implicitly.
     */
    private String setInstalledAppsAsEnabled(Collection<App> apps) {
        AppUtils appUtils = AppUtils.getInstance(thisAppContext);
        Set<String> packageNames = new HashSet<>();
        for (App app : apps) {
            if (appUtils.isPackageInstalled(app.getPackageName())) {
                packageNames.add(app.getPackageName());
            }
        }
        return serializeAndSetEnabledPackageList(packageNames);
    }

    public String saveEnabledApps(App app, boolean isSelected) {
        Set<String> enabledPackages = getEnabledApps();
        if (!isSelected) {
            //remove the given platform
            enabledPackages.remove(app.getPackageName());
        } else {
            //add the given platform
            enabledPackages.add(app.getPackageName());
        }
        return serializeAndSetEnabledPackageList(enabledPackages);
    }

    public String saveEnabledApps(String packageName, boolean isSelected) {
        Set<String> enabledPackages = getEnabledApps();
        if (!isSelected) {
            //remove the given platform
            enabledPackages.remove(packageName);
        } else {
            //add the given platform
            enabledPackages.add(packageName);
        }
        return serializeAndSetEnabledPackageList(enabledPackages);
    }

    public void setAppendwatomagicAttribution(boolean enabled) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putBoolean(KEY_IS_APPEND_watomagic_ATTRIBUTION, enabled);
        editor.apply();
    }

    public boolean isAppendwatomagicAttributionEnabled() {
        return _sharedPrefs.getBoolean(KEY_IS_APPEND_watomagic_ATTRIBUTION, false);
    }

    /**
     * Check if it is first install on this device.
     * ref: https://stackoverflow.com/a/34194960
     *
     * @param context context value
     * @return true if first install or else false if it is installed from an update
     */
    public static boolean isFirstInstall(Context context) {
        try {
            long firstInstallTime = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).firstInstallTime;
            long lastUpdateTime = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).lastUpdateTime;
            return firstInstallTime == lastUpdateTime;
        } catch (PackageManager.NameNotFoundException e) {
            e.printStackTrace();
            return true;
        }
    }

    public String getSelectedLanguageStr(String defaultLangStr) {
        return _sharedPrefs.getString(KEY_SELECTED_APP_LANGUAGE, defaultLangStr);
    }

    public void setLanguageStr(String languageStr) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putString(KEY_SELECTED_APP_LANGUAGE, languageStr);
        editor.apply();
    }

    public Locale getSelectedLocale() {
        String thisLangStr = getSelectedLanguageStr(null);
        if (thisLangStr == null || thisLangStr.isEmpty()) {
            return Locale.getDefault();
        }
        String[] languageSplit = thisLangStr.split("-");
        return (languageSplit.length == 2)
                ? new Locale(languageSplit[0], languageSplit[1])
                : new Locale(languageSplit[0]);
    }

    public void updateLegacyLanguageKey() {
        String thisLangStr = getSelectedLanguageStr(null);
        if (thisLangStr == null || thisLangStr.isEmpty()) {
            return;
        }
        String[] languageSplit = thisLangStr.split("-");
        if (languageSplit.length == 2) {
            if (languageSplit[1].length() == 3) {
                String newLangStr = thisLangStr.replace("-r", "-");
                setLanguageStr(newLangStr);
            }
        }
    }

    public boolean isShowNotificationEnabled() {
        return _sharedPrefs.getBoolean(KEY_IS_SHOW_NOTIFICATIONS_ENABLED, false);
    }

    public void setShowNotificationPref(boolean enabled) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putBoolean(KEY_IS_SHOW_NOTIFICATIONS_ENABLED, enabled);
        editor.apply();
    }

    public int getGithubReleaseNotesId() {
        return _sharedPrefs.getInt(KEY_GITHUB_RELEASE_NOTES_ID, 0);
    }

    public void setGithubReleaseNotesId(int id) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putInt(KEY_GITHUB_RELEASE_NOTES_ID, id);
        editor.apply();
    }

    public long getLastPurgedTime() {
        return _sharedPrefs.getLong(KEY_PURGE_MESSAGE_LOGS_LAST_TIME, 0);
    }

    public void setPurgeMessageTime(long purgeMessageTime) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putLong(KEY_PURGE_MESSAGE_LOGS_LAST_TIME, purgeMessageTime);
        editor.apply();
    }

    public String getPlayStoreRatingStatus() {
        return _sharedPrefs.getString(KEY_PLAY_STORE_RATING_STATUS, "");
    }

    public void setPlayStoreRatingStatus(String status) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putString(KEY_PLAY_STORE_RATING_STATUS, status);
        editor.apply();
    }

    public long getPlayStoreRatingLastTime() {
        return _sharedPrefs.getLong(KEY_PLAY_STORE_RATING_LAST_TIME, 0);
    }

    public void setPlayStoreRatingLastTime(long purgeMessageTime) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putLong(KEY_PLAY_STORE_RATING_LAST_TIME, purgeMessageTime);
        editor.apply();
    }

    public void setShowForegroundServiceNotification(boolean enabled) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putBoolean(KEY_SHOW_FOREGROUND_SERVICE_NOTIFICATION, enabled);
        editor.apply();
    }

    public boolean isForegroundServiceNotificationEnabled() {
        return _sharedPrefs.getBoolean(KEY_SHOW_FOREGROUND_SERVICE_NOTIFICATION, false);
    }

    public void setReplyToNames(Set<String> names) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putStringSet(KEY_SELECTED_CONTACT_NAMES, names);
        editor.apply();
    }

    public Set<String> getReplyToNames() {
        return _sharedPrefs.getStringSet(KEY_SELECTED_CONTACT_NAMES, new HashSet<>());
    }

    public Set<String> getCustomReplyNames() {
        return _sharedPrefs.getStringSet(KEY_REPLY_CUSTOM_NAMES, new HashSet<>());
    }

    public void setCustomReplyNames(Set<String> names) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putStringSet(KEY_REPLY_CUSTOM_NAMES, names);
        editor.apply();
    }

    public boolean isContactReplyEnabled() {
        return _sharedPrefs.getBoolean(KEY_REPLY_CONTACTS, false);
    }

    public void setContactReplyEnabled(boolean enabled) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putBoolean(KEY_REPLY_CONTACTS, enabled);
        editor.apply();
    }

    public Boolean isContactReplyBlacklistMode() {
        return _sharedPrefs.getString(KEY_REPLY_CONTACTS_TYPE, "pref_blacklist").equals("pref_blacklist");
    }

    public void setContactReplyBlacklistMode(boolean isBlacklist) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putString(KEY_REPLY_CONTACTS_TYPE, isBlacklist ? "pref_blacklist" : "pref_whitelist");
        editor.apply();
    }

    public void saveOpenAIApiKey(String apiKey) {
        if (_encryptedSharedPrefs == null) {
            Log.e("PreferencesManager", "EncryptedSharedPreferences not initialized. Cannot save API key.");
            return;
        }
        SharedPreferences.Editor editor = _encryptedSharedPrefs.edit();
        editor.putString(KEY_OPENAI_API_KEY, apiKey);
        editor.apply();
    }

    public String getOpenAIApiKey() {
        if (_encryptedSharedPrefs == null) {
            Log.e("PreferencesManager", "EncryptedSharedPreferences not initialized. Cannot get API key.");
            return null;
        }
        return _encryptedSharedPrefs.getString(KEY_OPENAI_API_KEY, null);
    }

    public void saveOpenApiSource(String apiSource) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putString(KEY_OPENAI_API_SOURCE, apiSource);
        editor.apply();
    }

    public String getOpenApiSource() {
        return _sharedPrefs.getString(KEY_OPENAI_API_SOURCE, "openai");
    }

    public void saveCustomOpenAIApiUrl(String apiUrl) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putString(KEY_OPENAI_CUSTOM_API_URL, apiUrl);
        editor.apply();
    }

    public String getCustomOpenAIApiUrl() {
        return _sharedPrefs.getString(KEY_OPENAI_CUSTOM_API_URL, null);
    }

    public void deleteOpenAIApiKey() {
        if (_encryptedSharedPrefs == null) {
            Log.e("PreferencesManager", "EncryptedSharedPreferences not initialized. Cannot delete API key.");
            return;
        }
        SharedPreferences.Editor editor = _encryptedSharedPrefs.edit();
        editor.remove(KEY_OPENAI_API_KEY);
        editor.apply();
    }

    /**
     * @deprecated Use {@link #setEnableByokReplies(boolean)} instead.
     */
    @Deprecated
    public void setEnableOpenAIReplies(boolean enabled) {
        setEnableByokReplies(enabled);
    }

    /**
     * @deprecated Use {@link #isByokRepliesEnabled()} instead.
     */
    @Deprecated
    public boolean isOpenAIRepliesEnabled() {
        return isByokRepliesEnabled();
    }

    public void setEnableByokReplies(boolean enabled) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putBoolean(KEY_ENABLE_BYOK_REPLIES, enabled);
        // Keep the legacy key in sync so downgrades and old tests keep working.
        editor.putBoolean(KEY_ENABLE_OPENAI_REPLIES, enabled);
        editor.apply();
    }

    public boolean isByokRepliesEnabled() {
        if (_sharedPrefs.contains(KEY_ENABLE_BYOK_REPLIES)) {
            return _sharedPrefs.getBoolean(KEY_ENABLE_BYOK_REPLIES, false);
        }
        // Migration: before the split there was a single AI toggle.
        return _sharedPrefs.getBoolean(KEY_ENABLE_OPENAI_REPLIES, false);
    }

    /**
     * Returns true if any AI reply mode is enabled. The fork only ships BYOK.
     */
    public boolean isAnyAiRepliesEnabled() {
        return isByokRepliesEnabled();
    }

    public void setOpenAIRepliesEnabled(boolean enabled) {
        setEnableByokReplies(enabled);
    }

    public void saveSelectedOpenAIModel(String modelId) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putString(KEY_OPENAI_SELECTED_MODEL, modelId);
        editor.apply();
    }

    public String getSelectedOpenAIModel() {
        return _sharedPrefs.getString(KEY_OPENAI_SELECTED_MODEL, null); // Default to null so UI can show "Select Model"
    }

    // Generic getString and saveString for other preferences if needed by GeneralSettingsFragment temporarily
    // It's better to have dedicated methods for each preference.
    public String getString(String key, String defaultValue) {
        return _sharedPrefs.getString(key, defaultValue);
    }

    public void saveString(String key, String value) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putString(key, value);
        editor.apply();
    }

    public void saveOpenAILastPersistentError(String message, long timestamp) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putString(KEY_OPENAI_LAST_PERSISTENT_ERROR_MESSAGE, message);
        editor.putLong(KEY_OPENAI_LAST_PERSISTENT_ERROR_TIMESTAMP, timestamp);
        editor.apply();
    }

    public String getOpenAILastPersistentErrorMessage() {
        return _sharedPrefs.getString(KEY_OPENAI_LAST_PERSISTENT_ERROR_MESSAGE, null);
    }

    public long getOpenAILastPersistentErrorTimestamp() {
        return _sharedPrefs.getLong(KEY_OPENAI_LAST_PERSISTENT_ERROR_TIMESTAMP, 0L);
    }

    public void clearOpenAILastPersistentError() {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.remove(KEY_OPENAI_LAST_PERSISTENT_ERROR_MESSAGE);
        editor.remove(KEY_OPENAI_LAST_PERSISTENT_ERROR_TIMESTAMP);
        editor.apply();
    }

    public String getOpenAICustomPrompt() {
        return _sharedPrefs.getString(KEY_OPENAI_CUSTOM_PROMPT, null);
    }

    public void saveOpenAICustomPrompt(String prompt) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putString(KEY_OPENAI_CUSTOM_PROMPT, prompt);
        editor.apply();
    }


    public String getFallbackMessage() {
        return _sharedPrefs.getString(KEY_FALLBACK_MESSAGE, "");
    }

    public void saveFallbackMessage(String message) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putString(KEY_FALLBACK_MESSAGE, message);
        editor.apply();
    }

    public boolean isLoggedIn() {
        return _sharedPrefs.getBoolean(KEY_IS_LOGGED_IN, false);
    }

    public void setLoggedIn(boolean isLoggedIn) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putBoolean(KEY_IS_LOGGED_IN, isLoggedIn);
        editor.apply();
    }

    public boolean isGuestMode() {
        return _sharedPrefs.getBoolean(KEY_IS_GUEST_MODE, false);
    }

    public void setGuestMode(boolean isGuestMode) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putBoolean(KEY_IS_GUEST_MODE, isGuestMode);
        editor.apply();
    }

    public void setFirebaseToken(String token) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putString(KEY_FIREBASE_TOKEN, token);
        editor.apply();
    }

    public String getFirebaseToken() {
        return _sharedPrefs.getString(KEY_FIREBASE_TOKEN, "");
    }

    public String getUserEmail() {
        return _sharedPrefs.getString(KEY_USER_EMAIL, "");
    }

    public void setUserEmail(String email) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putString(KEY_USER_EMAIL, email);
        editor.apply();
    }

    public boolean shouldShowLogin() {
        return !isLoggedIn() && !isGuestMode();
    }

    // BotJS Preferences
    public void setBotJsEnabled(boolean enabled) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putBoolean(KEY_BOT_JS_ENABLED, enabled);
        editor.apply();
    }

    public boolean isBotJsEnabled() {
        return _sharedPrefs.getBoolean(KEY_BOT_JS_ENABLED, false);
    }

    public void setBotJsUrl(String url) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        if (url == null) {
            editor.remove(KEY_BOT_JS_URL);
        } else {
            editor.putString(KEY_BOT_JS_URL, url);
        }
        editor.apply();
    }

    public String getBotJsUrl() {
        return _sharedPrefs.getString(KEY_BOT_JS_URL, null);
    }

    public void setBotJsAutoUpdate(boolean enabled) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putBoolean(KEY_BOT_JS_AUTO_UPDATE, enabled);
        editor.apply();
    }

    public boolean isBotJsAutoUpdateEnabled() {
        return _sharedPrefs.getBoolean(KEY_BOT_JS_AUTO_UPDATE, true);
    }

    public void setBotJsScriptPath(String path) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        if (path == null) {
            editor.remove(KEY_BOT_JS_SCRIPT_PATH);
        } else {
            editor.putString(KEY_BOT_JS_SCRIPT_PATH, path);
        }
        editor.apply();
    }

    public String getBotJsScriptPath() {
        return _sharedPrefs.getString(KEY_BOT_JS_SCRIPT_PATH, null);
    }

    public void setBotJsDebugMode(boolean enabled) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putBoolean(KEY_BOT_JS_DEBUG_MODE, enabled);
        editor.apply();
    }

    public boolean isBotJsDebugModeEnabled() {
        return _sharedPrefs.getBoolean(KEY_BOT_JS_DEBUG_MODE, false);
    }

    public void setBotJsAttachmentAccessEnabled(boolean enabled) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        editor.putBoolean(KEY_BOT_JS_ATTACHMENT_ACCESS_ENABLED, enabled);
        editor.apply();
    }

    public boolean isBotJsAttachmentAccessEnabled() {
        return _sharedPrefs.getBoolean(KEY_BOT_JS_ATTACHMENT_ACCESS_ENABLED, false);
    }

    @Nullable
    public String getBotJsWhatsAppMediaTreeUri() {
        return _whatsAppSafPrefs.getString(KEY_BOT_JS_WHATSAPP_MEDIA_TREE_URI, null);
    }

    public void setBotJsWhatsAppMediaTreeUri(@Nullable String uri) {
        SharedPreferences.Editor editor = _whatsAppSafPrefs.edit();
        if (uri == null || uri.isEmpty()) {
            editor.remove(KEY_BOT_JS_WHATSAPP_MEDIA_TREE_URI);
        } else {
            editor.putString(KEY_BOT_JS_WHATSAPP_MEDIA_TREE_URI, uri);
        }
        editor.apply();
    }

    public boolean hasBotJsWhatsAppMediaAccess() {
        String treeUriString = getBotJsWhatsAppMediaTreeUri();
        if (treeUriString == null || treeUriString.isEmpty()) {
            return false;
        }
        try {
            android.net.Uri treeUri = android.net.Uri.parse(treeUriString);
            if (!android.provider.DocumentsContract.isTreeUri(treeUri)) {
                return false;
            }
            for (android.content.UriPermission permission
                    : thisAppContext.getContentResolver().getPersistedUriPermissions()) {
                if (permission.isReadPermission() && treeUri.equals(permission.getUri())) {
                    return true;
                }
            }
        } catch (Exception e) {
            return false;
        }
        return false;
    }

    @Nullable
    public String getBotJsWhatsAppIndexJson() {
        return _whatsAppSafPrefs.getString(KEY_BOT_JS_WHATSAPP_INDEX_JSON, null);
    }

    public void setBotJsWhatsAppIndexJson(@Nullable String json) {
        SharedPreferences.Editor editor = _whatsAppSafPrefs.edit();
        if (json == null || json.isEmpty()) {
            editor.remove(KEY_BOT_JS_WHATSAPP_INDEX_JSON);
        } else {
            editor.putString(KEY_BOT_JS_WHATSAPP_INDEX_JSON, json);
        }
        editor.apply();
    }

    @Nullable
    public String getBotJsWhatsAppProfile() {
        return _whatsAppSafPrefs.getString(KEY_BOT_JS_WHATSAPP_PROFILE, null);
    }

    public void setBotJsWhatsAppProfile(@Nullable String profile) {
        SharedPreferences.Editor editor = _whatsAppSafPrefs.edit();
        if (profile == null || profile.isEmpty()) {
            editor.remove(KEY_BOT_JS_WHATSAPP_PROFILE);
        } else {
            editor.putString(KEY_BOT_JS_WHATSAPP_PROFILE, profile);
        }
        editor.apply();
    }

    /**
     * Removes the persisted SAF tree URI, the cached discovery index and the profile.
     * It does not touch the per-type size limits.
     */
    public void clearBotJsWhatsAppMedia() {
        _whatsAppSafPrefs.edit()
                .remove(KEY_BOT_JS_WHATSAPP_MEDIA_TREE_URI)
                .remove(KEY_BOT_JS_WHATSAPP_INDEX_JSON)
                .remove(KEY_BOT_JS_WHATSAPP_PROFILE)
                .apply();
    }

    public long getBotJsImageLimitBytes() {
        return _sharedPrefs.getLong(KEY_BOT_JS_LIMIT_IMAGE_BYTES, LIMIT_NOT_CONFIGURED);
    }

    public void setBotJsImageLimitBytes(long bytes) {
        putLimit(KEY_BOT_JS_LIMIT_IMAGE_BYTES, bytes);
    }

    public long getBotJsDocumentLimitBytes() {
        return _sharedPrefs.getLong(KEY_BOT_JS_LIMIT_DOCUMENT_BYTES, LIMIT_NOT_CONFIGURED);
    }

    public void setBotJsDocumentLimitBytes(long bytes) {
        putLimit(KEY_BOT_JS_LIMIT_DOCUMENT_BYTES, bytes);
    }

    public long getBotJsAudioLimitBytes() {
        return _sharedPrefs.getLong(KEY_BOT_JS_LIMIT_AUDIO_BYTES, LIMIT_NOT_CONFIGURED);
    }

    public void setBotJsAudioLimitBytes(long bytes) {
        putLimit(KEY_BOT_JS_LIMIT_AUDIO_BYTES, bytes);
    }

    public long getBotJsBase64LimitBytes() {
        return _sharedPrefs.getLong(KEY_BOT_JS_LIMIT_BASE64_BYTES, LIMIT_NOT_CONFIGURED);
    }

    public void setBotJsBase64LimitBytes(long bytes) {
        putLimit(KEY_BOT_JS_LIMIT_BASE64_BYTES, bytes);
    }

    private void putLimit(String key, long bytes) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        if (bytes < 0L) {
            editor.remove(key);
        } else {
            editor.putLong(key, bytes);
        }
        editor.apply();
    }

    public void setBotJsEnvVars(String envVars) {
        SharedPreferences.Editor editor = _sharedPrefs.edit();
        if (envVars == null || envVars.isEmpty()) {
            editor.remove(KEY_BOT_JS_ENV_VARS);
        } else {
            editor.putString(KEY_BOT_JS_ENV_VARS, envVars);
        }
        editor.apply();
    }

    public String getBotJsEnvVars() {
        return _sharedPrefs.getString(KEY_BOT_JS_ENV_VARS, "");
    }
}
