package ua.obs.checkout.interfaces.grpc;

import io.grpc.stub.StreamObserver;
import org.springframework.grpc.server.service.GrpcService;
import ua.obs.checkout.api.v1.*;
import ua.obs.checkout.application.HostEvents;

@GrpcService
public class CardHostEventsEndpoint extends CardHostEventServiceGrpc.CardHostEventServiceImplBase {
    private final HostEvents events;
    public CardHostEventsEndpoint(HostEvents events) { this.events = events; }
    @Override public void reportReversal(ReportReversalRequest r, StreamObserver<ReportReversalResponse> observer) {
        Calls.respond(observer, () -> ReportReversalResponse.newBuilder().setProcessingPaymentId(events.reversed(r.getProcessingPaymentId()).processingPaymentId()).build());
    }
}
