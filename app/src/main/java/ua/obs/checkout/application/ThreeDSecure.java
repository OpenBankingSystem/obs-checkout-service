package ua.obs.checkout.application;

import java.util.Optional;
import java.util.UUID;
import ua.obs.checkout.domain.*;

/** The bank's certified 3-D Secure server. */
public interface ThreeDSecure {
    enum Completion { COMPLETED, NOT_COMPLETED, UNAVAILABLE }
    /** method is null when the issuer does not want to look at the browser; transactionId may be null then. */
    record Prepared(String transactionId, Attempt.Method method) { }
    Prepared prepare(UUID attemptId, Funding card, String notificationUrl);
    /** authentication is null for a card that does not support 3-D Secure; challenge is set for status C only. */
    record Started(String transactionId, Authentication authentication, Attempt.Challenge challenge) { }
    Started authenticate(UUID attemptId, Funding card, Order order, Browser browser, String notificationUrl, String transactionId, Completion method);
    /** Empty until the buyer has finished the challenge. */
    Optional<Authentication> result(String transactionId);
}
