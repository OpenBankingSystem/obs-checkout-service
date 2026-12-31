package ua.obs.checkout.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionOperations;
import ua.obs.checkout.domain.*;

/** The bank allows payments without 3-D Secure, and the 3-D Secure server is down. */
class LastingConsentTest {
    private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");
    private final CardHost host = mock(CardHost.class);

    @Test void onePaymentMayPassButACardIsNeverKeptWithoutItsOwner() {
        when(host.authorize(any(), any(), any(), any(), any())).thenReturn(Charge.PENDING);
        pay(Order.Kind.ONCE, false); verify(host, times(1)).authorize(any(), any(), any(), any(), any());
        assertThat(pay(Order.Kind.ONCE, true).declineCode()).isEqualTo("THREE_D_SECURE_UNAVAILABLE");
        assertThat(pay(Order.Kind.RECURRING, true).declineCode()).isEqualTo("THREE_D_SECURE_UNAVAILABLE");
        verify(host, times(1)).authorize(any(), any(), any(), any(), any());
    }
    private Attempt pay(Order.Kind kind, boolean save) {
        var order = new Order(UUID.randomUUID(), "M-1", "Shop", "5732", "https://shop.example", "A-1", 100, "UAH", "Order", "https://shop.example", NOW.plusSeconds(600), "client-7", kind);
        var session = new Session(UUID.randomUUID(), order, Session.State.OPEN, 0); var last = new Attempt[1]; var store = mock(CheckoutStore.class);
        when(store.byLink(any())).thenReturn(Optional.of(session)); when(store.find(any())).thenReturn(Optional.of(session)); when(store.lock(any())).thenReturn(Optional.of(session));
        when(store.latest(any())).thenAnswer(call -> Optional.ofNullable(last[0])); when(store.attempt(any())).thenAnswer(call -> Optional.of(last[0]));
        when(store.insert(any(Attempt.class))).thenAnswer(call -> {
            Attempt a = call.getArgument(0);
            return last[0] = new Attempt(UUID.randomUUID(), a.sessionId(), a.state(), a.maskedNumber(), a.scheme(), null, null, null, null, null, null, a.createdAt(), a.dueAt(), a.save(), a.savedCardId(), a.clientHash());
        });
        doAnswer(call -> last[0] = call.getArgument(0)).when(store).update(any(Attempt.class));
        var secure = mock(ThreeDSecure.class); when(secure.prepare(any(), any(), any())).thenThrow(CheckoutProblem.unavailable("THREE_D_SECURE_UNAVAILABLE")); var links = mock(Links.class); when(links.hash(any())).thenReturn("h"); when(links.client(any())).thenReturn("c");
        var checkouts = new Checkouts(store, secure, host, mock(CardSeal.class), links, new CheckoutProperties("https://pay.test", Set.of("VISA"), 5, 30, true), TransactionOperations.withoutTransaction(), Clock.fixed(NOW, ZoneOffset.UTC), mock(PendingCards.class));
        checkouts.pay("A".repeat(43), new Card("4444333322221111", YearMonth.of(2028, 12), "123"), save, new Browser("*/*", "test", "203.0.113.5", "uk", 24, 1, 1, 0));
        return last[0];
    }
}
