package com.parishod.watomagic.activity.botconfig;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/**
 * Pruebas del helper de validación de límites: rango real por campo y rechazo de
 * valores inválidos en lugar de recorte silencioso.
 */
public class AttachmentLimitsValidatorTest {

    private static final int ONE_MB = 1;
    private static final int FIVE_MB = 5;
    private static final int TWENTY_MB = 20;

    @Test
    public void acceptsValuesInsideRange() {
        assertEquals(Integer.valueOf(ONE_MB),
                AttachmentLimitsValidator.parseMegabytes("1", ONE_MB, FIVE_MB));
        assertEquals(Integer.valueOf(FIVE_MB),
                AttachmentLimitsValidator.parseMegabytes("5", ONE_MB, FIVE_MB));
        assertEquals(Integer.valueOf(TWENTY_MB),
                AttachmentLimitsValidator.parseMegabytes(" 20 ", ONE_MB, TWENTY_MB));
    }

    @Test
    public void rejectsValuesOutsideRange() {
        assertNull(AttachmentLimitsValidator.parseMegabytes("0", ONE_MB, FIVE_MB));
        assertNull(AttachmentLimitsValidator.parseMegabytes("6", ONE_MB, FIVE_MB));
        assertNull(AttachmentLimitsValidator.parseMegabytes("-3", ONE_MB, FIVE_MB));
        assertNull(AttachmentLimitsValidator.parseMegabytes("21", ONE_MB, TWENTY_MB));
    }

    @Test
    public void rejectsEmptyAndNonNumericInput() {
        assertNull(AttachmentLimitsValidator.parseMegabytes(null, ONE_MB, FIVE_MB));
        assertNull(AttachmentLimitsValidator.parseMegabytes("", ONE_MB, FIVE_MB));
        assertNull(AttachmentLimitsValidator.parseMegabytes("   ", ONE_MB, FIVE_MB));
        assertNull(AttachmentLimitsValidator.parseMegabytes("5 MB", ONE_MB, FIVE_MB));
        assertNull(AttachmentLimitsValidator.parseMegabytes("5.5", ONE_MB, FIVE_MB));
    }

    @Test
    public void rejectsOverflowInsteadOfWrapping() {
        assertNull(AttachmentLimitsValidator.parseMegabytes("99999999999", ONE_MB, TWENTY_MB));
    }
}
