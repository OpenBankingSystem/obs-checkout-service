package ua.obs.checkout.application;

import java.util.Optional;
import java.util.UUID;
import ua.obs.checkout.domain.*;

/** The bank's card host. A lost answer is PENDING, never an error: the money may have been taken. */
public interface CardHost {
    enum Wallet { APPLE_PAY, GOOGLE_PAY }
    /** consentAttemptId is set for a charge without the buyer. */
    Charge authorize(Attempt attempt, Session session, Funding card, Authentication authentication, UUID consentAttemptId);
    /** Empty when the bank does not accept the token. */
    Optional<BankToken> open(Wallet wallet, String walletToken, Order order);
    /** False when it has to be repeated. */
    boolean forget(String token);
    Charge find(UUID attemptId);
    /** The refund goes through byte for byte, because it is signed. */
    byte[] refund(byte[] request);
    /** What became of a refund whose answer was lost. */
    byte[] findRefund(byte[] request);
}
