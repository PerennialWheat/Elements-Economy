package com.tac5studios.elementseconomy.shop;

/** BUY = players buy from the shop. SELL = players sell to the shop. BOTH = both sides. */
public enum ShopType {
    BUY, SELL, BOTH;

    public boolean hasBuySide() {
        return this == BUY || this == BOTH;
    }

    public boolean hasSellSide() {
        return this == SELL || this == BOTH;
    }

    public static ShopType of(boolean buy, boolean sell) {
        if (buy && sell) return BOTH;
        return sell ? SELL : BUY;
    }
}
