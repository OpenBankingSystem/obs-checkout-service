package ua.obs.checkout.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ua.obs.checkout.domain.Attempt;
import ua.obs.checkout.domain.CheckoutProblem;
import ua.obs.checkout.domain.Funding;

class PendingCardsTest {
    private static final String COOKIE = "T".repeat(43);
    private final Clock clock = mock(Clock.class);
    private final CardSeal seal = mock(CardSeal.class);
    private final PendingCards cards = new PendingCards(clock, seal, 1);
    private final Funding card = new ua.obs.checkout.domain.BankToken("opaque", "444433******1111", "VISA", false);
    private final Instant now = Instant.parse("2026-12-23T10:00:00Z");

    private Attempt attempt() {
        return new Attempt(UUID.randomUUID(), UUID.randomUUID(), Attempt.State.CHALLENGE, card.masked(), card.scheme(), null,
                new Attempt.Challenge("transaction", "https://issuer.example", "creq"), null, null, null, null, now, now.plusSeconds(5), false, null, null);
    }

    @Test void onlyTheCurrentBrowserAndStepHaveAccessAndCapacityCannotEvictAnotherBuyer() {
        var attempt = attempt();
        var encrypted = new byte[]{1, 2, 3};
        when(clock.instant()).thenReturn(now);
        when(seal.seal(attempt.id(), card)).thenReturn(new CardSeal.Sealed(encrypted, COOKIE));
        assertThat(cards.hold(attempt, card)).isEqualTo(COOKIE);
        assertThatThrownBy(() -> cards.hold(attempt(), card)).hasMessage("THREE_D_SECURE_CAPACITY");
        assertThatThrownBy(() -> cards.open(attempt, "X".repeat(43))).isInstanceOf(CheckoutProblem.class);
        assertThat(cards.belongsTo(attempt, COOKIE)).isTrue();
        verify(seal, never()).open(any(), any(), any());
        cards.discard(attempt);
        assertThat(encrypted).containsOnly((byte) 0);
        assertThat(cards.open(attempt, COOKIE)).isNull();
    }

    @Test void expiredOrStoppedWorkersWipeEntriesEvenIfTheDatabaseJobIsUnavailable() {
        for (int i = 0; i < 3; i++) {
            var attempt = attempt();
            var encrypted = new byte[]{4, 5};
            when(clock.instant()).thenReturn(now);
            when(seal.seal(attempt.id(), card)).thenReturn(new CardSeal.Sealed(encrypted, COOKIE));
            cards.hold(attempt, card);
            when(clock.instant()).thenReturn(attempt.dueAt());
            if (i == 0) cards.expire();
            if (i == 1) cards.clear();
            assertThat(cards.open(attempt, COOKIE)).isNull();
            assertThat(encrypted).containsOnly((byte) 0);
        }
    }
}
