package ua.obs.checkout.infrastructure.keys;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import ua.obs.checkout.application.CardSeal;
import ua.obs.checkout.domain.BankToken;
import ua.obs.checkout.domain.Card;
import ua.obs.checkout.domain.Funding;

/** AES-256-GCM. The key is an HMAC of the browser's secret and the attempt under the service key: neither half is enough. */
@Component
class AesCardSeal implements CardSeal {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final byte[] key, previous;
    private final String keyId;
    AesCardSeal(Keys keys) { key = keys.cardKey(); previous = keys.previousCardKey(); keyId = HexFormat.of().formatHex(Hmac.sha256(key, "id"), 0, 8); }
    @Override public String keyId() { return keyId; }

    @Override public Sealed seal(UUID attemptId, Funding card) {
        var secret = new byte[32]; RANDOM.nextBytes(secret);
        var browserSecret = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        try {
            var text = switch (card) {
                case Card c -> "CARD|" + c.number() + "|" + c.expiry() + "|" + c.cvv();
                case BankToken t -> "TOKEN|" + t.value() + "|" + t.masked() + "|" + t.scheme();
            };
            return new Sealed(encrypt("card:" + attemptId + ":" + browserSecret, text), browserSecret);
        } catch (GeneralSecurityException failure) { throw new IllegalStateException("CARD_SEAL_FAILED", failure); }
    }
    @Override public Optional<Funding> open(UUID attemptId, byte[] content, String browserSecret) {
        try {
            var parts = decrypt("card:" + attemptId + ":" + browserSecret, content).split("\\|");
            // Only cards that still need 3-D Secure are sealed.
            return Optional.of(parts[0].equals("CARD") ? new Card(parts[1], YearMonth.parse(parts[2]), parts[3]) : new BankToken(parts[1], parts[2], parts[3], false));
        } catch (AEADBadTagException wrong) { return Optional.empty(); }
        catch (GeneralSecurityException failure) { throw new IllegalStateException("CARD_SEAL_FAILED", failure); }
    }
    @Override public byte[] sealToken(UUID cardId, String token) {
        try { return encrypt("saved:" + cardId, token); } catch (GeneralSecurityException failure) { throw new IllegalStateException("CARD_SEAL_FAILED", failure); }
    }
    @Override public String openToken(UUID cardId, byte[] content) {
        try { return decrypt("saved:" + cardId, content); } catch (GeneralSecurityException failure) { throw new IllegalStateException("CARD_SEAL_FAILED", failure); }
    }
    private byte[] encrypt(String purpose, String text) throws GeneralSecurityException {
        var nonce = new byte[12]; RANDOM.nextBytes(nonce); var sealed = cipher(Cipher.ENCRYPT_MODE, key, purpose, nonce).doFinal(text.getBytes(StandardCharsets.US_ASCII));
        return ByteBuffer.allocate(12 + sealed.length).put(nonce).put(sealed).array();
    }
    private String decrypt(String purpose, byte[] content) throws GeneralSecurityException {
        try { return decrypt(key, purpose, content); }
        catch (AEADBadTagException other) { if (previous == null) throw other; return decrypt(previous, purpose, content); }
    }
    private static String decrypt(byte[] key, String purpose, byte[] content) throws GeneralSecurityException {
        return new String(cipher(Cipher.DECRYPT_MODE, key, purpose, Arrays.copyOf(content, 12)).doFinal(content, 12, content.length - 12), StandardCharsets.US_ASCII);
    }
    private static Cipher cipher(int mode, byte[] key, String purpose, byte[] nonce) throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(Hmac.sha256(key, purpose), "AES"), new GCMParameterSpec(128, nonce));
        return cipher;
    }
}
