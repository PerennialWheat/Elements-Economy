package com.tac5studios.elementseconomy.core;

import com.tac5studios.elementsvault.shop.ShopSettings;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ShopPreviewCacheTest {
    @Test void logoutExpiresOnlyThatViewerIncludingAnUnsetPreference() {
        var settings = new ShopSettingsImpl();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        var reads = new AtomicInteger();
        settings.setPreviewPreferenceStore(new ShopSettings.PreviewPreferenceStore() {
            public Boolean get(UUID player) {
                reads.incrementAndGet();
                return first.equals(player) ? null : Boolean.FALSE;
            }

            public void set(UUID player, boolean visible) { fail("Eviction must not persist a change"); }
        });
        try {
            assertTrue(settings.previewEnabled(first, true));
            assertFalse(settings.previewEnabled(second, true));
            ShopSettingsImpl.forgetPreview(first);
            assertFalse(settings.previewEnabled(second, true));
            assertEquals(2, reads.get());
            assertTrue(settings.previewEnabled(first, true));
            assertEquals(3, reads.get());
        } finally {
            settings.setPreviewPreferenceStore(null);
        }
    }
}
