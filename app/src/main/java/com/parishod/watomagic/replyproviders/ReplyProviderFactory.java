package com.parishod.watomagic.replyproviders;

import androidx.annotation.NonNull;

import com.parishod.watomagic.model.preferences.PreferencesManager;

/**
 * Central place to decide which reply strategy should be used.
 */
public final class ReplyProviderFactory {

    private ReplyProviderFactory() {
        // no-op
    }

    @NonNull
    public static ReplyProvider getProvider(@NonNull PreferencesManager preferencesManager) {
        // Prioridad: BotJS > OpenAI > Static
        if (preferencesManager.isBotJsEnabled()) {
            return new BotJsReplyProvider();
        }
        if (preferencesManager.isByokRepliesEnabled()) {
            String apiKey = preferencesManager.getOpenAIApiKey();
            boolean hasKey = apiKey != null && !apiKey.trim().isEmpty()
                    && !"PENDING_CONFIGURATION".equals(apiKey);
            if (hasKey) {
                return new OpenAIReplyProvider(preferencesManager);
            }
        }
        return new StaticReplyProvider();
    }
}
