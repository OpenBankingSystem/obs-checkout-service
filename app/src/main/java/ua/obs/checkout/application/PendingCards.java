package ua.obs.checkout.application;

import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ua.obs.checkout.domain.Attempt;
import ua.obs.checkout.domain.CheckoutProblem;
import ua.obs.checkout.domain.Funding;

/** Encrypted, process-local 3DS continuations. The browser holds the other part of the key. */
@Component
public final class PendingCards {
    private record Entry(Attempt.State step, Instant until, byte[] ciphertext, byte[] browserHash) {
        void erase() { Arrays.fill(ciphertext, (byte) 0); Arrays.fill(browserHash, (byte) 0); }
    }
    private final Map<UUID, Entry> entries = new HashMap<>();
    private final Clock clock;
    private final CardSeal seal;
    private final int capacity;

    public PendingCards(Clock clock, CardSeal seal, @Value("${checkout.settings.pending-card-limit:10000}") int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("pending-card-limit must be positive");
        this.clock = clock;
        this.seal = seal;
        this.capacity = capacity;
    }

    synchronized String hold(Attempt attempt, Funding card) {
        if (attempt.state() != Attempt.State.METHOD && attempt.state() != Attempt.State.CHALLENGE)
            throw new IllegalArgumentException("Only a pending 3DS step may hold a card");
        if (!clock.instant().isBefore(attempt.dueAt())) throw CheckoutProblem.conflict("PAYMENT_CLOSED");
        if (entries.size() >= capacity) expire();
        if (entries.size() >= capacity || entries.containsKey(attempt.id()))
            throw CheckoutProblem.unavailable("THREE_D_SECURE_CAPACITY");
        var sealed = seal.seal(attempt.id(), card);
        entries.put(attempt.id(), new Entry(attempt.state(), attempt.dueAt(), sealed.content(), hash(sealed.browserSecret())));
        return sealed.browserSecret();
    }

    private static byte[] hash(String secret) {
        try { return MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.US_ASCII)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    /** Validate the random cookie before asking the issuer, without decrypting the card. */
    synchronized boolean belongsTo(Attempt attempt, String secret) {
        if (secret == null || !secret.matches("[A-Za-z0-9_-]{43}")) throw CheckoutProblem.forbidden("ANOTHER_BROWSER");
        var entry = entries.get(attempt.id());
        if (entry == null || entry.step() != attempt.state()) return false;
        if (!clock.instant().isBefore(entry.until())) {
            discard(attempt);
            return false;
        }
        if (!MessageDigest.isEqual(entry.browserHash(), hash(secret))) throw CheckoutProblem.forbidden("ANOTHER_BROWSER");
        return true;
    }

    /** A restart loses the continuation. It must never be reconstructed from persisted data. */
    synchronized Funding open(Attempt attempt, String secret) {
        if (!belongsTo(attempt, secret)) return null;
        var entry = entries.get(attempt.id());
        return seal.open(attempt.id(), entry.ciphertext(), secret)
                .orElseThrow(() -> CheckoutProblem.forbidden("ANOTHER_BROWSER"));
    }

    synchronized void discard(Attempt attempt) {
        var entry = entries.get(attempt.id());
        if (entry != null && entry.step() == attempt.state()) entries.remove(attempt.id()).erase();
    }

    // Independent of the database, bank, and optional background processing jobs.
    @Scheduled(fixedDelayString = "PT5S")
    synchronized void expire() {
        var now = clock.instant();
        entries.values().removeIf(entry -> {
            if (now.isBefore(entry.until())) return false;
            entry.erase();
            return true;
        });
    }

    @PreDestroy
    public synchronized void clear() {
        entries.values().forEach(Entry::erase);
        entries.clear();
    }
}
