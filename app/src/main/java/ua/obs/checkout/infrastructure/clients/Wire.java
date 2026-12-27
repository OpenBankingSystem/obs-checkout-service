package ua.obs.checkout.infrastructure.clients;

import java.time.format.DateTimeFormatter;
import ua.obs.checkout.api.v1.Merchant;
import ua.obs.checkout.domain.BankToken;
import ua.obs.checkout.domain.Card;
import ua.obs.checkout.domain.Funding;
import ua.obs.checkout.domain.Order;

final class Wire {
    private static final DateTimeFormatter EXPIRY = DateTimeFormatter.ofPattern("yyMM");
    private Wire() { }
    static ua.obs.checkout.api.v1.Card card(Funding funding) {
        return switch (funding) {
            case Card card -> ua.obs.checkout.api.v1.Card.newBuilder().setNumber(card.number()).setExpiry(EXPIRY.format(card.expiry())).build();
            case BankToken token -> ua.obs.checkout.api.v1.Card.newBuilder().setToken(token.value()).build();
        };
    }
    static Merchant merchant(Order order) {
        return Merchant.newBuilder().setProcessingMerchantId(order.processingMerchantId()).setName(order.merchantName()).setCategoryCode(order.mcc()).setUrl(order.merchantUrl()).build();
    }
}
