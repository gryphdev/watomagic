package com.parishod.watomagic.service;

import android.service.notification.StatusBarNotification;

import com.parishod.watomagic.botjs.MediaPlaceholderDetector;
import com.parishod.watomagic.model.preferences.PreferencesManager;
import com.parishod.watomagic.model.utils.ContactsHelper;
import com.parishod.watomagic.model.utils.DbUtils;
import com.parishod.watomagic.model.utils.NotificationUtils;

import static java.lang.Math.max;

/**
 * Encapsulates the decision logic for whether to auto-reply to a notification.
 * Extracted from NotificationService to enable unit testing without requiring
 * a NotificationListenerService instance.
 */
public class NotificationReplyDecider {

    // Sin piso artificial: los mensajes seguidos de un mismo contacto deben pasar;
    // el respeto al cooldown configurado por el usuario queda en getAutoReplyDelay().
    // Los reposts idénticos ya se filtran en NotificationDeduplicator.
    private static final int MIN_DELAY_BETWEEN_REPLIES_MS = 0;

    private final PreferencesManager preferencesManager;
    private final DbUtils dbUtils;
    private final ContactsHelper contactsHelper;

    public NotificationReplyDecider(PreferencesManager preferencesManager,
                                    DbUtils dbUtils,
                                    ContactsHelper contactsHelper) {
        this.preferencesManager = preferencesManager;
        this.dbUtils = dbUtils;
        this.contactsHelper = contactsHelper;
    }

    /**
     * Checks all preconditions for replying: service enabled, supported app,
     * fresh notification, group rules, and cooldown.
     */
    public boolean canReply(StatusBarNotification sbn) {
        return isServiceEnabled() &&
                isSupportedPackage(sbn) &&
                NotificationUtils.isNewNotification(sbn) &&
                isGroupMessageAndReplyAllowed(sbn) &&
                canSendReplyNow(sbn);
    }

    /**
     * Checks contact-based reply filters (whitelist/blacklist).
     * Returns true if we should reply to this sender.
     */
    public boolean shouldReply(StatusBarNotification sbn) {
        boolean isGroup = sbn.getNotification().extras.getBoolean("android.isGroupConversation");

        if (preferencesManager.isContactReplyEnabled() && !isGroup) {
            String senderName = sbn.getNotification().extras.getString("android.title");

            boolean isNameSelected =
                    (contactsHelper.hasContactPermission()
                            && preferencesManager.getReplyToNames().contains(senderName)) ||
                            preferencesManager.getCustomReplyNames().contains(senderName);

            if ((isNameSelected && preferencesManager.isContactReplyBlacklistMode()) ||
                    (!isNameSelected && !preferencesManager.isContactReplyBlacklistMode())) {
                return false;
            }
        }

        return true;
    }

    boolean isServiceEnabled() {
        return preferencesManager.isServiceEnabled();
    }

    boolean isSupportedPackage(StatusBarNotification sbn) {
        return preferencesManager.getEnabledApps().contains(sbn.getPackageName());
    }

    boolean canSendReplyNow(StatusBarNotification sbn) {
        String title = NotificationUtils.getTitle(sbn);
        String selfDisplayName = sbn.getNotification().extras.getString("android.selfDisplayName");
        if (title != null && title.equalsIgnoreCase(selfDisplayName)) {
            return false;
        }
        long timeDelay = preferencesManager.getAutoReplyDelay();
        return (System.currentTimeMillis() - dbUtils.getLastRepliedTime(sbn.getPackageName(), title)
                >= max(timeDelay, MIN_DELAY_BETWEEN_REPLIES_MS));
    }

    boolean isGroupMessageAndReplyAllowed(StatusBarNotification sbn) {
        if (sbn.getNotification().extras.getBoolean("android.isGroupConversation", false)) {
            // Los grupos siempre pasan el filtro: el toggle de respuestas a grupos se
            // aplica después en NotificationService.decideReplyAction, para que el
            // provider (bot.js) pueda observar el grupo con ignored_reason=group.
            return true;
        }
        String rawTitle = NotificationUtils.getTitleRaw(sbn);
        String rawText = NotificationUtils.getNotificationBody(sbn);
        // Detect possible group media message by checking for colon and a media placeholder
        // (image, document, audio or video).
        boolean isPossiblyAnImageGrpMsg = ((rawTitle != null) && (": ".contains(rawTitle) || "@ ".contains(rawTitle)))
                && MediaPlaceholderDetector.detectMediaKind(sbn.getPackageName(), rawText) != null;
        return !isPossiblyAnImageGrpMsg;
    }
}
