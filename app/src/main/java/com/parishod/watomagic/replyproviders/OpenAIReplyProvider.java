package com.parishod.watomagic.replyproviders;

import static com.parishod.watomagic.model.utils.Constants.DEFAULT_LLM_MODEL;
import static com.parishod.watomagic.model.utils.Constants.DEFAULT_LLM_PROMPT;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.parishod.watomagic.model.preferences.PreferencesManager;
import com.parishod.watomagic.model.utils.Constants;
import com.parishod.watomagic.network.OpenAIService;
import com.parishod.watomagic.network.RetrofitInstance;
import com.parishod.watomagic.network.model.openai.Message;
import com.parishod.watomagic.network.model.openai.OpenAIErrorResponse;
import com.parishod.watomagic.network.model.openai.OpenAIRequest;
import com.parishod.watomagic.network.model.openai.OpenAIResponse;
import com.parishod.watomagic.replyproviders.model.NotificationData;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Provider that delegates reply generation to the LLM API selected by the user.
 *
 * <p>Supports OpenAI-compatible APIs (OpenAI, Grok, DeepSeek, Mistral, Custom) as well as
 * Claude and Gemini, which need their own request/response shapes. The provider is picked by
 * the value saved in {@link PreferencesManager#getOpenApiSource()}, and the base URL comes from
 * {@code Constants.PROVIDER_URLS} (custom URLs are read from preferences).</p>
 */
public class OpenAIReplyProvider implements ReplyProvider {

    private static final String TAG = "OpenAIReplyProvider";
    private static final String DEFAULT_BASE_URL = "https://api.openai.com/";
    private static final String PROVIDER_CLAUDE = "Claude";
    private static final String PROVIDER_GEMINI = "Gemini";
    private static final String PROVIDER_CUSTOM = Constants.CUSTOM_AI_PROVIDER_NAME;
    private static final String LEGACY_PROVIDER_CUSTOM = "Custom";

    private final PreferencesManager preferencesManager;

    public OpenAIReplyProvider(@NonNull PreferencesManager preferencesManager) {
        this.preferencesManager = preferencesManager;
    }

    @Override
    public void generateReply(@NonNull Context context,
                              @NonNull NotificationData notificationData,
                              @NonNull ReplyCallback callback) {
        final String incomingMessage = notificationData.getIncomingMessage();

        if (!isEligibleForOpenAI(incomingMessage)) {
            callback.onFailure("AI conditions not met");
            return;
        }

        final String provider = resolveProvider();
        final String apiKey = preferencesManager.getOpenAIApiKey();
        final String model = resolveModel();
        final String systemPrompt = resolveSystemPrompt();
        final String baseUrl = resolveBaseUrl(provider);

        OpenAIService service =
                RetrofitInstance.getOpenAIRetrofitInstance(baseUrl).create(OpenAIService.class);

        if (PROVIDER_CLAUDE.equals(provider)) {
            fetchClaudeReply(service, baseUrl, apiKey, model, systemPrompt, incomingMessage, callback);
        } else if (PROVIDER_GEMINI.equals(provider)) {
            fetchGeminiReply(service, baseUrl, apiKey, model, systemPrompt, incomingMessage, callback);
        } else {
            // OpenAI, Grok, DeepSeek, Mistral, Custom
            fetchOpenAiCompatibleReply(service, apiKey, model, systemPrompt, incomingMessage, callback);
        }
    }

    private String resolveProvider() {
        String provider = preferencesManager.getOpenApiSource();
        if (TextUtils.isEmpty(provider)) {
            return "OpenAI";
        }
        // Legacy values saved by older builds are lowercase ("openai"/"custom").
        for (String known : Constants.INSTANCE.getPROVIDER_URLS().keySet()) {
            if (known.equalsIgnoreCase(provider)) {
                return known;
            }
        }
        if (PROVIDER_CUSTOM.equalsIgnoreCase(provider) || LEGACY_PROVIDER_CUSTOM.equalsIgnoreCase(provider)) {
            return PROVIDER_CUSTOM;
        }
        return provider;
    }

    private String resolveSystemPrompt() {
        String customPrompt = preferencesManager.getOpenAICustomPrompt();
        if (TextUtils.isEmpty(customPrompt)) {
            return DEFAULT_LLM_PROMPT;
        }
        return customPrompt;
    }

    private String resolveBaseUrl(String provider) {
        String baseUrl = Constants.INSTANCE.getPROVIDER_URLS().get(provider);
        if (PROVIDER_CUSTOM.equals(provider)) {
            baseUrl = preferencesManager.getCustomOpenAIApiUrl();
        }
        if (TextUtils.isEmpty(baseUrl)) {
            baseUrl = DEFAULT_BASE_URL;
        }
        if (!baseUrl.endsWith("/")) {
            baseUrl += "/";
        }
        return baseUrl;
    }

    private boolean isEligibleForOpenAI(String incomingMessage) {
        if (!preferencesManager.isByokRepliesEnabled()) {
            Log.d(TAG, "AI replies disabled in settings.");
            return false;
        }
        if (TextUtils.isEmpty(incomingMessage)) {
            Log.d(TAG, "Incoming message empty, skipping AI reply.");
            return false;
        }
        String apiKey = preferencesManager.getOpenAIApiKey();
        if (TextUtils.isEmpty(apiKey) || "PENDING_CONFIGURATION".equals(apiKey)) {
            Log.d(TAG, "AI API key missing.");
            return false;
        }
        return true;
    }

    private String resolveModel() {
        String modelForRequest = preferencesManager.getSelectedOpenAIModel();
        if (TextUtils.isEmpty(modelForRequest)) {
            modelForRequest = DEFAULT_LLM_MODEL;
            Log.w(TAG, "Selected model was empty, defaulting to " + DEFAULT_LLM_MODEL + ".");
        }
        return modelForRequest;
    }

    private void fetchClaudeReply(OpenAIService service,
                                  String baseUrl,
                                  String apiKey,
                                  String model,
                                  String systemPrompt,
                                  String incomingMessage,
                                  ReplyCallback callback) {
        JsonObject requestBody = new JsonObject();
        requestBody.addProperty("model", model);
        requestBody.addProperty("max_tokens", 1024);
        requestBody.addProperty("system", systemPrompt);

        JsonArray messages = new JsonArray();
        JsonObject userMessage = new JsonObject();
        userMessage.addProperty("role", "user");
        userMessage.addProperty("content", incomingMessage);
        messages.add(userMessage);
        requestBody.add("messages", messages);

        Map<String, String> headers = new HashMap<>();
        headers.put("x-api-key", apiKey);
        headers.put("anthropic-version", "2023-06-01");
        headers.put("content-type", "application/json");

        String url = baseUrl + "v1/messages";

        service.getClaudeCompletion(url, headers, requestBody).enqueue(new Callback<JsonObject>() {
            @Override
            public void onResponse(@NonNull Call<JsonObject> call, @NonNull Response<JsonObject> response) {
                if (response.isSuccessful() && response.body() != null) {
                    try {
                        JsonArray content = response.body().getAsJsonArray("content");
                        if (content != null && content.size() > 0) {
                            String reply = content.get(0).getAsJsonObject().get("text").getAsString();
                            callback.onSuccess(reply);
                            return;
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error parsing Claude response", e);
                    }
                }
                Log.e(TAG, "Claude API failed: " + response.code() + " " + response.message());
                callback.onFailure("Claude API failed: " + response.code());
            }

            @Override
            public void onFailure(@NonNull Call<JsonObject> call, @NonNull Throwable t) {
                Log.e(TAG, "Claude API network error", t);
                callback.onFailure("Claude API network error: " + t.getMessage());
            }
        });
    }

    private void fetchGeminiReply(OpenAIService service,
                                  String baseUrl,
                                  String apiKey,
                                  String model,
                                  String systemPrompt,
                                  String incomingMessage,
                                  ReplyCallback callback) {
        JsonObject requestBody = new JsonObject();
        JsonArray contents = new JsonArray();
        JsonObject contentObj = new JsonObject();
        JsonArray parts = new JsonArray();
        JsonObject part = new JsonObject();
        // Combine system prompt and user message for simplicity
        part.addProperty("text", systemPrompt + "\n\nUser: " + incomingMessage);
        parts.add(part);
        contentObj.add("parts", parts);
        contents.add(contentObj);
        requestBody.add("contents", contents);

        String url = baseUrl + "v1beta/models/" + model + ":generateContent";

        service.getGeminiCompletion(url, apiKey, requestBody).enqueue(new Callback<JsonObject>() {
            @Override
            public void onResponse(@NonNull Call<JsonObject> call, @NonNull Response<JsonObject> response) {
                if (response.isSuccessful() && response.body() != null) {
                    try {
                        JsonArray candidates = response.body().getAsJsonArray("candidates");
                        if (candidates != null && candidates.size() > 0) {
                            JsonObject candidate = candidates.get(0).getAsJsonObject();
                            JsonObject content = candidate.getAsJsonObject("content");
                            JsonArray parts = content.getAsJsonArray("parts");
                            if (parts != null && parts.size() > 0) {
                                String reply = parts.get(0).getAsJsonObject().get("text").getAsString();
                                callback.onSuccess(reply);
                                return;
                            }
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error parsing Gemini response", e);
                    }
                }
                Log.e(TAG, "Gemini API failed: " + response.code() + " " + response.message());
                callback.onFailure("Gemini API failed: " + response.code());
            }

            @Override
            public void onFailure(@NonNull Call<JsonObject> call, @NonNull Throwable t) {
                Log.e(TAG, "Gemini API network error", t);
                callback.onFailure("Gemini API network error: " + t.getMessage());
            }
        });
    }

    private void fetchOpenAiCompatibleReply(OpenAIService service,
                                            String apiKey,
                                            String model,
                                            String systemPrompt,
                                            String incomingMessage,
                                            ReplyCallback callback) {
        List<Message> messages = new ArrayList<>();
        messages.add(new Message("system", systemPrompt));
        messages.add(new Message("user", incomingMessage));

        OpenAIRequest request = new OpenAIRequest(model, messages);
        String bearerToken = "Bearer " + apiKey;

        service.getChatCompletion(bearerToken, request).enqueue(new Callback<OpenAIResponse>() {
            @Override
            public void onResponse(@NonNull Call<OpenAIResponse> call,
                                   @NonNull Response<OpenAIResponse> response) {
                if (isValidResponse(response)) {
                    callback.onSuccess(extractMessage(response));
                    return;
                }

                OpenAIErrorResponse parsedError = RetrofitInstance.parseOpenAIError(response);
                boolean shouldRetry = handlePrimaryError(response, parsedError, model);

                if (shouldRetry) {
                    retryWithDefaultModel(service, bearerToken, incomingMessage, callback);
                } else {
                    callback.onFailure("AI primary request failed");
                }
            }

            @Override
            public void onFailure(@NonNull Call<OpenAIResponse> call, @NonNull Throwable t) {
                Log.e(TAG, "AI API call failed", t);
                callback.onFailure("AI API call failed: " + t.getMessage());
            }
        });
    }

    private boolean isValidResponse(Response<OpenAIResponse> response) {
        return response.isSuccessful()
                && response.body() != null
                && response.body().getChoices() != null
                && !response.body().getChoices().isEmpty()
                && response.body().getChoices().get(0).getMessage() != null
                && response.body().getChoices().get(0).getMessage().getContent() != null;
    }

    private String extractMessage(Response<OpenAIResponse> response) {
        return response.body()
                .getChoices()
                .get(0)
                .getMessage()
                .getContent()
                .trim();
    }

    private boolean handlePrimaryError(Response<OpenAIResponse> response,
                                       OpenAIErrorResponse parsedError,
                                       String originalModelId) {
        String openAIErrorMessage = parsedError != null && parsedError.getError() != null
                ? parsedError.getError().getMessage()
                : "No specific OpenAI error message.";
        String detailedApiError = "Original API call failed with model " + originalModelId
                + ". Code: " + response.code()
                + ". Message: " + response.message()
                + ". OpenAI: " + openAIErrorMessage;
        Log.e(TAG, detailedApiError);

        String specificErrorCode = parsedError != null && parsedError.getError() != null
                ? parsedError.getError().getCode()
                : null;
        String specificErrorType = parsedError != null && parsedError.getError() != null
                ? parsedError.getError().getType()
                : null;

        if ("insufficient_quota".equals(specificErrorCode)) {
            String userFacingErrorMessage = "OpenAI: Insufficient quota. Please check your plan and billing details.";
            preferencesManager.saveOpenAILastPersistentError(userFacingErrorMessage, System.currentTimeMillis());
            Log.e(TAG, userFacingErrorMessage + " (Model: " + originalModelId + ")");
            return false;
        } else if (response.code() == 401) {
            String userFacingErrorMessage = "OpenAI: Invalid API Key. Please check your API Key in settings.";
            preferencesManager.saveOpenAILastPersistentError(userFacingErrorMessage, System.currentTimeMillis());
            Log.e(TAG, userFacingErrorMessage);
            return false;
        } else if (response.code() == 400
                || response.code() == 404
                || "model_not_found".equals(specificErrorCode)
                || "invalid_request_error".equals(specificErrorType)) {
            Log.w(TAG, "Suspected invalid model (" + originalModelId + ") or bad request. Attempting retry with default model.");
            return true;
        }

        return false;
    }

    private void retryWithDefaultModel(OpenAIService openAIService,
                                       String bearerToken,
                                       String incomingMessage,
                                       ReplyCallback callback) {
        List<Message> retryMessages = new ArrayList<>();
        retryMessages.add(new Message("system", DEFAULT_LLM_PROMPT));
        retryMessages.add(new Message("user", incomingMessage));

        OpenAIRequest retryRequest = new OpenAIRequest(DEFAULT_LLM_MODEL, retryMessages);

        openAIService.getChatCompletion(bearerToken, retryRequest).enqueue(
                new Callback<OpenAIResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<OpenAIResponse> call,
                                            @NonNull Response<OpenAIResponse> response) {
                        if (isValidResponse(response)) {
                            callback.onSuccess(extractMessage(response));
                            return;
                        }

                        OpenAIErrorResponse parsedRetryError = RetrofitInstance.parseOpenAIError(response);
                        logRetryFailure(response, parsedRetryError);
                        callback.onFailure("AI fallback request failed");
                    }

                    @Override
                    public void onFailure(@NonNull Call<OpenAIResponse> call, @NonNull Throwable t) {
                        Log.e(TAG, "AI fallback API call failed for default model.", t);
                        callback.onFailure("AI fallback API call failed: " + t.getMessage());
                    }
                }
        );
    }

    private void logRetryFailure(Response<OpenAIResponse> response, OpenAIErrorResponse retryError) {
        String retryOpenAIErrorMessage = retryError != null && retryError.getError() != null
                ? retryError.getError().getMessage()
                : "No specific OpenAI error message on retry.";
        String detailedRetryApiError = "AI fallback request (default model) failed. Code: "
                + response.code()
                + ". Message: " + response.message()
                + ". OpenAI: " + retryOpenAIErrorMessage;
        Log.e(TAG, detailedRetryApiError);

        String retrySpecificErrorCode = retryError != null && retryError.getError() != null
                ? retryError.getError().getCode()
                : null;
        if ("insufficient_quota".equals(retrySpecificErrorCode)) {
            String userFacingErrorMessage = "OpenAI: Insufficient quota (even for default model). Please check your plan and billing details.";
            preferencesManager.saveOpenAILastPersistentError(userFacingErrorMessage, System.currentTimeMillis());
            Log.e(TAG, userFacingErrorMessage);
        }
    }
}
