package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.FinancialDocumentItem;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * VAT on what the payer approved for a claim item. Waseel sends the benefit without VAT, and a tax the payer
 * computes on every item, even on lines we did not charge VAT on (zero-rated care). The VAT that applies is the
 * claim invoice line's own: its VAT over its insurance share before VAT, so a zero-rated line gets none.
 * Used by the account settlement and the ZATCA invoice so both always agree.
 */
public final class ClaimItemVat {

    private static final int MONEY_SCALE = 2;

    private ClaimItemVat() {
    }

    /** @return VAT on {@code amount} at the line's rate; zero when the line carries no VAT or is missing */
    public static BigDecimal on(BigDecimal amount, FinancialDocumentItem invoiceLine) {
        BigDecimal zero = BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        if (amount == null || invoiceLine == null) {
            return zero;
        }
        BigDecimal lineVat = money(invoiceLine.getTaxAmount());
        BigDecimal shareBeforeVat = money(invoiceLine.getInsuranceShareAmount()).subtract(lineVat);
        if (lineVat.signum() <= 0 || shareBeforeVat.signum() <= 0) {
            return zero;
        }
        return money(amount).multiply(lineVat).divide(shareBeforeVat, MONEY_SCALE, RoundingMode.HALF_UP);
    }

    /** @return the line's VAT rate as a percentage (15 for 15 %); zero when the line carries no VAT or is missing */
    public static BigDecimal ratePercent(FinancialDocumentItem invoiceLine) {
        BigDecimal hundred = BigDecimal.valueOf(100);
        BigDecimal vat = on(hundred, invoiceLine);
        return vat.stripTrailingZeros().scale() < 0 ? vat.setScale(0, RoundingMode.HALF_UP) : vat.stripTrailingZeros();
    }

    private static BigDecimal money(BigDecimal value) {
        return value == null
                ? BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP)
                : value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }
}
