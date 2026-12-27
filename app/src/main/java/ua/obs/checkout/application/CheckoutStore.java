package ua.obs.checkout.application;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ua.obs.checkout.domain.*;

/** Works inside the caller's transaction. */
public interface CheckoutStore {
    /** processingPaymentId and version name the report; repeating it is harmless. */
    record Report(Session session, long version, Session.State state, Attempt attempt, Instant occurredAt, int tries) { }
    /** False when the payment is already known. */
    boolean insert(Order order, String fingerprint, String linkHash);
    Optional<Session> byPayment(UUID paymentId, String fingerprint);
    Optional<Session> byLink(String linkHash);
    Optional<Session> find(UUID id);
    Optional<Session> lock(UUID id);
    void update(Session session);
    Attempt insert(Attempt attempt);
    void update(Attempt attempt);
    Optional<Attempt> attempt(UUID id);
    Optional<Attempt> latest(UUID sessionId);
    int attempts(UUID sessionId);
    int attemptsOf(String clientHash, Instant since);
    /** Counts the try and returns how many there were with it. */
    int walletTry(UUID sessionId);
    /** Active attempts whose time has come. */
    List<Attempt> due(Instant now, int limit);
    List<SavedCard> cards(String processingMerchantId, String customerId);
    Optional<SavedCard> card(String processingMerchantId, String customerId, UUID id);
    void insert(SavedCard card);
    /** The buyer has allowed charges without them. */
    void allow(UUID cardId, UUID attemptId);
    List<SavedCard> cardsOfOtherKeys(String keyId, int limit);
    void reseal(UUID cardId, byte[] token, String keyId);
    boolean delete(String processingMerchantId, String customerId, UUID id);
    /** Deleted here, but maybe not yet in the bank. */
    Optional<SavedCard> nextDeleted();
    void forgotten(UUID cardId);
    /** attempt is null for a reversal; state OPEN means a decline. */
    void report(Session session, Attempt attempt, Instant now);
    Optional<Report> claimReport(Instant now, Instant leaseUntil);
    void delivered(Report report, Instant now);
    void retryReport(Report report, Instant when);
}
