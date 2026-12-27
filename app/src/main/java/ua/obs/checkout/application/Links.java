package ua.obs.checkout.application;

import java.util.UUID;

/** Unguessable page links. The same payment always gets the same link; only its hash is stored. */
public interface Links {
    String token(UUID paymentId);
    String hash(String value);
}
