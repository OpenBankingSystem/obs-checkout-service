package ua.obs.checkout.domain;

import java.time.Instant;
import java.util.UUID;

/** consentAttemptId: the attempt in which the buyer allowed charges without them, or null. */
public record SavedCard(UUID id, String processingMerchantId, String customerId, byte[] sealedToken, String tokenHash, String maskedNumber, String scheme, String expiry, UUID consentAttemptId, Instant createdAt, String keyId) { }
