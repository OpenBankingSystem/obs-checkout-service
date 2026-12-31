package ua.obs.checkout.infrastructure.clients;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import io.grpc.Status;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ua.obs.acquiring.api.v1.AcquiringEventServiceGrpc;
import ua.obs.acquiring.api.v1.ReportPaymentRequest;
import ua.obs.acquiring.api.v1.ReportPaymentResponse;
import ua.obs.checkout.api.v1.AuthorizationOutcome;
import ua.obs.checkout.api.v1.AuthorizationResult;
import ua.obs.checkout.api.v1.CardHostGrpc;
import ua.obs.checkout.api.v1.SavedCard;
import ua.obs.checkout.application.CheckoutStore;
import ua.obs.checkout.domain.Attempt;
import ua.obs.checkout.domain.BankToken;
import ua.obs.checkout.domain.Charge;
import ua.obs.checkout.domain.Order;
import ua.obs.checkout.domain.Session;

class CheckoutClientGuardsTest {
    private static final String LONG_NUMBER = "4" + "1".repeat(15);
    private final Channels channels = mock(Channels.class);
    private final Instant at = Instant.parse("2026-04-08T10:00:00Z");
    private final Order order = new Order(UUID.randomUUID(), "merchant", "Shop", "5999", "https://merchant.test/",
            "order-1", 100, "UAH", "Order", "https://merchant.test/return", at.plusSeconds(900), null, Order.Kind.ONCE);
    private final Session session = new Session(UUID.randomUUID(), order, Session.State.PAID, 5);
    private final BankToken funding = new BankToken("bank-7", "444444******4444", "VISA", true);

    @Test void deliveryRequiresTheSamePaymentAndAnAcknowledgmentCoveringTheReportVersion() {
        var reporter = new GrpcPaymentReporter(channels);
        var stub = mock(AcquiringEventServiceGrpc.AcquiringEventServiceBlockingStub.class);
        var report = new CheckoutStore.Report(session, 3, Session.State.OPEN,
                Attempt.start(session.id(), funding, false, null, null, at, at).declined(null, "PAN_" + LONG_NUMBER), at, 1);
        var ack = ReportPaymentResponse.newBuilder().setPaymentId(order.paymentId().toString()).setVersion(3).build();
        try (var api = mockStatic(AcquiringEventServiceGrpc.class)) {
            api.when(() -> AcquiringEventServiceGrpc.newBlockingStub(channels.acquiring)).thenReturn(stub);
            when(channels.within(stub)).thenReturn(stub);
            when(stub.reportPayment(any())).thenReturn(ReportPaymentResponse.getDefaultInstance(),
                    ack.toBuilder().setPaymentId(UUID.randomUUID().toString()).setVersion(10).build(),
                    ack.toBuilder().setVersion(2).build(), ack, ack.toBuilder().setVersion(4).build())
                    .thenThrow(Status.UNAVAILABLE.asRuntimeException());
            assertThat(reporter.send(report)).as("empty OK").isFalse();
            assertThat(reporter.send(report)).as("another payment").isFalse();
            assertThat(reporter.send(report)).as("older version").isFalse();
            assertThat(reporter.send(report)).as("exact version").isTrue();
            assertThat(reporter.send(report)).as("newer than this report").isTrue();
            assertThat(reporter.send(report)).as("transport error").isFalse();
            var sent = ArgumentCaptor.forClass(ReportPaymentRequest.class);
            verify(stub, times(6)).reportPayment(sent.capture());
            assertThat(sent.getAllValues()).allSatisfy(request -> {
                assertThat(request.getVersion()).isEqualTo(3);
                assertThat(request.getPaymentId()).isEqualTo(order.paymentId().toString());
                assertThat(request.getDeclineCode()).isEqualTo("DECLINED_BY_BANK");
                assertThat(request.toString()).doesNotContain(LONG_NUMBER);
            });
        }
    }

    @Test void reconciliationKeepsAnApprovalButDiscardsUnsafeSavedTokens() {
        var host = new GrpcCardHost(channels);
        var stub = mock(CardHostGrpc.CardHostBlockingStub.class);
        var id = UUID.randomUUID();
        var approved = AuthorizationResult.newBuilder().setOutcome(AuthorizationOutcome.AUTHORIZATION_OUTCOME_APPROVED)
                .setAuthorizationCode("A1B2C3").setRrn("123456" + "789012");
        var saved = SavedCard.newBuilder().setExpiry("2912");
        try (var api = mockStatic(CardHostGrpc.class)) {
            api.when(() -> CardHostGrpc.newBlockingStub(channels.cardHost)).thenReturn(stub);
            when(channels.within(stub)).thenReturn(stub);
            for (String token : List.of(LONG_NUMBER, "bank." + LONG_NUMBER, "4111-1111-1111-1111", "9".repeat(19))) {
                when(stub.findAuthorization(any())).thenReturn(approved.setSavedCard(saved.setToken(token)).build());
                var result = host.find(id);
                assertThat(result.outcome()).isEqualTo(Charge.Outcome.APPROVED);
                assertThat(result.authorizationCode()).isEqualTo("A1B2C3");
                assertThat(result.rrn()).hasSize(12);
                assertThat(result.kept()).isNull();
            }
            when(stub.findAuthorization(any())).thenReturn(approved.setSavedCard(saved.setToken("token-ABC-77")).build());
            assertThat(host.find(id).kept()).isEqualTo(new Charge.Kept("token-ABC-77", "2912"));
            verify(stub, never()).authorize(any());
        }
    }

    @Test void aCardShapedDeclineRemainsDeclinedAndSafeReasonCodesArePreserved() {
        var host = new GrpcCardHost(channels);
        var stub = mock(CardHostGrpc.CardHostBlockingStub.class);
        var id = UUID.randomUUID();
        var declined = AuthorizationResult.newBuilder().setOutcome(AuthorizationOutcome.AUTHORIZATION_OUTCOME_DECLINED);
        try (var api = mockStatic(CardHostGrpc.class)) {
            api.when(() -> CardHostGrpc.newBlockingStub(channels.cardHost)).thenReturn(stub);
            when(channels.within(stub)).thenReturn(stub);
            for (String code : List.of("BANK_" + LONG_NUMBER, "REASON_4111_1111_1111_1111", "ERR" + "7".repeat(17))) {
                when(stub.findAuthorization(any())).thenReturn(declined.setDeclineCode(code).build());
                var result = host.find(id);
                assertThat(result.outcome()).isEqualTo(Charge.Outcome.DECLINED);
                assertThat(result.declineCode()).isEqualTo("DECLINED_BY_BANK");
            }
            when(stub.findAuthorization(any())).thenReturn(declined.setDeclineCode("DO_NOT_HONOR").build());
            assertThat(host.find(id).declineCode()).isEqualTo("DO_NOT_HONOR");
        }
    }
}
