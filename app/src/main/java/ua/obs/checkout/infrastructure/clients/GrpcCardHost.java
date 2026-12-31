package ua.obs.checkout.infrastructure.clients;

import com.google.protobuf.InvalidProtocolBufferException;
import io.grpc.StatusRuntimeException;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ua.obs.acquiring.api.v1.LookupRefundRequest;
import ua.obs.acquiring.api.v1.SubmitRefundRequest;
import ua.obs.checkout.api.v1.*;
import ua.obs.checkout.application.CardHost;
import ua.obs.checkout.domain.Attempt;
import ua.obs.checkout.domain.Authentication;
import ua.obs.checkout.domain.BankToken;
import ua.obs.checkout.domain.Card;
import ua.obs.checkout.domain.Charge;
import ua.obs.checkout.domain.CheckoutProblem;
import ua.obs.checkout.domain.Funding;
import ua.obs.checkout.domain.Order;
import ua.obs.checkout.domain.Session;
import ua.obs.checkout.domain.Texts;

@Component
class GrpcCardHost implements CardHost {
    private static final Logger LOG = LoggerFactory.getLogger(GrpcCardHost.class);
    private final Channels channels;
    GrpcCardHost(Channels channels) { this.channels = channels; }

    @Override public Charge authorize(Attempt attempt, Session session, Funding card, Authentication authentication, UUID consentAttemptId) {
        var order = session.order(); var attemptId = attempt.id();
        var request = AuthorizeRequest.newBuilder().setAuthorizationId(attemptId.toString()).setProcessingPaymentId(session.processingPaymentId()).setMerchant(Wire.merchant(order)).setOrderId(order.orderId())
                .setAmountMinor(order.amountMinor()).setCurrency(order.currency()).setCard(Wire.card(card)).setSaveCard(attempt.save());
        if (card instanceof Card entered) request.setCvv(entered.cvv());
        if (consentAttemptId != null) request.setConsentAuthorizationId(consentAttemptId.toString());
        if (authentication != null) {
            var value = ua.obs.checkout.api.v1.Authentication.newBuilder().setVersion(authentication.version()).setStatus(authentication.status());
            if (authentication.eci() != null) value.setEci(authentication.eci());
            if (authentication.value() != null) value.setAuthenticationValue(authentication.value());
            if (authentication.directoryServerTransactionId() != null) value.setDirectoryServerTransactionId(authentication.directoryServerTransactionId());
            request.setAuthentication(value);
        }
        try {
            var charge = charge(channels.within(client()).authorize(request.build()));
            // Only FindAuthorization may promise that the request will never be carried out.
            return charge.outcome() == Charge.Outcome.NOT_FOUND ? Charge.PENDING : charge;
        } catch (StatusRuntimeException lost) { LOG.warn("Authorization {} has no answer: {}", attemptId, lost.getStatus().getCode()); return Charge.PENDING; }
    }
    @Override public Charge find(UUID attemptId) {
        try { return charge(channels.within(client()).findAuthorization(FindAuthorizationRequest.newBuilder().setAuthorizationId(attemptId.toString()).build())); }
        catch (StatusRuntimeException lost) { LOG.warn("Authorization {} is still unknown: {}", attemptId, lost.getStatus().getCode()); return Charge.PENDING; }
    }
    private static Charge charge(AuthorizationResult r) {
        var code = blank(r.getAuthorizationCode()); var rrn = blank(r.getRrn());
        return switch (r.getOutcome()) {
            // The money is taken even if the details are unusable, so only they are dropped.
            case AUTHORIZATION_OUTCOME_APPROVED -> new Charge(Charge.Outcome.APPROVED, detail(code), detail(rrn), null, kept(r));
            case AUTHORIZATION_OUTCOME_DECLINED -> new Charge(Charge.Outcome.DECLINED, null, null, Texts.declineCode(r.getDeclineCode()), null);
            case AUTHORIZATION_OUTCOME_NOT_FOUND -> new Charge(Charge.Outcome.NOT_FOUND, null, null, null, null);
            case AUTHORIZATION_OUTCOME_PENDING, AUTHORIZATION_OUTCOME_UNSPECIFIED, UNRECOGNIZED -> Charge.PENDING;
        };
    }
    private static Charge.Kept kept(AuthorizationResult r) {
        var card = r.getSavedCard();
        return r.hasSavedCard() && Texts.savedToken(card.getToken()) && card.getExpiry().matches("[0-9]{2}(0[1-9]|1[0-2])") ? new Charge.Kept(card.getToken(), card.getExpiry()) : null;
    }
    @Override public Optional<BankToken> open(Wallet wallet, String walletToken, Order order) {
        try {
            var r = channels.within(client()).openWallet(OpenWalletRequest.newBuilder().setWallet(ua.obs.checkout.api.v1.Wallet.valueOf("WALLET_" + wallet)).setMerchant(Wire.merchant(order)).setAmountMinor(order.amountMinor())
                    .setCurrency(order.currency()).setWalletToken(walletToken).build());
            return r.getToken().isEmpty() ? Optional.empty() : Optional.of(new BankToken(r.getToken(), r.getMaskedNumber(), r.getScheme(), r.getAuthenticated()));
        } catch (StatusRuntimeException error) { LOG.warn("Wallet is not opened: {}", error.getStatus().getCode()); throw CheckoutProblem.unavailable("CARD_HOST_UNAVAILABLE"); }
    }
    @Override public boolean forget(String token) {
        try { channels.within(client()).forgetCard(ForgetCardRequest.newBuilder().setToken(token).build()); return true; }
        catch (StatusRuntimeException error) { LOG.warn("Saved card is not deleted in the bank yet: {}", error.getStatus().getCode()); return false; }
    }
    private static String detail(String value) { return value != null && value.matches("[A-Z0-9]{1,12}") ? value : null; }
    private static String blank(String value) { return value.isBlank() ? null : value; }

    @Override public byte[] refund(byte[] request) {
        try { return channels.within(client()).submitRefund(SubmitRefundRequest.parseFrom(request)).toByteArray(); }
        catch (InvalidProtocolBufferException impossible) { throw CheckoutProblem.invalid("INVALID_REFUND"); }
        catch (StatusRuntimeException error) {
            LOG.warn("Refund has no answer: {}", error.getStatus().getCode());
            throw switch (error.getStatus().getCode()) {
                case INVALID_ARGUMENT, FAILED_PRECONDITION, OUT_OF_RANGE -> CheckoutProblem.unprocessable("CARD_HOST_REJECTED");
                default -> CheckoutProblem.unavailable("CARD_HOST_UNAVAILABLE");
            };
        }
    }
    @Override public byte[] findRefund(byte[] request) {
        try { return channels.within(client()).lookupRefund(LookupRefundRequest.parseFrom(request)).toByteArray(); }
        catch (InvalidProtocolBufferException impossible) { throw CheckoutProblem.invalid("INVALID_REFUND"); }
        catch (StatusRuntimeException error) {
            LOG.warn("Refund is still unknown: {}", error.getStatus().getCode());
            throw CheckoutProblem.unavailable("CARD_HOST_UNAVAILABLE");
        }
    }
    private CardHostGrpc.CardHostBlockingStub client() { return CardHostGrpc.newBlockingStub(channels.cardHost); }
}
