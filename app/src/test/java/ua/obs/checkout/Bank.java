package ua.obs.checkout;

import io.grpc.BindableService;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import ua.obs.acquiring.api.v1.*;
import ua.obs.checkout.api.v1.*;
import ua.obs.checkout.api.v1.SavedCard;

/** The bank's card host and 3-D Secure server, and obs-acquiring-service. A null answer is a lost connection. */
final class Bank {
    static final List<AuthenticateRequest> AUTHENTICATIONS = new CopyOnWriteArrayList<>();
    static final List<AuthorizeRequest> CHARGES = new CopyOnWriteArrayList<>();
    static final List<SubmitRefundRequest> REFUNDS = new CopyOnWriteArrayList<>();
    static final List<ReportPaymentRequest> REPORTS = new CopyOnWriteArrayList<>();
    static volatile Function<PrepareRequest, PrepareResponse> prepare;
    static volatile Function<AuthenticateRequest, AuthenticateResponse> authenticate;
    static volatile Function<GetResultRequest, GetResultResponse> result;
    static volatile Function<AuthorizeRequest, AuthorizationResult> authorize;
    static volatile Function<FindAuthorizationRequest, AuthorizationResult> find;
    static volatile Function<SubmitRefundRequest, SubmitRefundResponse> refund;
    static volatile Function<LookupRefundRequest, LookupRefundResponse> refundLookup;
    static final List<OpenWalletRequest> WALLETS = new CopyOnWriteArrayList<>();
    static final List<String> FORGOTTEN = new CopyOnWriteArrayList<>();
    static volatile OpenWalletResponse wallet;
    static volatile boolean forgetDown;
    static volatile boolean acquiringDown;
    private Bank() { }

    static void reset() {
        AUTHENTICATIONS.clear(); CHARGES.clear(); REFUNDS.clear(); REPORTS.clear(); WALLETS.clear(); FORGOTTEN.clear(); acquiringDown = false; forgetDown = false; wallet = opened(true);
        prepare = null;
        authenticate = request -> AuthenticateResponse.newBuilder().setTransactionId("T-" + request.getAttemptId()).setAuthentication(secure("Y")).build();
        result = request -> GetResultResponse.newBuilder().setAuthentication(secure("Y")).build();
        authorize = request -> request.getSaveCard() ? kept() : approved(); find = request -> approved();
        refund = request -> SubmitRefundResponse.newBuilder().setAccepted(true).setProcessingRefundId("RF-1").build();
    }
    static Authentication secure(String status) {
        var value = Authentication.newBuilder().setVersion("2.2.0").setStatus(status);
        return "YA".contains(status) ? value.setEci("05").setAuthenticationValue("AAABBEg0VhI0VniQEjRWAAAAAAA=").build() : value.build();
    }
    static PrepareResponse method(PrepareRequest request) {
        return PrepareResponse.newBuilder().setTransactionId("T-" + request.getAttemptId()).setMethodUrl("https://acs.issuer.test/method").setMethodData("eyJtZXRob2QiOjF9").build();
    }
    static AuthenticateResponse challenge(AuthenticateRequest request) {
        return AuthenticateResponse.newBuilder().setTransactionId("T-" + request.getAttemptId()).setAuthentication(secure("C")).setAcsUrl("https://acs.issuer.test/challenge").setCreq("eyJ0ZXN0IjoxfQ").build();
    }
    static AuthorizationResult approved() { return AuthorizationResult.newBuilder().setOutcome(AuthorizationOutcome.AUTHORIZATION_OUTCOME_APPROVED).setAuthorizationCode("A1B2C3").setRrn("123456789012").build(); }
    static AuthorizationResult kept() { return approved().toBuilder().setSavedCard(SavedCard.newBuilder().setToken("bank-token-77").setExpiry("2812")).build(); }
    static OpenWalletResponse opened(boolean authenticated) { return OpenWalletResponse.newBuilder().setToken("wallet-token-1").setMaskedNumber("555555******4444").setScheme("MASTERCARD").setAuthenticated(authenticated).build(); }
    static AuthorizationResult declined(String code) { return AuthorizationResult.newBuilder().setOutcome(AuthorizationOutcome.AUTHORIZATION_OUTCOME_DECLINED).setDeclineCode(code).build(); }

    static List<BindableService> services() {
        return List.of(new ThreeDSecureServerGrpc.ThreeDSecureServerImplBase() {
            @Override public void prepare(PrepareRequest r, StreamObserver<PrepareResponse> o) { if (prepare == null) super.prepare(r, o); else answer(o, prepare.apply(r)); }
            @Override public void authenticate(AuthenticateRequest r, StreamObserver<AuthenticateResponse> o) { AUTHENTICATIONS.add(r); answer(o, authenticate.apply(r)); }
            @Override public void getResult(GetResultRequest r, StreamObserver<GetResultResponse> o) { answer(o, result.apply(r)); }
        }, new CardHostGrpc.CardHostImplBase() {
            @Override public void authorize(AuthorizeRequest r, StreamObserver<AuthorizationResult> o) { CHARGES.add(r); answer(o, authorize.apply(r)); }
            @Override public void findAuthorization(FindAuthorizationRequest r, StreamObserver<AuthorizationResult> o) { answer(o, find.apply(r)); }
            @Override public void openWallet(OpenWalletRequest r, StreamObserver<OpenWalletResponse> o) { WALLETS.add(r); answer(o, wallet); }
            @Override public void forgetCard(ForgetCardRequest r, StreamObserver<ForgetCardResponse> o) { if (!forgetDown) FORGOTTEN.add(r.getToken()); answer(o, forgetDown ? null : ForgetCardResponse.getDefaultInstance()); }
            @Override public void submitRefund(SubmitRefundRequest r, StreamObserver<SubmitRefundResponse> o) { REFUNDS.add(r); answer(o, refund.apply(r)); }
            @Override public void lookupRefund(LookupRefundRequest r, StreamObserver<LookupRefundResponse> o) { answer(o, refundLookup.apply(r)); }
        }, new AcquiringEventServiceGrpc.AcquiringEventServiceImplBase() {
            @Override public void reportPayment(ReportPaymentRequest r, StreamObserver<ReportPaymentResponse> o) {
                if (!acquiringDown) REPORTS.add(r);
                answer(o, acquiringDown ? null : ReportPaymentResponse.newBuilder().setPaymentId(r.getPaymentId()).setVersion(r.getVersion()).build());
            }
        });
    }
    private static <T> void answer(StreamObserver<T> observer, T value) {
        if (value == null) { observer.onError(Status.UNAVAILABLE.asRuntimeException()); return; }
        observer.onNext(value); observer.onCompleted();
    }
}
