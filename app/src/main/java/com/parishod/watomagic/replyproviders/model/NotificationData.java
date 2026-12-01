package com.parishod.watomagic.replyproviders.model;

import android.service.notification.StatusBarNotification;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.parishod.watomagic.NotificationWear;

import java.util.Collections;
import java.util.List;

/**
 * Lightweight data holder that encapsulates the minimal information required by reply providers
 * without coupling them directly to {@link com.parishod.watomagic.service.NotificationService}.
 */
public class NotificationData {
    private final StatusBarNotification statusBarNotification;
    private final NotificationWear notificationWear;
    @Nullable
    private final String incomingMessage;
    private final String fallbackReply;
    @NonNull
    private final List<AttachmentInfo> attachments;
    private final boolean mediaPlaceholder;
    private final boolean group;

    public NotificationData(StatusBarNotification statusBarNotification,
                            NotificationWear notificationWear,
                            @Nullable String incomingMessage,
                            String fallbackReply) {
        this(statusBarNotification, notificationWear, incomingMessage, fallbackReply,
             Collections.emptyList(), false);
    }

    public NotificationData(StatusBarNotification statusBarNotification,
                            NotificationWear notificationWear,
                            @Nullable String incomingMessage,
                            String fallbackReply,
                            @NonNull List<AttachmentInfo> attachments) {
        this(statusBarNotification, notificationWear, incomingMessage, fallbackReply,
             attachments, false);
    }

    public NotificationData(StatusBarNotification statusBarNotification,
                            NotificationWear notificationWear,
                            @Nullable String incomingMessage,
                            String fallbackReply,
                            @NonNull List<AttachmentInfo> attachments,
                            boolean mediaPlaceholder) {
        this(statusBarNotification, notificationWear, incomingMessage, fallbackReply,
             attachments, mediaPlaceholder, false);
    }

    public NotificationData(StatusBarNotification statusBarNotification,
                            NotificationWear notificationWear,
                            @Nullable String incomingMessage,
                            String fallbackReply,
                            @NonNull List<AttachmentInfo> attachments,
                            boolean mediaPlaceholder,
                            boolean isGroup) {
        this.statusBarNotification = statusBarNotification;
        this.notificationWear = notificationWear;
        this.incomingMessage = incomingMessage;
        this.fallbackReply = fallbackReply;
        this.attachments = attachments != null ? attachments : Collections.emptyList();
        this.mediaPlaceholder = mediaPlaceholder;
        this.group = isGroup;
    }

    public StatusBarNotification getStatusBarNotification() {
        return statusBarNotification;
    }

    public NotificationWear getNotificationWear() {
        return notificationWear;
    }

    @Nullable
    public String getIncomingMessage() {
        return incomingMessage;
    }

    public String getFallbackReply() {
        return fallbackReply;
    }

    @NonNull
    public List<AttachmentInfo> getAttachments() {
        return attachments;
    }

    public boolean isMediaPlaceholder() {
        return mediaPlaceholder;
    }

    public boolean isGroup() {
        return group;
    }
}
