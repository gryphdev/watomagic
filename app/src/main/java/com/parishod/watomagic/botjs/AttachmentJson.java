package com.parishod.watomagic.botjs;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.parishod.watomagic.replyproviders.model.AttachmentInfo;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Serializador único de adjuntos expuesto a los bots, usado tanto por
 * {@code notification.attachments} como por {@code Android.listAttachments()} y
 * {@code Android.getAttachmentInfo()}.
 *
 * <p>Campos: {@code id, filename, extension, kind, mimeType, size, hasFile, source,
 * hasThumbnail}. {@code thumbnailBase64} sólo se agrega cuando existe. Los campos de
 * texto nulos se serializan como {@link JSONObject#NULL}.</p>
 */
final class AttachmentJson {
    private AttachmentJson() {
    }

    @NonNull
    static JSONObject toJson(@NonNull AttachmentInfo attachment) throws JSONException {
        JSONObject json = new JSONObject();
        putNullable(json, "id", attachment.getId());
        putNullable(json, "filename", attachment.getFilename());
        putNullable(json, "extension", attachment.getExtension());
        putNullable(json, "kind", attachment.getKind());
        putNullable(json, "mimeType", attachment.getMimeType());
        json.put("size", attachment.getSize());
        json.put("hasFile", attachment.hasFile());
        putNullable(json, "source", attachment.getSource());
        String thumbnail = attachment.getThumbnailBase64();
        json.put("hasThumbnail", thumbnail != null);
        if (thumbnail != null) {
            json.put("thumbnailBase64", thumbnail);
        }
        return json;
    }

    private static void putNullable(@NonNull JSONObject json, @NonNull String key,
                                    @Nullable String value) throws JSONException {
        json.put(key, value != null ? value : JSONObject.NULL);
    }
}
