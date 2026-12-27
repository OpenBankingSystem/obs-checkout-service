package ua.obs.checkout.application;

import java.util.Optional;
import java.util.UUID;
import ua.obs.checkout.domain.Funding;

/** Half of the key stays in the buyer's browser, so neither a copy of the database nor the service alone opens the card. */
public interface CardSeal {
    record Sealed(byte[] content, String browserSecret) { }
    Sealed seal(UUID attemptId, Funding card);
    /** Empty for a wrong browser. */
    Optional<Funding> open(UUID attemptId, byte[] content, String browserSecret);
    /** A saved token must open without the buyer, so only the service key protects it. */
    byte[] sealToken(UUID cardId, String token);
    /** Opens tokens of the current and of the previous key. */
    String openToken(UUID cardId, byte[] content);
    /** Name of the key that seals now. */
    String keyId();
}
