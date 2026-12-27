package ua.obs.checkout.infrastructure.clients;

import com.google.protobuf.Timestamp;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ua.obs.acquiring.api.v1.*;
import ua.obs.checkout.application.CheckoutStore;
import ua.obs.checkout.application.PaymentReporter;

@Component
class GrpcPaymentReporter implements PaymentReporter {
    private static final Logger LOG = LoggerFactory.getLogger(GrpcPaymentReporter.class);
    private final Channels channels;
    GrpcPaymentReporter(Channels channels) { this.channels = channels; }

    @Override public boolean send(CheckoutStore.Report report) {
        var order = report.session().order(); var attempt = report.attempt(); var at = report.occurredAt();
        var card = Card.newBuilder().setMaskedNumber(attempt.maskedNumber()).setScheme(attempt.scheme());
        if (attempt.authorizationCode() != null) card.setAuthorizationCode(attempt.authorizationCode());
        if (attempt.rrn() != null) card.setRrn(attempt.rrn());
        var request = ReportPaymentRequest.newBuilder().setProcessingPaymentId(report.session().processingPaymentId()).setPaymentId(order.paymentId().toString()).setProcessingMerchantId(order.processingMerchantId())
                .setChannel(Channel.CHANNEL_ONLINE).setVersion(report.version()).setAmountMinor(order.amountMinor()).setCurrency(order.currency()).setCard(card)
                .setOccurredAt(Timestamp.newBuilder().setSeconds(at.getEpochSecond()).setNanos(at.getNano())).setState(switch (report.state()) {
                    case OPEN -> PaymentState.PAYMENT_STATE_DECLINED;
                    case PAID -> PaymentState.PAYMENT_STATE_PAID;
                    case REVERSED -> PaymentState.PAYMENT_STATE_REVERSED;
                });
        if (attempt.declineCode() != null) request.setDeclineCode(attempt.declineCode());
        if (attempt.secure() != null) {
            var secure = ThreeDSecure.newBuilder().setVersion(attempt.secure().version()).setStatus(attempt.secure().status());
            if (attempt.secure().eci() != null) secure.setEci(attempt.secure().eci());
            request.setThreeDSecure(secure);
        }
        try { channels.within(AcquiringEventServiceGrpc.newBlockingStub(channels.acquiring)).reportPayment(request.build()); return true; }
        catch (StatusRuntimeException error) { LOG.warn("Report {} version {} failed: {}", request.getProcessingPaymentId(), report.version(), error.getStatus().getCode()); return false; }
    }
}
