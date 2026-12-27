package ua.obs.checkout.domain;

import java.time.Instant;
import java.util.UUID;

/** One try to charge a card. save: the buyer lets the shop keep it. savedCardId: it was kept before. */
public record Attempt(UUID id, UUID sessionId, State state, String maskedNumber, String scheme, byte[] sealed, Method method, Challenge challenge, Secure secure, String authorizationCode, String rrn, String declineCode, Instant createdAt, Instant dueAt, boolean save, UUID savedCardId) {
    public enum State {
        AUTHENTICATING, METHOD, CHALLENGE, AUTHORIZING, APPROVED, DECLINED, ABANDONED;
        public boolean active() { return this == AUTHENTICATING || this == METHOD || this == CHALLENGE || this == AUTHORIZING; }
    }
    /** The hidden page of the issuer that looks at the browser before the authentication. */
    public record Method(String transactionId, String url, String data) { }
    public record Challenge(String transactionId, String acsUrl, String creq) { }
    /** The part of the 3-D Secure result that may be kept. */
    public record Secure(String version, String status, String eci) {
        public static Secure of(Authentication value) { return value == null ? null : new Secure(value.version(), value.status(), value.eci()); }
    }
    public static Attempt start(UUID sessionId, Funding card, boolean save, UUID savedCardId, Instant now, Instant due) {
        return new Attempt(null, sessionId, State.AUTHENTICATING, card.masked(), card.scheme(), null, null, null, null, null, null, null, now, due, save, savedCardId);
    }
    /** Without the buyer there is nobody to authenticate. */
    public static Attempt unattended(UUID sessionId, SavedCard card, Instant now, Instant due) {
        return new Attempt(null, sessionId, State.AUTHORIZING, card.maskedNumber(), card.scheme(), null, null, null, null, null, null, null, now, due, false, card.id());
    }
    public Attempt prepared(Method method, byte[] sealed, Instant due) { return new Attempt(id, sessionId, State.METHOD, maskedNumber, scheme, sealed, method, null, null, null, null, null, createdAt, due, save, savedCardId); }
    public Attempt authenticating(Instant due) { return new Attempt(id, sessionId, State.AUTHENTICATING, maskedNumber, scheme, null, null, null, null, null, null, null, createdAt, due, save, savedCardId); }
    public Attempt challenged(Challenge challenge, byte[] sealed, Instant due) { return new Attempt(id, sessionId, State.CHALLENGE, maskedNumber, scheme, sealed, null, challenge, secure, null, null, null, createdAt, due, save, savedCardId); }
    /** Every next state forgets the sealed card. */
    public Attempt authorizing(Secure secure, Instant due) { return new Attempt(id, sessionId, State.AUTHORIZING, maskedNumber, scheme, null, null, null, secure, null, null, null, createdAt, due, save, savedCardId); }
    public Attempt approved(String code, String rrn) { return new Attempt(id, sessionId, State.APPROVED, maskedNumber, scheme, null, null, null, secure, code, rrn, null, createdAt, dueAt, save, savedCardId); }
    public Attempt declined(Secure secure, String code) { return new Attempt(id, sessionId, State.DECLINED, maskedNumber, scheme, null, null, null, secure, null, null, code, createdAt, dueAt, save, savedCardId); }
    public Attempt abandoned() { return new Attempt(id, sessionId, State.ABANDONED, maskedNumber, scheme, null, null, null, secure, null, null, null, createdAt, dueAt, save, savedCardId); }
    public Attempt later(Instant due) { return new Attempt(id, sessionId, state, maskedNumber, scheme, sealed, method, challenge, secure, authorizationCode, rrn, declineCode, createdAt, due, save, savedCardId); }
}
