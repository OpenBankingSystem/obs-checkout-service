package ua.obs.checkout.domain;

/** Answer of the card host. */
public record Charge(Outcome outcome, String authorizationCode, String rrn, String declineCode, Kept kept) {
    public enum Outcome { APPROVED, DECLINED, PENDING, NOT_FOUND }
    /** The bank keeps the card under this token. */
    public record Kept(String token, String expiry) { @Override public String toString() { return "Kept"; } }
    public static final Charge PENDING = new Charge(Outcome.PENDING, null, null, null, null);
}
