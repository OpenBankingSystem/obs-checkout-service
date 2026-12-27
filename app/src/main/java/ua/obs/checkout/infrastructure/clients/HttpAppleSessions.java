package ua.obs.checkout.infrastructure.clients;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.pem.PemSslStoreBundle;
import org.springframework.boot.ssl.pem.PemSslStoreDetails;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.checkout.application.AppleSessions;
import ua.obs.checkout.application.CheckoutProperties;
import ua.obs.checkout.application.WalletProperties;
import ua.obs.checkout.domain.CheckoutProblem;

/** The address is Apple's fixed one: the address that the browser suggests is not used. */
@Component
class HttpAppleSessions implements AppleSessions, DisposableBean {
    private static final Logger LOG = LoggerFactory.getLogger(HttpAppleSessions.class);
    private static final int MAX_ANSWER = 65_536;
    private final HttpClient http;
    private final URI address;
    private final String merchantId, domain;
    private final JsonMapper json;

    @Autowired HttpAppleSessions(WalletProperties wallets, CheckoutProperties settings, JsonMapper json) {
        this(wallets.apple().enabled() ? client(wallets.apple()) : null, URI.create("https://apple-pay-gateway" + (wallets.apple().sandbox() ? "-cert" : "") + ".apple.com/paymentservices/paymentSession"), wallets.apple().merchantId(),
                URI.create(settings.publicUrl()).getHost(), json);
    }
    HttpAppleSessions(HttpClient http, URI address, String merchantId, String domain, JsonMapper json) { this.http = http; this.address = address; this.merchantId = merchantId; this.domain = domain; this.json = json; }

    private static HttpClient client(WalletProperties.Apple apple) {
        var identity = PemSslStoreDetails.forCertificate("file:" + apple.certificate()).withPrivateKey("file:" + apple.privateKey());
        // The usual public authorities are trusted, and the name of the server is checked.
        return HttpClient.newBuilder().sslContext(SslBundle.of(new PemSslStoreBundle(identity, null)).createSslContext()).followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();
    }
    @Override public String start(String displayName) {
        if (http == null) throw CheckoutProblem.unprocessable("WALLET_NOT_ALLOWED");
        try {
            var name = displayName.length() > 64 ? displayName.substring(0, 64) : displayName;
            var request = HttpRequest.newBuilder(address).timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(Map.of("merchantIdentifier", merchantId, "displayName", name, "initiative", "web", "initiativeContext", domain)))).build();
            var response = http.send(request, HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), MAX_ANSWER));
            if (response.statusCode() == 200 && json.readTree(response.body()).isObject()) return new String(response.body(), StandardCharsets.UTF_8);
            LOG.warn("Apple Pay session is refused: {}", response.statusCode());
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        catch (Exception failure) { LOG.warn("Apple Pay session failed: {}", failure.getClass().getSimpleName()); }
        throw CheckoutProblem.unavailable("APPLE_PAY_UNAVAILABLE");
    }
    @Override public void destroy() { if (http != null) http.close(); }
}
