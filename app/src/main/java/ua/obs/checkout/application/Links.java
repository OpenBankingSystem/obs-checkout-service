package ua.obs.checkout.application;

import java.util.UUID;

/** Unguessable page links. The same payment always gets the same link; only its hash is stored. */
public interface Links {
    String token(UUID paymentId);
    String hash(String value);
    /** Keyed, so that addresses cannot be found by trying them all. IPv6 buyers own a whole network, so it is counted as one. */
    String client(String ipAddress);
}
