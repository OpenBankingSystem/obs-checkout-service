package ua.obs.checkout.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import ua.obs.checkout.domain.*;
import ua.obs.checkout.domain.Attempt.Secure;

/**
 * Takes a card, passes 3-D Secure and charges it. No transaction is held while the bank is asked; every answer is accepted
 * only by the attempt state that was waiting for it, so repeated and parallel requests cannot charge twice.
 */
@Service
public class Checkouts {
    private static final Logger LOG = LoggerFactory.getLogger(Checkouts.class);
    private static final Duration AUTHENTICATION = Duration.ofMinutes(2), METHOD = Duration.ofMinutes(2), CHARGE = Duration.ofMinutes(1);
    /** Shorter than the ten minutes obs-acquiring-service waits after a payment has expired. */
    private static final Duration CHALLENGE = Duration.ofMinutes(9);
    public record Opened(String processingPaymentId, String url) { }
    public enum Step { OPEN, METHOD, CHALLENGE, PROCESSING, PAID, CLOSED }
    /** attempt is null before the first card. */
    public record View(Session session, Step step, Attempt attempt) { }
    /** browserSecret is set only when the card has to wait for the buyer or the issuer. */
    public record Paid(View view, String browserSecret) {
        @Override public String toString() { return "Paid[step=" + view.step() + "]"; }
    }

    private final CheckoutStore store;
    private final ThreeDSecure secure;
    private final CardHost host;
    private final CardSeal seal;
    private final PendingCards pending;
    private final Links links;
    private final CheckoutProperties settings;
    private final TransactionOperations tx;
    private final Clock clock;
    public Checkouts(CheckoutStore store, ThreeDSecure secure, CardHost host, CardSeal seal, Links links, CheckoutProperties settings, TransactionOperations tx, Clock clock, PendingCards pending) {
        this.pending = pending;
        this.store = store; this.secure = secure; this.host = host; this.seal = seal; this.links = links; this.settings = settings; this.tx = tx; this.clock = clock;
    }

    public Opened open(Order order) {
        var token = links.token(order.paymentId());
        var fingerprint = links.hash(fingerprint(order));
        var session = tx.execute(status -> {
            var link = links.hash(token);
            boolean created = store.insert(order, fingerprint, link);
            var existing = stored(order, fingerprint);
            if (!created && store.byLink(link).filter(found -> found.id().equals(existing.id())).isEmpty())
                throw CheckoutProblem.conflict("PAYMENT_LINK_EXPIRED");
            return existing;
        });
        return new Opened(session.processingPaymentId(), settings.publicUrl() + "/pay/" + token);
    }

    private Session stored(Order order, String fingerprint) {
        // The original fingerprint did not cover merchant details, description or expiry.
        return store.byPayment(order.paymentId(), fingerprint).filter(session -> session.order().equals(order))
                .orElseThrow(() -> CheckoutProblem.conflict("PAYMENT_ID_USED"));
    }

    /** Payments without a customer keep the fingerprint they had before cards could be saved. */
    private static String fingerprint(Order order) {
        var common = String.join("\n", order.paymentId().toString(), order.processingMerchantId(), order.orderId(), Long.toString(order.amountMinor()), order.currency(), order.returnUrl());
        return order.customerId() == null ? common : common + "\n" + order.customerId() + "\n" + order.kind();
    }

    public View view(String token) { return tx.execute(status -> view(session(token).id())); }

    /** save: the buyer lets the shop keep the card. */
    public Paid pay(String token, Card card, boolean save, Browser browser) {
        consent(tx.execute(status -> session(token)).order(), save);
        return begin(token, card, save, null, browser);
    }
    /** consent: the buyer allows later charges; needed only if the shop asks for them. */
    public Paid paySaved(String token, UUID cardId, boolean consent, Browser browser) {
        var order = tx.execute(status -> session(token)).order();
        if (order.kind() == Order.Kind.RECURRING) consent(order, consent);
        var card = order.customerId() == null ? null : tx.execute(status -> store.card(order.processingMerchantId(), order.customerId(), cardId)).orElse(null);
        if (card == null) throw CheckoutProblem.notFound("CARD_NOT_FOUND");
        if (expired(card, clock.instant())) throw CheckoutProblem.unprocessable("CARD_EXPIRED");
        return begin(token, new BankToken(seal.openToken(card.id(), card.sealedToken()), card.maskedNumber(), card.scheme(), false), false, card.id(), browser);
    }
    /** A wallet gives a token for one payment, so it cannot be kept for later charges. */
    public Paid payWallet(String token, CardHost.Wallet wallet, String walletToken, Browser browser) {
        var before = view(token);
        if (before.session().order().kind() != Order.Kind.ONCE) throw CheckoutProblem.unprocessable("WALLET_NOT_ALLOWED");
        if (before.step() != Step.OPEN) return new Paid(before, null);
        limit(browser);
        // The bank is asked before there is an attempt, so these calls are counted separately.
        if (tx.execute(status -> store.walletTry(before.session().id())) > settings.attempts()) throw CheckoutProblem.limited("TOO_MANY_ATTEMPTS");
        var card = host.open(wallet, walletToken, before.session().order()).orElseThrow(() -> CheckoutProblem.unprocessable("WALLET_REFUSED"));
        return begin(token, card, false, null, browser);
    }
    private static void consent(Order order, boolean given) {
        if (given && order.customerId() == null) throw CheckoutProblem.invalid("CUSTOMER_REQUIRED");
        if (!given && order.kind() == Order.Kind.RECURRING) throw CheckoutProblem.unprocessable("CONSENT_REQUIRED");
    }

    /**
     * A charge without the buyer. It is recorded first and carried out afterwards; if the server stops in between, the bank
     * will not know the attempt and it ends as lost.
     */
    public String chargeSaved(Order order, UUID cardId) {
        var fingerprint = links.hash(fingerprint(order) + ":" + cardId);
        record Begun(Session session, Attempt attempt, SavedCard card) { }
        var begun = tx.execute(status -> {
            boolean created = store.insert(order, fingerprint, links.hash(links.token(order.paymentId())));
            var session = stored(order, fingerprint);
            if (!created) return new Begun(session, null, null);
            var card = store.card(order.processingMerchantId(), order.customerId(), cardId).orElseThrow(() -> CheckoutProblem.notFound("CARD_NOT_FOUND"));
            var now = clock.instant();
            if (!now.isBefore(order.expiresAt())) throw CheckoutProblem.conflict("PAYMENT_CLOSED");
            if (expired(card, now)) throw CheckoutProblem.unprocessable("CARD_EXPIRED");
            if (card.consentAttemptId() == null) throw CheckoutProblem.unprocessable("CONSENT_REQUIRED");
            return new Begun(session, store.insert(Attempt.unattended(session.id(), card, now, now.plus(CHARGE))), card);
        });
        if (begun.attempt() != null) Thread.startVirtualThread(() -> {
            var card = begun.card();
            settle(begun.attempt(), host.authorize(begun.attempt(), begun.session(), new BankToken(seal.openToken(card.id(), card.sealedToken()), card.maskedNumber(), card.scheme(), false), null, card.consentAttemptId()));
        });
        return begun.session().processingPaymentId();
    }

    private static boolean expired(SavedCard card, Instant now) {
        var expiry = card.expiry();
        if (expiry == null || !expiry.matches("[0-9]{2}(0[1-9]|1[0-2])")) return true;
        return YearMonth.of(2000 + Integer.parseInt(expiry.substring(0, 2)), Integer.parseInt(expiry.substring(2)))
                .isBefore(YearMonth.from(now.atZone(ZoneId.of("Europe/Kyiv"))));
    }

    private Instant deadline(Session session, Duration ttl) {
        var due = clock.instant().plus(ttl);
        return due.isBefore(session.order().expiresAt()) ? due : session.order().expiresAt();
    }

    /** Against testing stolen cards on many payments. Requests at the same moment may slightly exceed the limit. */
    private String limit(Browser browser) {
        var client = links.client(browser.ipAddress());
        if (settings.attemptsPerAddress() > 0 && tx.execute(status -> store.attemptsOf(client, clock.instant().minus(Duration.ofHours(1)))) >= settings.attemptsPerAddress()) throw CheckoutProblem.limited("TOO_MANY_ATTEMPTS");
        return client;
    }

    private Paid begin(String token, Funding card, boolean save, UUID savedCardId, Browser browser) {
        if (card.scheme() == null || !settings.schemes().contains(card.scheme())) throw CheckoutProblem.unprocessable("CARD_NOT_SUPPORTED");
        var now = clock.instant();
        if (card instanceof Card entered && entered.expiry().isBefore(YearMonth.from(now.atZone(ZoneId.of("Europe/Kyiv"))))) throw CheckoutProblem.unprocessable("CARD_EXPIRED");
        var client = limit(browser);
        record Begun(Session session, Attempt attempt) { }
        var begun = tx.execute(status -> {
            var session = store.lock(session(token).id()).orElseThrow();
            switch (view(session.id()).step()) {
                case OPEN -> { }
                case CLOSED -> throw CheckoutProblem.conflict("PAYMENT_CLOSED");
                case PAID -> throw CheckoutProblem.conflict("PAYMENT_ALREADY_PAID");
                case METHOD, CHALLENGE, PROCESSING -> throw CheckoutProblem.conflict("PAYMENT_IN_PROGRESS");
            }
            return new Begun(session, store.insert(Attempt.start(session.id(), card, save, savedCardId, client, now, deadline(session, AUTHENTICATION))));
        });
        var session = begun.session(); var attempt = begun.attempt();
        if (card instanceof BankToken bank && bank.authenticated()) { authorize(session, attempt, card, null); return new Paid(view(token), null); }
        ThreeDSecure.Prepared prepared;
        try { prepared = secure.prepare(attempt.id(), card, settings.publicUrl() + "/3ds/method"); }
        catch (CheckoutProblem failure) { authenticationFailure(session, attempt, card, failure); return new Paid(view(token), null); }
        if (prepared.method() != null) {
            return pause(token, attempt, attempt.prepared(prepared.method(), deadline(session, METHOD)), card);
        }
        return authenticate(token, session, attempt, card, browser, prepared.transactionId(), ThreeDSecure.Completion.UNAVAILABLE);
    }

    /** After the issuer has looked at the browser, or has not managed to. */
    public Paid authenticate(String token, String browserSecret, Browser browser, boolean methodCompleted) {
        var before = view(token);
        if (before.step() != Step.METHOD) return new Paid(before, null);
        var card = open(before.attempt(), browserSecret);
        if (card == null) return new Paid(view(token), null);
        var attempt = before.attempt().authenticating(deadline(before.session(), AUTHENTICATION));
        if (!move(before.attempt(), attempt)) return new Paid(view(token), null);
        return authenticate(token, before.session(), attempt, card, browser, before.attempt().method().transactionId(), methodCompleted ? ThreeDSecure.Completion.COMPLETED : ThreeDSecure.Completion.NOT_COMPLETED);
    }
    private Paid authenticate(String token, Session session, Attempt attempt, Funding card, Browser browser, String transactionId, ThreeDSecure.Completion method) {
        ThreeDSecure.Started started;
        try { started = secure.authenticate(attempt.id(), card, session.order(), browser, settings.publicUrl() + "/3ds/return", transactionId, method); }
        catch (CheckoutProblem failure) { authenticationFailure(session, attempt, card, failure); return new Paid(view(token), null); }
        if (started.challenge() != null) {
            return pause(token, attempt, attempt.challenged(started.challenge(), deadline(session, CHALLENGE)), card);
        }
        charge(session, attempt, card, started.authentication());
        return new Paid(view(token), null);
    }

    /** After the buyer has returned from the issuer's page. */
    public View complete(String token, String browserSecret) {
        var before = view(token);
        if (before.step() != Step.CHALLENGE) return before;
        var attempt = before.attempt();
        if (!pending.belongsTo(attempt, browserSecret)) {
            move(attempt, attempt.abandoned());
            return view(token);
        }
        var result = secure.result(attempt.challenge().transactionId()).orElse(null);
        // Do not open the card while awaiting a network call or while the issuer is still deciding.
        if (result == null || result.challenge()) return view(token);
        var card = open(attempt, browserSecret);
        if (card == null) return view(token);
        charge(before.session(), attempt, card, result);
        return view(token);
    }

    private Paid pause(String token, Attempt from, Attempt to, Funding card) {
        String secret;
        try { secret = pending.hold(to, card); }
        catch (CheckoutProblem failure) {
            move(from, from.abandoned());
            throw failure;
        }
        try {
            if (!move(from, to)) throw CheckoutProblem.conflict("PAYMENT_CLOSED");
        } catch (RuntimeException failure) {
            pending.discard(to);
            throw failure;
        }
        return new Paid(view(token), secret);
    }

    private Funding open(Attempt attempt, String browserSecret) {
        return tx.execute(status -> {
            store.lock(attempt.sessionId()).orElseThrow();
            if (!waiting(attempt)) return null;
            var card = pending.open(attempt, browserSecret);
            if (card == null) store.update(attempt.abandoned());
            return card;
        });
    }

    /** The buyer prefers another card. */
    public View abandon(String token) {
        var before = view(token);
        if (before.step() == Step.METHOD || before.step() == Step.CHALLENGE) move(before.attempt(), before.attempt().abandoned());
        return view(token);
    }

    private void authenticationFailure(Session session, Attempt attempt, Funding card, CheckoutProblem failure) {
        if ("THREE_D_SECURE_UNAVAILABLE".equals(failure.code())) charge(session, attempt, card, null);
        else decline(attempt, null, "THREE_D_SECURE_UNAVAILABLE");
    }

    private void charge(Session session, Attempt attempt, Funding card, Authentication authentication) {
        boolean passed = authentication != null && authentication.passed();
        // A permission to charge or keep the card later must come from its owner, whatever the bank allows for one payment.
        boolean oneTime = !attempt.save() && attempt.savedCardId() == null && session.order().kind() == Order.Kind.ONCE;
        boolean unavailable = authentication == null || "U".equals(authentication.status());
        if (!passed && !(oneTime && settings.allowUnauthenticated() && unavailable)) {
            decline(attempt, Secure.of(authentication), authentication == null || !authentication.refused() ? "THREE_D_SECURE_UNAVAILABLE" : "THREE_D_SECURE_FAILED");
            return;
        }
        authorize(session, attempt, card, authentication);
    }
    private void authorize(Session session, Attempt attempt, Funding card, Authentication authentication) {
        // Whoever makes this step charges the card; the others find another state.
        var authorizing = attempt.authorizing(Secure.of(authentication), clock.instant().plus(CHARGE));
        if (!move(attempt, authorizing)) return;
        settle(authorizing, host.authorize(attempt, session, card, authentication, null));
    }

    private void settle(Attempt attempt, Charge charge) {
        switch (charge.outcome()) {
            case APPROVED -> tx.executeWithoutResult(status -> {
                var session = store.lock(attempt.sessionId()).orElseThrow();
                if (!waiting(attempt)) return;
                var approved = attempt.approved(charge.authorizationCode(), charge.rrn()); var paid = session.next(Session.State.PAID);
                store.update(approved); store.update(paid); store.report(paid, approved, clock.instant());
                keep(paid.order(), approved, charge.kept());
            });
            case DECLINED -> decline(attempt, attempt.secure(), charge.declineCode());
            // The host has promised to refuse this attempt if it still arrives.
            case NOT_FOUND -> decline(attempt, attempt.secure(), "AUTHORIZATION_LOST");
            case PENDING -> { }
        }
    }
    private void keep(Order order, Attempt attempt, Charge.Kept kept) {
        var consent = order.kind() == Order.Kind.RECURRING ? attempt.id() : null;
        if (attempt.savedCardId() != null) { if (consent != null) store.allow(attempt.savedCardId(), consent); return; }
        if (!attempt.save()) return;
        // The payment is made anyway; only the card is not kept.
        if (kept == null) { LOG.warn("Attempt {}: the bank has not kept the card", attempt.id()); return; }
        var hash = links.hash(kept.token());
        var known = store.cards(order.processingMerchantId(), order.customerId()).stream().filter(card -> card.tokenHash().equals(hash)).findFirst().orElse(null);
        if (known != null) { if (consent != null) store.allow(known.id(), consent); return; }
        var id = UUID.randomUUID();
        store.insert(new SavedCard(id, order.processingMerchantId(), order.customerId(), seal.sealToken(id, kept.token()), hash, attempt.maskedNumber(), attempt.scheme(), kept.expiry(), consent, clock.instant(), seal.keyId()));
    }
    private void decline(Attempt attempt, Secure result, String code) {
        tx.executeWithoutResult(status -> {
            var session = store.lock(attempt.sessionId()).orElseThrow();
            if (!waiting(attempt)) return;
            pending.discard(attempt);
            var declined = attempt.declined(result, code); var next = session.next(Session.State.OPEN);
            store.update(declined); store.update(next); store.report(next, declined, clock.instant());
        });
    }
    private boolean move(Attempt from, Attempt to) {
        return tx.execute(status -> {
            var session = store.lock(from.sessionId()).orElseThrow();
            if (!waiting(from)) return false;
            pending.discard(from);
            // A pending host operation remains reconcilable after the page or its card has expired.
            if (from.state() != Attempt.State.AUTHORIZING && to.state() != Attempt.State.ABANDONED) {
                var order = session.order();
                if (to.state() == Attempt.State.AUTHORIZING && from.savedCardId() != null) {
                    var active = store.card(order.processingMerchantId(), order.customerId(), from.savedCardId());
                    if (active.isEmpty() || expired(active.get(), clock.instant())) {
                        store.update(from.abandoned());
                        return false;
                    }
                }
                var now = clock.instant();
                if (!now.isBefore(from.dueAt()) || !now.isBefore(order.expiresAt())) {
                    store.update(from.abandoned());
                    return false;
                }
            }
            store.update(to);
            return true;
        });
    }
    private boolean waiting(Attempt attempt) { return store.attempt(attempt.id()).orElseThrow().state() == attempt.state(); }

    /** Attempts left by a buyer, a stopped server or a silent bank. Returns how many were looked at. */
    public int resolve() {
        var now = clock.instant();
        var due = tx.execute(status -> store.due(now, 50));
        for (var attempt : due) {
            try {
                switch (attempt.state()) {
                    case AUTHENTICATING -> decline(attempt, null, "THREE_D_SECURE_UNAVAILABLE");
                    case METHOD, CHALLENGE -> move(attempt, attempt.abandoned());
                    case AUTHORIZING -> {
                        // Postponed first, so that a silent host is not asked again at once.
                        var later = attempt.later(now.plus(wait(attempt, now)));
                        if (move(attempt, later)) settle(later, host.find(attempt.id()));
                    }
                    default -> { }
                }
            } catch (RuntimeException failure) { LOG.error("Attempt {} is not resolved: {}", attempt.id(), failure.getClass().getName()); }
        }
        return due.size();
    }
    private static Duration wait(Attempt attempt, Instant now) {
        var age = Duration.between(attempt.createdAt(), now);
        return age.compareTo(Duration.ofMinutes(15)) < 0 ? Duration.ofSeconds(15) : Duration.ofMinutes(5);
    }

    private Session session(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) throw CheckoutProblem.notFound("PAYMENT_NOT_FOUND");
        return store.byLink(links.hash(token)).orElseThrow(() -> CheckoutProblem.notFound("PAYMENT_NOT_FOUND"));
    }
    private View view(UUID id) {
        var session = store.find(id).orElseThrow(); var attempt = store.latest(id).orElse(null);
        if (attempt != null && (attempt.state() == Attempt.State.METHOD || attempt.state() == Attempt.State.CHALLENGE)) {
            var now = clock.instant();
            if (!now.isBefore(attempt.dueAt()) || !now.isBefore(session.order().expiresAt())) {
                move(attempt, attempt.abandoned());
                session = store.find(id).orElseThrow();
                attempt = store.latest(id).orElseThrow();
            }
        }
        var step = switch (session.state()) {
            case PAID -> Step.PAID;
            case REVERSED -> Step.CLOSED;
            case OPEN -> attempt != null && attempt.state() == Attempt.State.METHOD ? Step.METHOD : attempt != null && attempt.state() == Attempt.State.CHALLENGE ? Step.CHALLENGE : attempt != null && attempt.state().active() ? Step.PROCESSING
                    : session.order().kind() == Order.Kind.MERCHANT || !clock.instant().isBefore(session.order().expiresAt()) || store.attempts(id) >= settings.attempts() ? Step.CLOSED : Step.OPEN;
        };
        return new View(session, step, attempt);
    }
}
