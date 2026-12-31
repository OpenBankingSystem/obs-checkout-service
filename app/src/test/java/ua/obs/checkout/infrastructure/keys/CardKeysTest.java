package ua.obs.checkout.infrastructure.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.YearMonth;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ua.obs.checkout.domain.Card;

class CardKeysTest {
    private static final UUID ID = UUID.randomUUID();
    private static String key(int value) { var bytes = new byte[32]; bytes[0] = (byte) value; return Base64.getEncoder().encodeToString(bytes); }
    private static AesCardSeal seal(int current, String previous) { return new AesCardSeal(new Keys(key(0), key(current), previous)); }

    @Test void aNewKeyOpensOldTokensOnlyWhileThePreviousOneIsGiven() {
        var old = seal(1, null); var sealed = old.sealToken(ID, "bank-token");
        var moving = seal(2, key(1)); assertThat(moving.openToken(ID, sealed)).isEqualTo("bank-token"); assertThat(moving.keyId()).hasSize(16).isNotEqualTo(old.keyId());
        assertThatThrownBy(() -> seal(2, "").openToken(ID, sealed)).hasMessage("CARD_SEAL_FAILED");
        assertThat(seal(2, null).openToken(ID, moving.sealToken(ID, "bank-token"))).as("the old key is no longer needed").isEqualTo("bank-token");
        assertThatThrownBy(() -> moving.openToken(UUID.randomUUID(), sealed)).as("a token of another card").hasMessage("CARD_SEAL_FAILED");
        var card = new Card("4444333322221111", YearMonth.of(2028, 12), "123"); var waiting = old.seal(ID, card);
        assertThat(moving.open(ID, waiting.content(), waiting.browserSecret())).as("a challenge survives the change").contains(card); assertThat(moving.open(ID, waiting.content(), "other")).isEmpty();
    }
    @Test void countsAnIpv6NetworkAsOneBuyer() {
        var links = new HmacLinks(new Keys(key(0), key(1), null));
        assertThat(links.client("2001:db8:1:2::1")).isEqualTo(links.client("2001:db8:1:2:ffff::9")).isNotEqualTo(links.client("2001:db8:1:3::1"));
        assertThat(links.client("203.0.113.5")).isNotEqualTo(links.client("203.0.113.6")).hasSize(64);
    }
    @Test void aRotatedKeyCannotBeReusedForLinksOrAsTheCurrentKey() {
        for (var prior : java.util.List.of(key(0), key(1)))
            assertThatThrownBy(() -> new Keys(key(0), key(1), prior)).hasMessage("checkout.keys must differ");
    }
}
