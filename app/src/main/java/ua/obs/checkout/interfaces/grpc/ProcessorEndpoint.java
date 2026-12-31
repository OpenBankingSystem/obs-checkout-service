package ua.obs.checkout.interfaces.grpc;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.util.Timestamps;
import io.grpc.stub.StreamObserver;
import java.time.Instant;
import java.util.UUID;
import org.springframework.grpc.server.service.GrpcService;
import ua.obs.acquiring.api.v1.*;
import ua.obs.checkout.application.Checkouts;
import ua.obs.checkout.application.HostEvents;
import ua.obs.checkout.domain.CheckoutProblem;
import ua.obs.checkout.domain.Order;

/** The processing contract of obs-acquiring-service. */
@GrpcService
public class ProcessorEndpoint extends AcquiringProcessorGrpc.AcquiringProcessorImplBase {
    private final Checkouts checkouts;
    private final HostEvents events;
    public ProcessorEndpoint(Checkouts checkouts, HostEvents events) { this.checkouts = checkouts; this.events = events; }

    @Override public void openCheckout(OpenCheckoutRequest r, StreamObserver<OpenCheckoutResponse> observer) {
        Calls.respond(observer, () -> {
            var opened = checkouts.open(order(r, r.getRecurring() ? Order.Kind.RECURRING : Order.Kind.ONCE));
            return OpenCheckoutResponse.newBuilder().setProcessingPaymentId(opened.processingPaymentId()).setCheckoutUrl(opened.url()).build();
        });
    }
    static Order order(OpenCheckoutRequest r, Order.Kind kind) {
        if (!r.hasExpiresAt() || !Timestamps.isValid(r.getExpiresAt())) throw CheckoutProblem.invalid("INVALID_TIME");
        return new Order(uuid(r.getPaymentId()), r.getProcessingMerchantId(), r.getMerchantName(), r.getMerchantCategoryCode(), r.getMerchantUrl(), r.getOrderId(), r.getAmountMinor(), r.getCurrency(), r.getDescription(), r.getReturnUrl(),
                Instant.ofEpochSecond(r.getExpiresAt().getSeconds(), r.getExpiresAt().getNanos()), r.getCustomerId().isEmpty() ? null : r.getCustomerId(), kind);
    }
    @Override public void submitRefund(SubmitRefundRequest r, StreamObserver<SubmitRefundResponse> observer) {
        Calls.respond(observer, () -> {
            try { return SubmitRefundResponse.parseFrom(events.refund(r.getProcessingPaymentId(), r.getProcessingMerchantId(), r.getAmountMinor(), r.getCurrency(), r.toByteArray())); }
            catch (InvalidProtocolBufferException broken) { throw CheckoutProblem.unavailable("CARD_HOST_UNAVAILABLE"); }
            catch (CheckoutProblem refused) {
                if (refused.kind() != CheckoutProblem.Kind.UNPROCESSABLE) throw refused;
                return SubmitRefundResponse.newBuilder().setCode(refused.code()).build();
            }
        });
    }
    @Override public void lookupRefund(LookupRefundRequest r, StreamObserver<LookupRefundResponse> observer) {
        Calls.respond(observer, () -> {
            try { return LookupRefundResponse.parseFrom(events.findRefund(r.toByteArray())); }
            catch (InvalidProtocolBufferException broken) { throw CheckoutProblem.unavailable("CARD_HOST_UNAVAILABLE"); }
        });
    }
    static UUID uuid(String value) {
        try { var id = UUID.fromString(value); if (id.toString().equals(value)) return id; } catch (IllegalArgumentException malformed) { /* reported below */ }
        throw CheckoutProblem.invalid("INVALID_IDENTIFIER");
    }
}
