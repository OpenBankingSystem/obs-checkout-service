package ua.obs.checkout.domain;

import java.util.UUID;

public record Session(UUID id, Order order, State state, long version) {
    public enum State { OPEN, PAID, REVERSED }
    private static final String PREFIX = "CK-";
    /** Permanent name of the payment for obs-acquiring-service and the card host. */
    public String processingPaymentId() { return PREFIX + id; }
    /** Null for a payment that was not made here, such as one at a terminal. */
    public static UUID idOf(String processingPaymentId) {
        if (processingPaymentId == null || !processingPaymentId.startsWith(PREFIX)) return null;
        try { return UUID.fromString(processingPaymentId.substring(PREFIX.length())); } catch (IllegalArgumentException other) { return null; }
    }
    public Session next(State state) { return new Session(id, order, state, version + 1); }
}
