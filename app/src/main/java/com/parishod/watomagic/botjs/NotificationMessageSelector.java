package com.parishod.watomagic.botjs;

import android.app.Notification;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.Person;

import java.util.List;

/**
 * Selecciona el mensaje actual de una notificación con {@link NotificationCompat.MessagingStyle}.
 *
 * <p>Regla: el mensaje con mayor timestamp {@code > 0}; en empate gana la última
 * posición de la lista. Si ningún mensaje tiene timestamp válido, se usa el último
 * mensaje de la lista.</p>
 */
final class NotificationMessageSelector {
    private NotificationMessageSelector() {
    }

    @Nullable
    static NotificationCompat.MessagingStyle extractMessagingStyle(
            @Nullable Notification notification) {
        if (notification == null) {
            return null;
        }
        try {
            return NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification);
        } catch (RuntimeException e) {
            return null;
        }
    }

    static boolean hasMessagingStyleMessages(@Nullable Notification notification) {
        NotificationCompat.MessagingStyle style = extractMessagingStyle(notification);
        if (style == null) {
            return false;
        }
        List<NotificationCompat.MessagingStyle.Message> messages = style.getMessages();
        return messages != null && !messages.isEmpty();
    }

    @Nullable
    static NotificationCompat.MessagingStyle.Message getCurrentMessage(@Nullable Notification notification) {
        return getCurrentMessage(extractMessagingStyle(notification));
    }

    @Nullable
    static NotificationCompat.MessagingStyle.Message getCurrentMessage(
            @Nullable NotificationCompat.MessagingStyle style) {
        if (style == null) {
            return null;
        }
        List<NotificationCompat.MessagingStyle.Message> messages = style.getMessages();
        int index = findCurrentIndex(messages);
        return index >= 0 ? messages.get(index) : null;
    }

    static int findCurrentIndex(@Nullable List<NotificationCompat.MessagingStyle.Message> messages) {
        if (messages == null || messages.isEmpty()) {
            return -1;
        }
        long maxTimestamp = 0L;
        int maxIndex = -1;
        int lastNonNullIndex = -1;
        for (int i = 0; i < messages.size(); i++) {
            NotificationCompat.MessagingStyle.Message message = messages.get(i);
            if (message == null) {
                continue;
            }
            lastNonNullIndex = i;
            long timestamp = message.getTimestamp();
            // El >= hace que, ante el mismo timestamp, gane la última posición.
            if (timestamp > 0L && timestamp >= maxTimestamp) {
                maxTimestamp = timestamp;
                maxIndex = i;
            }
        }
        return maxIndex >= 0 ? maxIndex : lastNonNullIndex;
    }

    /**
     * Timestamp del mensaje actual si es válido ({@code > 0}); si no, el fallback.
     */
    static long getTimestamp(@Nullable Notification notification, long fallbackTimestamp) {
        NotificationCompat.MessagingStyle.Message current = getCurrentMessage(notification);
        if (current != null && current.getTimestamp() > 0L) {
            return current.getTimestamp();
        }
        return fallbackTimestamp;
    }

    @Nullable
    static CharSequence getCurrentText(@Nullable Notification notification) {
        NotificationCompat.MessagingStyle.Message current = getCurrentMessage(notification);
        return current != null ? current.getText() : null;
    }

    static boolean isSameSender(@Nullable NotificationCompat.MessagingStyle.Message first,
                                @Nullable NotificationCompat.MessagingStyle.Message second) {
        return senderKey(first).equals(senderKey(second));
    }

    @NonNull
    private static String senderKey(@Nullable NotificationCompat.MessagingStyle.Message message) {
        if (message == null) {
            return "";
        }
        Person person = message.getPerson();
        if (person != null) {
            String key = person.getKey();
            CharSequence name = person.getName();
            if (key != null || name != null) {
                return "p:" + (key != null ? key : "") + '\u0000'
                        + (name != null ? name.toString() : "");
            }
        }
        CharSequence sender = message.getSender();
        return sender != null ? "s:" + sender : "";
    }
}
