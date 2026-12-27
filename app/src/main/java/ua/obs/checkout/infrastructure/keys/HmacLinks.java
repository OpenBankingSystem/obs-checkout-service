package ua.obs.checkout.infrastructure.keys;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ua.obs.checkout.application.Links;

@Component
class HmacLinks implements Links {
    private final byte[] key;
    HmacLinks(Keys keys) { key = keys.linkKey(); }
    @Override public String token(UUID paymentId) { return Base64.getUrlEncoder().withoutPadding().encodeToString(Hmac.sha256(key, "page:" + paymentId)); }
    @Override public String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
