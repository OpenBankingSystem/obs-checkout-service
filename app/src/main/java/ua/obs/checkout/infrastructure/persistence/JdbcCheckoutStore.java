package ua.obs.checkout.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.checkout.application.CheckoutStore;
import ua.obs.checkout.domain.*;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcCheckoutStore implements CheckoutStore {
    private static final String SESSION = """
            SELECT session_id, payment_id, processing_merchant_id, merchant_name, mcc, merchant_url, order_id, amount_minor, currency, description, return_url, expires_at, state, version, customer_id, kind FROM checkout.sessions\s""";
    private static final String ATTEMPT = """
            SELECT attempt_id, session_id, state, masked_number, scheme, transaction_id, acs_url, creq, secure_version, secure_status, secure_eci, authorization_code, rrn, decline_code, created_at, due_at, method_url, method_data, save_card, saved_card_id, client_hash
            FROM checkout.attempts\s""";
    private final JdbcClient sql;
    JdbcCheckoutStore(JdbcClient sql) { this.sql = sql; }

    @Override public boolean insert(Order o, String fingerprint, String linkHash) {
        return sql.sql("""
                INSERT INTO checkout.sessions (payment_id, fingerprint, link_hash, processing_merchant_id, merchant_name, mcc, merchant_url, order_id, amount_minor, currency, description, return_url, expires_at, state, customer_id, kind)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, ?) ON CONFLICT DO NOTHING""").params(Arrays.asList(o.paymentId(), fingerprint, linkHash, o.processingMerchantId(), o.merchantName(), o.mcc(), o.merchantUrl(), o.orderId(),
                o.amountMinor(), o.currency(), o.description(), o.returnUrl(), Timestamp.from(o.expiresAt()), o.customerId(), o.kind().name())).update() == 1;
    }
    @Override public Optional<Session> byPayment(UUID paymentId, String fingerprint) { return session("WHERE payment_id = ? AND fingerprint = ?", paymentId, fingerprint); }
    @Override public Optional<Session> byLink(String linkHash) { return session("WHERE link_hash = ?", linkHash); }
    @Override public Optional<Session> find(UUID id) { return session("WHERE session_id = ?", id); }
    @Override public Optional<Session> lock(UUID id) { return session("WHERE session_id = ? FOR UPDATE", id); }
    private Optional<Session> session(String where, Object... params) { return sql.sql(SESSION + where).params(params).query(JdbcCheckoutStore::session).optional(); }
    @Override public void update(Session session) { sql.sql("UPDATE checkout.sessions SET state = ?, version = ? WHERE session_id = ?").params(session.state().name(), session.version(), session.id()).update(); }

    @Override public Attempt insert(Attempt a) {
        var id = sql.sql("INSERT INTO checkout.attempts (session_id, state, masked_number, scheme, created_at, due_at, save_card, saved_card_id, client_hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING attempt_id")
                .params(Arrays.asList(a.sessionId(), a.state().name(), a.maskedNumber(), a.scheme(), Timestamp.from(a.createdAt()), Timestamp.from(a.dueAt()), a.save(), a.savedCardId(), a.clientHash())).query(UUID.class).single();
        return attempt(id).orElseThrow();
    }
    @Override public void update(Attempt a) {
        var method = a.method() == null ? new Attempt.Method(null, null, null) : a.method();
        var challenge = a.challenge() == null ? new Attempt.Challenge(null, null, null) : a.challenge(); var secure = a.secure() == null ? new Attempt.Secure(null, null, null) : a.secure();
        sql.sql("""
                UPDATE checkout.attempts SET state = ?, transaction_id = ?, acs_url = ?, creq = ?, secure_version = ?, secure_status = ?, secure_eci = ?, authorization_code = ?, rrn = ?, decline_code = ?, due_at = ?, method_url = ?, method_data = ?
                WHERE attempt_id = ?""").params(Arrays.asList(a.state().name(), a.method() == null ? challenge.transactionId() : method.transactionId(), challenge.acsUrl(), challenge.creq(), secure.version(), secure.status(), secure.eci(), a.authorizationCode(), a.rrn(),
                a.declineCode(), Timestamp.from(a.dueAt()), method.url(), method.data(), a.id())).update();
    }
    @Override public Optional<Attempt> attempt(UUID id) { return sql.sql(ATTEMPT + "WHERE attempt_id = ?").param(id).query(JdbcCheckoutStore::attempt).optional(); }
    @Override public Optional<Attempt> latest(UUID sessionId) { return sql.sql(ATTEMPT + "WHERE session_id = ? ORDER BY attempt_id DESC LIMIT 1").param(sessionId).query(JdbcCheckoutStore::attempt).optional(); }
    @Override public int attempts(UUID sessionId) { return sql.sql("SELECT count(*) FROM checkout.attempts WHERE session_id = ?").param(sessionId).query(Integer.class).single(); }
    @Override public int attemptsOf(String clientHash, Instant since) {
        return sql.sql("SELECT count(*) FROM checkout.attempts WHERE client_hash = ? AND created_at > ?").params(clientHash, Timestamp.from(since)).query(Integer.class).single();
    }
    @Override public int walletTry(UUID sessionId) { return sql.sql("UPDATE checkout.sessions SET wallet_tries = wallet_tries + 1 WHERE session_id = ? RETURNING wallet_tries").param(sessionId).query(Integer.class).single(); }
    @Override public List<Attempt> due(Instant now, int limit) {
        return sql.sql(ATTEMPT + "WHERE state IN ('AUTHENTICATING','METHOD','CHALLENGE','AUTHORIZING') AND due_at <= ? ORDER BY due_at LIMIT ?").params(Timestamp.from(now), limit).query(JdbcCheckoutStore::attempt).list();
    }

    private static final String CARD = "SELECT card_id, processing_merchant_id, customer_id, token, token_hash, masked_number, scheme, expiry, consent_attempt_id, created_at, key_id FROM checkout.saved_cards ";
    @Override public List<SavedCard> cards(String merchant, String customer) {
        return sql.sql(CARD + "WHERE processing_merchant_id = ? AND customer_id = ? AND state = 'ACTIVE' ORDER BY created_at DESC, card_id").params(merchant, customer).query(JdbcCheckoutStore::card).list();
    }
    @Override public Optional<SavedCard> card(String merchant, String customer, UUID id) {
        return sql.sql(CARD + "WHERE processing_merchant_id = ? AND customer_id = ? AND card_id = ? AND state = 'ACTIVE' FOR UPDATE").params(merchant, customer, id).query(JdbcCheckoutStore::card).optional();
    }
    @Override public void insert(SavedCard c) {
        sql.sql("INSERT INTO checkout.saved_cards (card_id, processing_merchant_id, customer_id, token, token_hash, masked_number, scheme, expiry, consent_attempt_id, state, created_at, key_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?, ?) ON CONFLICT DO NOTHING")
                .params(Arrays.asList(c.id(), c.processingMerchantId(), c.customerId(), c.sealedToken(), c.tokenHash(), c.maskedNumber(), c.scheme(), c.expiry(), c.consentAttemptId(), Timestamp.from(c.createdAt()), c.keyId())).update();
    }
    @Override public void allow(UUID cardId, UUID attemptId) { sql.sql("UPDATE checkout.saved_cards SET consent_attempt_id = ? WHERE card_id = ? AND state = 'ACTIVE'").params(attemptId, cardId).update(); }
    @Override public List<SavedCard> cardsOfOtherKeys(String keyId, int limit) {
        return sql.sql(CARD + "WHERE state <> 'DELETED' AND key_id IS DISTINCT FROM ? ORDER BY card_id LIMIT ? FOR UPDATE SKIP LOCKED").params(keyId, limit).query(JdbcCheckoutStore::card).list();
    }
    @Override public void reseal(UUID cardId, byte[] token, String keyId) { sql.sql("UPDATE checkout.saved_cards SET token = ?, key_id = ? WHERE card_id = ?").params(token, keyId, cardId).update(); }
    @Override public boolean delete(String merchant, String customer, UUID id) {
        return sql.sql("UPDATE checkout.saved_cards SET state = 'DELETING' WHERE processing_merchant_id = ? AND customer_id = ? AND card_id = ? AND state = 'ACTIVE'").params(merchant, customer, id).update() == 1;
    }
    @Override public Optional<SavedCard> nextDeleted() { return sql.sql(CARD + "WHERE state = 'DELETING' ORDER BY random() LIMIT 1").query(JdbcCheckoutStore::card).optional(); }
    @Override public void forgotten(UUID cardId) {
        sql.sql("""
                UPDATE checkout.saved_cards SET state = 'DELETED', token = NULL, key_id = NULL, token_hash = NULL,
                    customer_id = NULL, masked_number = NULL, scheme = NULL, expiry = NULL, forgotten_at = CURRENT_TIMESTAMP
                WHERE card_id = ? AND state = 'DELETING'""").param(cardId).update();
    }
    private static SavedCard card(ResultSet row, int n) throws SQLException {
        return new SavedCard(row.getObject(1, UUID.class), row.getString(2), row.getString(3), row.getBytes(4), row.getString(5), row.getString(6), row.getString(7), row.getString(8), row.getObject(9, UUID.class), row.getTimestamp(10).toInstant(), row.getString(11));
    }

    @Override public void report(Session session, Attempt attempt, Instant now) {
        sql.sql("INSERT INTO checkout.reports (session_id, version, attempt_id, state, occurred_at, available_at) VALUES (?, ?, ?, ?, ?, ?)").params(session.id(), session.version(), attempt.id(),
                session.state() == Session.State.OPEN ? "DECLINED" : session.state().name(), Timestamp.from(now), Timestamp.from(now)).update();
    }
    @Override public Optional<Report> claimReport(Instant now, Instant leaseUntil) {
        record Claimed(UUID session, long version, UUID attempt, String state, Instant at, int tries) { }
        return sql.sql("""
                UPDATE checkout.reports SET tries = tries + 1, available_at = ? WHERE (session_id, version) = (SELECT session_id, version FROM checkout.reports WHERE delivered_at IS NULL AND available_at <= ?
                    ORDER BY available_at LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING session_id, version, attempt_id, state, occurred_at, tries""").params(Timestamp.from(leaseUntil), Timestamp.from(now))
                .query((row, n) -> new Claimed(row.getObject(1, UUID.class), row.getLong(2), row.getObject(3, UUID.class), row.getString(4), row.getTimestamp(5).toInstant(), row.getInt(6))).optional()
                .map(c -> new Report(find(c.session()).orElseThrow(), c.version(), c.state().equals("DECLINED") ? Session.State.OPEN : Session.State.valueOf(c.state()), attempt(c.attempt()).orElseThrow(), c.at(), c.tries()));
    }
    @Override public void delivered(Report report, Instant now) { sql.sql("UPDATE checkout.reports SET delivered_at = ? WHERE session_id = ? AND version = ?").params(Timestamp.from(now), report.session().id(), report.version()).update(); }
    @Override public void retryReport(Report report, Instant when) {
        sql.sql("UPDATE checkout.reports SET available_at = ? WHERE session_id = ? AND version = ? AND delivered_at IS NULL").params(Timestamp.from(when), report.session().id(), report.version()).update();
    }

    private static Session session(ResultSet row, int n) throws SQLException {
        return new Session(row.getObject(1, UUID.class), new Order(row.getObject(2, UUID.class), row.getString(3), row.getString(4), row.getString(5), row.getString(6), row.getString(7), row.getLong(8), row.getString(9), row.getString(10),
                row.getString(11), row.getTimestamp(12).toInstant(), row.getString(15), Order.Kind.valueOf(row.getString(16))), Session.State.valueOf(row.getString(13)), row.getLong(14));
    }
    private static Attempt attempt(ResultSet row, int n) throws SQLException {
        return new Attempt(row.getObject("attempt_id", UUID.class), row.getObject("session_id", UUID.class), Attempt.State.valueOf(row.getString("state")),
                row.getString("masked_number"), row.getString("scheme"),
                row.getString("method_url") == null ? null : new Attempt.Method(row.getString("transaction_id"), row.getString("method_url"), row.getString("method_data")),
                row.getString("acs_url") == null ? null : new Attempt.Challenge(row.getString("transaction_id"), row.getString("acs_url"), row.getString("creq")),
                row.getString("secure_status") == null ? null : new Attempt.Secure(row.getString("secure_version"), row.getString("secure_status"), row.getString("secure_eci")),
                row.getString("authorization_code"), row.getString("rrn"), row.getString("decline_code"), row.getTimestamp("created_at").toInstant(),
                row.getTimestamp("due_at").toInstant(), row.getBoolean("save_card"), row.getObject("saved_card_id", UUID.class), row.getString("client_hash"));
    }
}
