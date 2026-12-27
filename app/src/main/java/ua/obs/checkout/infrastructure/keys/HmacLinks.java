package ua.obs.checkout.infrastructure.keys;

import java.net.InetAddress;
import java.net.UnknownHostException;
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
    @Override public String client(String ip) {
        String network = ip;
        try { var bytes = InetAddress.getByName(ip).getAddress(); if (bytes.length == 16) network = HexFormat.of().formatHex(bytes, 0, 8); } catch (UnknownHostException name) { /* counted as it is */ }
        return HexFormat.of().formatHex(Hmac.sha256(key, "client:" + network));
    }
    @Override public String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
