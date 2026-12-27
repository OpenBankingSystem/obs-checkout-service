package ua.obs.checkout.interfaces.grpc;

import io.grpc.stub.StreamObserver;
import org.springframework.grpc.server.service.GrpcService;
import ua.obs.acquiring.api.v1.*;
import ua.obs.checkout.application.Checkouts;
import ua.obs.checkout.application.SavedCards;
import ua.obs.checkout.domain.Order;

@GrpcService
public class SavedCardsEndpoint extends SavedCardProcessorGrpc.SavedCardProcessorImplBase {
    private final SavedCards cards;
    private final Checkouts checkouts;
    public SavedCardsEndpoint(SavedCards cards, Checkouts checkouts) { this.cards = cards; this.checkouts = checkouts; }

    @Override public void listSavedCards(ListSavedCardsRequest r, StreamObserver<ListSavedCardsResponse> observer) {
        Calls.respond(observer, () -> ListSavedCardsResponse.newBuilder().addAllCards(cards.list(r.getProcessingMerchantId(), r.getCustomerId()).stream().map(card -> SavedCard.newBuilder().setCardId(card.id().toString())
                .setMaskedNumber(card.maskedNumber()).setScheme(card.scheme()).setExpiry(card.expiry()).setChargeable(card.consentAttemptId() != null).build()).toList()).build());
    }
    @Override public void deleteSavedCard(DeleteSavedCardRequest r, StreamObserver<DeleteSavedCardResponse> observer) {
        Calls.respond(observer, () -> { cards.delete(r.getProcessingMerchantId(), r.getCustomerId(), ProcessorEndpoint.uuid(r.getCardId())); return DeleteSavedCardResponse.getDefaultInstance(); });
    }
    @Override public void chargeSavedCard(ChargeSavedCardRequest r, StreamObserver<ChargeSavedCardResponse> observer) {
        Calls.respond(observer, () -> ChargeSavedCardResponse.newBuilder().setProcessingPaymentId(checkouts.chargeSaved(ProcessorEndpoint.order(r.getPayment(), Order.Kind.MERCHANT), ProcessorEndpoint.uuid(r.getCardId()))).build());
    }
}
