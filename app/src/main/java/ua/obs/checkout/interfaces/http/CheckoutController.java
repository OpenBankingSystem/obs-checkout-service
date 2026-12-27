package ua.obs.checkout.interfaces.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.YearMonth;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import ua.obs.checkout.application.AppleSessions;
import ua.obs.checkout.application.CardHost;
import ua.obs.checkout.application.CheckoutProperties;
import ua.obs.checkout.application.Checkouts;
import ua.obs.checkout.application.Checkouts.Step;
import ua.obs.checkout.application.SavedCards;
import ua.obs.checkout.application.WalletProperties;
import ua.obs.checkout.domain.*;

/** Called only by the page of this service. JSON and no CORS keep other sites from posting here. */
@RestController
@RequestMapping(path = "/pay/{token}")
class CheckoutController {
    private static final String COOKIE = "__Secure-obs-card";
    record BrowserForm(String language, int colorDepth, int screenWidth, int screenHeight, int timeZoneOffset) { }
    /** expiry is MM/YY. save is absent in a page opened before cards could be saved. Never printed: Spring may write a request body to its debug log. */
    record CardForm(String number, String expiry, String cvv, Boolean save, BrowserForm browser) { @Override public String toString() { return "CardForm"; } }
    record SavedForm(UUID cardId, boolean consent, BrowserForm browser) { }
    /** token: what the wallet gave to the page, untouched. */
    record WalletForm(CardHost.Wallet wallet, String token, BrowserForm browser) { @Override public String toString() { return "WalletForm"; } }
    record Kept(UUID id, String maskedNumber, String scheme, String expiry) { }
    /** Public identifiers for the script of Google. */
    record Google(String environment, String gateway, String gatewayMerchantId, String merchantId) { }
    @JsonInclude(JsonInclude.Include.NON_NULL) record Wallets(Google google, Boolean apple, List<String> schemes) { }
    record MethodForm(BrowserForm browser, boolean methodCompleted) { }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record State(Step step, String merchant, String orderId, String description, String amount, String currency, String declineCode, String maskedNumber, String methodUrl, String methodData, String acsUrl, String creq, String returnUrl, Boolean customer, Boolean recurring, List<Kept> cards,
            Wallets wallets) {
        static State of(Checkouts.View view) { return of(view, null, null); }
        static State of(Checkouts.View view, List<Kept> cards, Wallets wallets) {
            var order = view.session().order(); var attempt = view.attempt(); var method = view.step() == Step.METHOD ? attempt.method() : null; var challenge = view.step() == Step.CHALLENGE ? attempt.challenge() : null;
            return new State(view.step(), order.merchantName(), order.orderId(), order.description(), BigDecimal.valueOf(order.amountMinor(), Currency.getInstance(order.currency()).getDefaultFractionDigits()).toPlainString(), order.currency(),
                    attempt == null || view.step() == Step.PAID ? null : attempt.declineCode(), attempt == null ? null : attempt.maskedNumber(), method == null ? null : method.url(), method == null ? null : method.data(), challenge == null ? null : challenge.acsUrl(), challenge == null ? null : challenge.creq(), order.returnUrl(),
                    order.customerId() != null, order.kind() == Order.Kind.RECURRING, cards, wallets);
        }
    }
    private final Checkouts checkouts;
    private final SavedCards cards;
    private final AppleSessions apple;
    private final WalletProperties wallets;
    private final List<String> walletSchemes;
    CheckoutController(Checkouts checkouts, SavedCards cards, AppleSessions apple, WalletProperties wallets, CheckoutProperties settings) {
        this.checkouts = checkouts; this.cards = cards; this.apple = apple; this.wallets = wallets; walletSchemes = settings.schemes().stream().filter(scheme -> !scheme.equals("PROSTIR")).sorted().toList();
    }

    @GetMapping("/state") State state(@PathVariable String token) {
        var view = checkouts.view(token); var order = view.session().order();
        if (view.step() != Step.OPEN) return State.of(view);
        var kept = order.customerId() == null ? List.<Kept>of() : cards.list(order.processingMerchantId(), order.customerId()).stream().map(card -> new Kept(card.id(), card.maskedNumber(), card.scheme(), card.expiry().substring(2) + "/" + card.expiry().substring(0, 2))).toList();
        var google = wallets.google(); boolean offered = order.kind() == Order.Kind.ONCE && !walletSchemes.isEmpty() && (google.enabled() || wallets.apple().enabled());
        return State.of(view, kept, offered ? new Wallets(google.enabled() ? new Google(google.production() ? "PRODUCTION" : "TEST", google.gateway(), google.gatewayMerchantId(), google.merchantId()) : null, wallets.apple().enabled(), walletSchemes) : null);
    }

    @PostMapping(path = "/card", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<State> card(@PathVariable String token, @RequestBody CardForm form, HttpServletRequest request) {
        return answer(token, checkouts.pay(token, new Card(form.number(), expiry(form.expiry()), form.cvv()), Boolean.TRUE.equals(form.save()), browser(form.browser(), request)));
    }
    @PostMapping(path = "/saved", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<State> saved(@PathVariable String token, @RequestBody SavedForm form, HttpServletRequest request) {
        if (form.cardId() == null) throw CheckoutProblem.notFound("CARD_NOT_FOUND");
        return answer(token, checkouts.paySaved(token, form.cardId(), form.consent(), browser(form.browser(), request)));
    }
    @PostMapping(path = "/wallet", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<State> wallet(@PathVariable String token, @RequestBody WalletForm form, HttpServletRequest request) {
        boolean enabled = form.wallet() != null && switch (form.wallet()) { case APPLE_PAY -> wallets.apple().enabled(); case GOOGLE_PAY -> wallets.google().enabled(); };
        if (!enabled) throw CheckoutProblem.unprocessable("WALLET_NOT_ALLOWED");
        if (form.token() == null || form.token().isBlank() || form.token().length() > 16_384) throw CheckoutProblem.invalid("INVALID_WALLET_TOKEN");
        return answer(token, checkouts.payWallet(token, form.wallet(), form.token(), browser(form.browser(), request)));
    }
    @PostMapping(path = "/apple-session", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    String appleSession(@PathVariable String token) {
        var view = checkouts.view(token);
        if (view.step() != Step.OPEN || view.session().order().kind() != Order.Kind.ONCE) throw CheckoutProblem.conflict("PAYMENT_CLOSED");
        return apple.start(view.session().order().merchantName());
    }
    @PostMapping(path = "/authenticate", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<State> authenticate(@PathVariable String token, @CookieValue(name = COOKIE, required = false) String secret, @RequestBody MethodForm form, HttpServletRequest request) {
        return answer(token, checkouts.authenticate(token, secret, browser(form.browser(), request), form.methodCompleted()));
    }
    @PostMapping(path = "/complete", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<State> complete(@PathVariable String token, @CookieValue(name = COOKIE, required = false) String secret) { return finished(token, checkouts.complete(token, secret)); }
    @PostMapping(path = "/abandon", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<State> abandon(@PathVariable String token) { return finished(token, checkouts.abandon(token)); }

    private static ResponseEntity<State> answer(String token, Checkouts.Paid paid) {
        if (paid.browserSecret() == null) return finished(token, paid.view());
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie(token, paid.browserSecret(), Duration.ofMinutes(10))).body(State.of(paid.view()));
    }
    private static Browser browser(BrowserForm form, HttpServletRequest request) {
        if (form == null) throw CheckoutProblem.invalid("INVALID_BROWSER");
        return new Browser(header(request, HttpHeaders.ACCEPT), header(request, HttpHeaders.USER_AGENT), request.getRemoteAddr(), form.language(), form.colorDepth(), form.screenWidth(), form.screenHeight(), form.timeZoneOffset());
    }
    private static ResponseEntity<State> finished(String token, Checkouts.View view) {
        var answer = ResponseEntity.ok();
        if (view.step() != Step.CHALLENGE && view.step() != Step.METHOD) answer.header(HttpHeaders.SET_COOKIE, cookie(token, "", Duration.ZERO));
        return answer.body(State.of(view));
    }
    private static String cookie(String token, String value, Duration age) {
        return ResponseCookie.from(COOKIE, value).secure(true).httpOnly(true).sameSite("Strict").path("/pay/" + token).maxAge(age).build().toString();
    }
    private static YearMonth expiry(String value) {
        if (value == null || !value.matches("[0-9]{2}/[0-9]{2}")) throw CheckoutProblem.invalid("INVALID_CARD_EXPIRY");
        try { return YearMonth.of(2000 + Integer.parseInt(value.substring(3)), Integer.parseInt(value.substring(0, 2))); } catch (DateTimeException wrong) { throw CheckoutProblem.invalid("INVALID_CARD_EXPIRY"); }
    }
    private static String header(HttpServletRequest request, String name) { var value = request.getHeader(name); return value == null ? "" : value; }
}
