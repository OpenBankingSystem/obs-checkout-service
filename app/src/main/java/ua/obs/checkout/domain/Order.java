package ua.obs.checkout.domain;

import java.time.Instant;
import java.util.Currency;
import java.util.UUID;

/** What the buyer pays for, as obs-acquiring-service sent it. */
public record Order(UUID paymentId, String processingMerchantId, String merchantName, String mcc, String merchantUrl, String orderId, long amountMinor, String currency, String description, String returnUrl, Instant expiresAt,
        String customerId, Kind kind) {
    /** ONCE: an ordinary payment. RECURRING: the buyer also allows later charges. MERCHANT: such a charge, without the buyer. */
    public enum Kind { ONCE, RECURRING, MERCHANT }
    public Order {
        if (paymentId == null || !Texts.token(processingMerchantId, 64) || !Texts.line(merchantName, 255) || mcc == null || !mcc.matches("[0-9]{4}") || !Texts.https(merchantUrl, 1000) || !Texts.line(orderId, 128) || amountMinor < 1
                || !known(currency) || !Texts.line(description, 1000) || !Texts.https(returnUrl, 1000) || expiresAt == null || kind == null || customerId != null && !Texts.token(customerId, 64) || kind != Kind.ONCE && customerId == null) throw CheckoutProblem.invalid("INVALID_CHECKOUT");
        // Match PostgreSQL timestamptz precision when comparing an idempotent retry with the stored order.
        expiresAt = expiresAt.plusNanos(500).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    }
    private static boolean known(String code) {
        try { return code != null && Currency.getInstance(code).getDefaultFractionDigits() >= 0; } catch (IllegalArgumentException unknown) { return false; }
    }
}
