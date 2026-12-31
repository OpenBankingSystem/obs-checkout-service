package ua.obs.checkout.domain;

/** A card known only to the bank. authenticated: a wallet has already checked the buyer, so 3-D Secure is not needed. */
public record BankToken(String value, String masked, String scheme, boolean authenticated) implements Funding {
    public BankToken {
        if (!Texts.savedToken(value) || masked == null || !masked.matches("[0-9]{6}\\*{2,9}[0-9]{4}") || !Texts.code(scheme)) throw CheckoutProblem.unavailable("INVALID_CARD_HOST_RESPONSE");
    }
    @Override public String toString() { return "BankToken[" + masked + "]"; }
}
