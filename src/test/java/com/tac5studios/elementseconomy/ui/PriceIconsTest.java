package com.tac5studios.elementseconomy.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PriceIconsTest {
    @Test
    void centerSinglePricesWithoutReorderingCoinsOrOverwritingControls() {
        assertEquals(4, PriceIcons.column(0, 1));
        assertEquals(3, PriceIcons.column(1, 1));
        assertEquals(3, PriceIcons.column(0, 2));
        assertEquals(4, PriceIcons.column(1, 2));
    }
}
