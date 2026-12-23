package com.tac5studios.elementseconomy.shop;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;

/** Price and quantity math for full and partially filled shop trades. */
public final class ShopSaleMath {

    private ShopSaleMath() {}

    /**
     * Cost of {@code quantity} items at a bundle price for {@code per} items, rounded HALF_UP to
     * the currency's smallest unit. A positive bundle price can round to zero for a tiny partial fill.
     */
    public static BigInteger cost(BigInteger bundlePrice, int per, int quantity) {
        if (quantity <= 0 || bundlePrice == null || bundlePrice.signum() <= 0) return BigInteger.ZERO;
        int bundle = Math.max(1, per);
        return new BigDecimal(bundlePrice)
                .multiply(BigDecimal.valueOf(quantity))
                .divide(BigDecimal.valueOf(bundle), 0, RoundingMode.HALF_UP)
                .toBigIntegerExact();
    }

    /** Whole items an amount of money covers at this bundle price, capped at {@code cap}. */
    public static int affordableItems(BigInteger available, BigInteger bundlePrice, int per, int cap) {
        if (cap <= 0) return 0;
        if (bundlePrice == null || bundlePrice.signum() <= 0) return cap;
        int bundle = Math.max(1, per);
        BigInteger n = available.max(BigInteger.ZERO)
                .multiply(BigInteger.valueOf(bundle))
                .divide(bundlePrice);
        return n.min(BigInteger.valueOf(cap)).intValue();
    }
}
