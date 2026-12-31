package ua.obs.checkout.infrastructure.keys;

import java.util.Arrays;
import java.util.Base64;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Separate keys for page links and for cards. */
@ConfigurationProperties("checkout.keys")
record Keys(String link, String card, String previousCard) {
    Keys {
        var links = bytes(link);
        var current = bytes(card);
        var prior = previousCard == null || previousCard.isBlank() ? null : bytes(previousCard);
        if (Arrays.equals(links, current) || Arrays.equals(links, prior) || Arrays.equals(current, prior))
            throw new IllegalArgumentException("checkout.keys must differ");
    }
    byte[] linkKey() { return bytes(link); }
    byte[] cardKey() { return bytes(card); }
    /** Only while saved cards are moved to a new key; null otherwise. */
    byte[] previousCardKey() { return previousCard == null || previousCard.isBlank() ? null : bytes(previousCard); }
    private static byte[] bytes(String encoded) {
        try { var key = Base64.getDecoder().decode(encoded); if (key.length == 32) return key; } catch (IllegalArgumentException | NullPointerException malformed) { /* reported below */ }
        throw new IllegalArgumentException("Every key in checkout.keys must be 32 bytes in Base64");
    }
    @Override public String toString() { return "Keys"; }
}
