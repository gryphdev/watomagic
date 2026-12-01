package com.parishod.watomagic.replyproviders.model;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Collections;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class NotificationDataTest {

    @Test
    public void groupFlag_isCarriedFromService() {
        NotificationData group = new NotificationData(
                null, null, "hola", "fallback", Collections.emptyList(), false, true);
        assertTrue(group.isGroup());
    }

    @Test
    public void legacyConstructor_defaultsToDirectMessage() {
        NotificationData direct = new NotificationData(null, null, "hola", "fallback");
        assertFalse(direct.isGroup());
    }
}
