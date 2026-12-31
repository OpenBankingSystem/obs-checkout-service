package ua.obs.checkout.infrastructure.clients;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ua.obs.checkout.api.v1.*;
import ua.obs.checkout.application.ThreeDSecure;
import ua.obs.checkout.domain.Attempt;
import ua.obs.checkout.domain.Authentication;
import ua.obs.checkout.domain.Browser;
import ua.obs.checkout.domain.Funding;
import ua.obs.checkout.domain.CheckoutProblem;
import ua.obs.checkout.domain.Order;
import ua.obs.checkout.domain.Texts;

@Component
class GrpcThreeDSecure implements ThreeDSecure {
    private static final Logger LOG = LoggerFactory.getLogger(GrpcThreeDSecure.class);
    private final Channels channels;
    GrpcThreeDSecure(Channels channels) { this.channels = channels; }

    @Override public Prepared prepare(UUID attemptId, Funding card, String notificationUrl) {
        try {
            var response = channels.within(client()).prepare(PrepareRequest.newBuilder().setAttemptId(attemptId.toString()).setCard(Wire.card(card)).setMethodNotificationUrl(notificationUrl).build());
            var id = response.getTransactionId().isEmpty() ? null : response.getTransactionId();
            if (id != null && !Texts.token(id, 128)) throw CheckoutProblem.unavailable("INVALID_THREE_D_SECURE_RESPONSE");
            // The method only helps the issuer; a payment is not lost because of a broken address.
            boolean usable = id != null && Texts.https(response.getMethodUrl(), 2048) && response.getMethodData().matches("[A-Za-z0-9_=-]{1,4096}");
            return new Prepared(id, usable ? new Attempt.Method(id, response.getMethodUrl(), response.getMethodData()) : null);
        } catch (StatusRuntimeException error) {
            if (error.getStatus().getCode() == Status.Code.UNIMPLEMENTED) return new Prepared(null, null);
            throw unavailable(error);
        }
    }
    @Override public Started authenticate(UUID attemptId, Funding card, Order order, Browser b, String notificationUrl, String transactionId, Completion method) {
        var request = AuthenticateRequest.newBuilder().setAttemptId(attemptId.toString()).setCard(Wire.card(card)).setMerchant(Wire.merchant(order)).setAmountMinor(order.amountMinor()).setCurrency(order.currency())
                .setBrowser(ua.obs.checkout.api.v1.Browser.newBuilder().setAcceptHeader(b.acceptHeader()).setUserAgent(b.userAgent()).setIpAddress(b.ipAddress()).setLanguage(b.language()).setColorDepth(b.colorDepth())
                        .setScreenWidth(b.screenWidth()).setScreenHeight(b.screenHeight()).setTimeZoneOffset(b.timeZoneOffset())).setNotificationUrl(notificationUrl)
                .setTransactionId(transactionId == null ? "" : transactionId).setMethodCompletion(MethodCompletion.valueOf("METHOD_COMPLETION_" + method)).build();
        try {
            var response = channels.within(client()).authenticate(request);
            if (!Texts.token(response.getTransactionId(), 128) || transactionId != null && !transactionId.equals(response.getTransactionId()))
                throw CheckoutProblem.unavailable("INVALID_THREE_D_SECURE_RESPONSE");
            var result = response.hasAuthentication() ? authentication(response.getAuthentication()) : null;
            if (result == null || !result.challenge()) {
                if (response.hasAcsUrl() || response.hasCreq()) throw CheckoutProblem.unavailable("INVALID_THREE_D_SECURE_RESPONSE");
                return new Started(response.getTransactionId(), result, null);
            }
            if (!Texts.https(response.getAcsUrl(), 2048) || !response.getCreq().matches("[A-Za-z0-9_=-]{1,8192}")) throw CheckoutProblem.unavailable("INVALID_THREE_D_SECURE_RESPONSE");
            return new Started(response.getTransactionId(), result, new Attempt.Challenge(response.getTransactionId(), response.getAcsUrl(), response.getCreq()));
        } catch (StatusRuntimeException error) { throw unavailable(error); }
    }
    @Override public Optional<Authentication> result(String transactionId) {
        try {
            var response = channels.within(client()).getResult(GetResultRequest.newBuilder().setTransactionId(transactionId).build());
            return response.hasAuthentication() ? Optional.of(authentication(response.getAuthentication())) : Optional.empty();
        } catch (StatusRuntimeException error) { throw unavailable(error); }
    }
    private static CheckoutProblem unavailable(StatusRuntimeException error) {
        LOG.warn("3-D Secure server failed: {}", error.getStatus().getCode());
        return switch (error.getStatus().getCode()) {
            case UNAVAILABLE, DEADLINE_EXCEEDED -> CheckoutProblem.unavailable("THREE_D_SECURE_UNAVAILABLE");
            default -> CheckoutProblem.unavailable("INVALID_THREE_D_SECURE_RESPONSE");
        };
    }
    private static Authentication authentication(ua.obs.checkout.api.v1.Authentication a) {
        return new Authentication(a.getVersion(), a.getStatus(), a.hasEci() ? a.getEci() : null, a.hasAuthenticationValue() ? a.getAuthenticationValue() : null, a.hasDirectoryServerTransactionId() ? a.getDirectoryServerTransactionId() : null);
    }
    private ThreeDSecureServerGrpc.ThreeDSecureServerBlockingStub client() { return ThreeDSecureServerGrpc.newBlockingStub(channels.threeDSecure); }
}
