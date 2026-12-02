package com.parishod.watomagic.activity.botconfig;

import androidx.annotation.Nullable;

/**
 * Pure validation for the attachment limits dialog. No Android dependencies, so it can be
 * unit tested directly.
 *
 * <p>A value is valid only when it parses as an integer and falls inside the closed range
 * {@code [minMegabytes, maxMegabytes]}. Out-of-range values are rejected instead of being
 * silently clamped, so the dialog can show an error and stay open.</p>
 */
public final class AttachmentLimitsValidator {

    private AttachmentLimitsValidator() {
    }

    /**
     * @return the parsed value in megabytes, or {@code null} when the text is empty,
     * not a number or outside the given range.
     */
    @Nullable
    public static Integer parseMegabytes(@Nullable String text, int minMegabytes, int maxMegabytes) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        int value;
        try {
            value = Integer.parseInt(trimmed);
        } catch (NumberFormatException e) {
            return null;
        }
        if (value < minMegabytes || value > maxMegabytes) {
            return null;
        }
        return value;
    }
}
