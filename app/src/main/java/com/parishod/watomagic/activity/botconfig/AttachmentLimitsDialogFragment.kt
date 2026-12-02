package com.parishod.watomagic.activity.botconfig

import android.app.Dialog
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.parishod.watomagic.R
import com.parishod.watomagic.botjs.AttachmentPolicy
import com.parishod.watomagic.model.preferences.PreferencesManager

/**
 * Attachment limits dialog that survives configuration changes and validates every field
 * against its real range.
 *
 * <p>Invalid values are reported with {@link TextInputLayout#setError(int)} and the dialog
 * stays open; nothing is persisted and no "saved" message is shown until all four values are
 * valid. Out-of-range values are never silently clamped.</p>
 */
class AttachmentLimitsDialogFragment : DialogFragment() {

    private lateinit var imageLayout: TextInputLayout
    private lateinit var documentLayout: TextInputLayout
    private lateinit var audioLayout: TextInputLayout
    private lateinit var base64Layout: TextInputLayout
    private lateinit var imageInput: TextInputEditText
    private lateinit var documentInput: TextInputEditText
    private lateinit var audioInput: TextInputEditText
    private lateinit var base64Input: TextInputEditText

    private val minMegabytes: Int
        get() = AttachmentPolicy.toMegabytes(AttachmentPolicy.MIN_ENABLED_BYTES)
    private val imageMaxMegabytes: Int
        get() = AttachmentPolicy.toMegabytes(AttachmentPolicy.IMAGE_MAX_BYTES)
    private val documentMaxMegabytes: Int
        get() = AttachmentPolicy.toMegabytes(AttachmentPolicy.DOCUMENT_MAX_BYTES)
    private val audioMaxMegabytes: Int
        get() = AttachmentPolicy.toMegabytes(AttachmentPolicy.AUDIO_MAX_BYTES)
    private val base64MinMegabytes: Int
        get() = AttachmentPolicy.toMegabytes(AttachmentPolicy.BASE64_MIN_BYTES)
    private val base64MaxMegabytes: Int
        get() = AttachmentPolicy.toMegabytes(AttachmentPolicy.BASE64_MAX_BYTES)

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val prefs = PreferencesManager.getPreferencesInstance(requireContext())
        val view = layoutInflater.inflate(R.layout.dialog_attachment_limits, null)

        imageLayout = view.findViewById(R.id.attachmentImageLimitLayout)
        documentLayout = view.findViewById(R.id.attachmentDocumentLimitLayout)
        audioLayout = view.findViewById(R.id.attachmentAudioLimitLayout)
        base64Layout = view.findViewById(R.id.attachmentBase64LimitLayout)
        imageInput = view.findViewById(R.id.attachmentImageLimitInput)
        documentInput = view.findViewById(R.id.attachmentDocumentLimitInput)
        audioInput = view.findViewById(R.id.attachmentAudioLimitInput)
        base64Input = view.findViewById(R.id.attachmentBase64LimitInput)

        imageInput.setText(
            savedInstanceState?.getString(KEY_IMAGE)
                ?: currentMegabytes(prefs.botJsImageLimitBytes, AttachmentPolicy.Kind.IMAGE).toString()
        )
        documentInput.setText(
            savedInstanceState?.getString(KEY_DOCUMENT)
                ?: currentMegabytes(prefs.botJsDocumentLimitBytes, AttachmentPolicy.Kind.DOCUMENT).toString()
        )
        audioInput.setText(
            savedInstanceState?.getString(KEY_AUDIO)
                ?: currentMegabytes(prefs.botJsAudioLimitBytes, AttachmentPolicy.Kind.AUDIO).toString()
        )
        base64Input.setText(
            savedInstanceState?.getString(KEY_BASE64)
                ?: currentBase64Megabytes(prefs.botJsBase64LimitBytes).toString()
        )

        clearErrorOnEdit(imageInput, imageLayout)
        clearErrorOnEdit(documentInput, documentLayout)
        clearErrorOnEdit(audioInput, audioLayout)
        clearErrorOnEdit(base64Input, base64Layout)

        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.attachment_limits_title)
            .setView(view)
            .setPositiveButton(R.string.attachment_limits_save, null)
            .setNegativeButton(R.string.attachment_limits_cancel, null)
            .create()

        // The default positive button always dismisses, even with invalid input. Override it
        // so the dialog only closes after every field validated.
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (saveLimits()) {
                    dialog.dismiss()
                }
            }
        }
        return dialog
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::imageInput.isInitialized) {
            outState.putString(KEY_IMAGE, imageInput.text?.toString())
            outState.putString(KEY_DOCUMENT, documentInput.text?.toString())
            outState.putString(KEY_AUDIO, audioInput.text?.toString())
            outState.putString(KEY_BASE64, base64Input.text?.toString())
        }
    }

    /**
     * Validates all four fields. When any value is invalid, every invalid field is marked
     * with its range and nothing is persisted.
     *
     * @return true when all values were valid and were saved.
     */
    private fun saveLimits(): Boolean {
        val image = validate(imageInput, imageLayout, minMegabytes, imageMaxMegabytes)
        val document = validate(documentInput, documentLayout, minMegabytes, documentMaxMegabytes)
        val audio = validate(audioInput, audioLayout, minMegabytes, audioMaxMegabytes)
        val base64 = validate(base64Input, base64Layout, base64MinMegabytes, base64MaxMegabytes)

        if (image == null || document == null || audio == null || base64 == null) {
            return false
        }

        val prefs = PreferencesManager.getPreferencesInstance(requireContext())
        prefs.setBotJsImageLimitBytes(megabytesToBytes(image))
        prefs.setBotJsDocumentLimitBytes(megabytesToBytes(document))
        prefs.setBotJsAudioLimitBytes(megabytesToBytes(audio))
        prefs.setBotJsBase64LimitBytes(megabytesToBytes(base64))
        AttachmentPolicy.applyAttachmentLimits(requireContext())

        parentFragmentManager.setFragmentResult(RESULT_KEY, Bundle())
        return true
    }

    private fun validate(
        input: TextInputEditText,
        layout: TextInputLayout,
        minMegabytes: Int,
        maxMegabytes: Int
    ): Int? {
        val megabytes = AttachmentLimitsValidator.parseMegabytes(
            input.text?.toString(),
            minMegabytes,
            maxMegabytes
        )
        layout.error = if (megabytes == null) {
            getString(R.string.attachment_limits_error_range, minMegabytes, maxMegabytes)
        } else {
            null
        }
        return megabytes
    }

    private fun clearErrorOnEdit(input: TextInputEditText, layout: TextInputLayout) {
        input.doAfterTextChanged { layout.error = null }
    }

    private fun currentMegabytes(configuredBytes: Long, kind: AttachmentPolicy.Kind): Int {
        return if (configuredBytes >= 0L) {
            AttachmentPolicy.toMegabytes(configuredBytes)
        } else {
            AttachmentPolicy.toMegabytes(AttachmentPolicy.getMaxBytes(kind))
        }
    }

    private fun currentBase64Megabytes(configuredBytes: Long): Int {
        return if (configuredBytes >= 0L) {
            AttachmentPolicy.toMegabytes(configuredBytes)
        } else {
            AttachmentPolicy.toMegabytes(AttachmentPolicy.getMaxBase64Bytes())
        }
    }

    private fun megabytesToBytes(megabytes: Int): Long {
        return megabytes.toLong() * AttachmentPolicy.MB
    }

    companion object {
        const val TAG = "AttachmentLimitsDialog"
        const val RESULT_KEY = "attachment_limits_result"

        private const val KEY_IMAGE = "image"
        private const val KEY_DOCUMENT = "document"
        private const val KEY_AUDIO = "audio"
        private const val KEY_BASE64 = "base64"
    }
}
