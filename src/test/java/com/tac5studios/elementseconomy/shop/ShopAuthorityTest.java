package com.tac5studios.elementseconomy.shop;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ShopAuthorityTest {
    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final Shop shop = new Shop("test", owner, "Alex", ShopType.BUY, "Shop", null);

    @Test void containerBindingSurvivesStorageWithoutAdoptingLegacyShops() {
        var original = new Shop("id", owner, "Alex", ShopType.BUY, "Shop", net.minecraft.world.level.Level.OVERWORLD);
        original.positions.add(BlockPos.ZERO);
        var legacy = original.toJson();
        assertFalse(legacy.has("bound_container"));
        assertFalse(Shop.fromJson(original.id, legacy).boundContainer);
        original.boundContainer = true;
        assertTrue(Shop.fromJson(original.id, original.toJson()).boundContainer);
    }

    @Test void vaultCannotAdoptAnotherControllersInventory() {
        var link = new StockVaults.Link(owner, "original");
        assertTrue(link.accepts(net.minecraft.nbt.StringTag.valueOf("original")));
        assertFalse(link.accepts(net.minecraft.nbt.StringTag.valueOf("replacement")));
        assertFalse(link.accepts(null));
        assertFalse(new StockVaults.Link(owner, "").accepts(net.minecraft.nbt.StringTag.valueOf("")));
        assertTrue(new StockVaults.Link(owner, null).accepts(null));
    }

    @Test void conversionAddsAnIndependentStaffRequirement() {
        assertTrue(shop.controlledBy(owner, false, false));
        assertFalse(shop.controlledBy(other, false, true));
        shop.admin = true;
        assertFalse(shop.controlledBy(owner, false, false));
        assertFalse(shop.controlledBy(other, true, false));
        assertFalse(shop.controlledBy(other, false, true));
        assertTrue(shop.controlledBy(other, true, true));
        assertTrue(shop.controlledBy(owner, false, true));
        shop.admin = false;
        assertTrue(shop.controlledBy(owner, false, false));
    }

    @Test void renameKeepsVaultButOwnerChangeInvalidatesItEvenWhenUnloaded() {
        shop.vault = BlockPos.ZERO;
        shop.reassign(owner, "Alex II");
        assertTrue(shop.linkedTo(owner));
        shop.reassign(other, "Pat");
        assertNull(shop.vault);
        assertFalse(shop.controlledBy(owner, false, false));
        assertTrue(shop.controlledBy(other, false, false));
        shop.vault = BlockPos.ZERO; // A stale link in an older save
        assertFalse(shop.linkedTo(owner));
        assertFalse(shop.linkedTo(null));
        assertTrue(shop.linkedTo(other));
        shop.admin = true;
        assertFalse(shop.linkedTo(other));
    }
}
