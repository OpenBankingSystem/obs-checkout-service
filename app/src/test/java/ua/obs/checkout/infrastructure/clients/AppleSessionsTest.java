package ua.obs.checkout.infrastructure.clients;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.checkout.application.CheckoutProperties;
import ua.obs.checkout.application.WalletProperties;
import ua.obs.checkout.domain.CheckoutProblem;

class AppleSessionsTest {
    private static final CheckoutProperties SETTINGS = new CheckoutProperties("https://pay.bank.test:8443", Set.of("VISA"), 5, 30, false);

    @Test void asksForASessionOfItsOwnDomain() throws Exception {
        var asked = new AtomicReference<String>(); var answer = new AtomicReference<>("200 {\"session\":1}");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            asked.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            var body = answer.get().substring(4).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(Integer.parseInt(answer.get().substring(0, 3)), body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        server.start();
        var sessions = new HttpAppleSessions(HttpClient.newHttpClient(), URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), "merchant.test", "pay.bank.test", new JsonMapper());
        try {
            assertThat(sessions.start("К".repeat(100))).isEqualTo("{\"session\":1}");
            var request = new JsonMapper().readTree(asked.get());
            assertThat(request.path("initiativeContext").stringValue()).isEqualTo("pay.bank.test"); assertThat(request.path("initiative").stringValue()).isEqualTo("web"); assertThat(request.path("displayName").stringValue()).hasSize(64);
            for (var bad : new String[] {"417 {\"reason\":1}", "200 [1]", "200 <html>", "200 {\"x\":\"" + "a".repeat(70_000) + "\"}", "302 {}"}) {
                answer.set(bad); assertThatThrownBy(() -> sessions.start("Крамниця")).as(bad.substring(0, 3)).isInstanceOf(CheckoutProblem.class).hasMessage("APPLE_PAY_UNAVAILABLE");
            }
        } finally { sessions.destroy(); server.stop(0); }
    }
    @Test void isConfiguredCompletelyOrNotAtAll(@TempDir Path folder) throws Exception {
        var none = new WalletProperties(new WalletProperties.Apple("", "", "", "", false), new WalletProperties.Google("", "", "", false));
        assertThat(none.google().enabled()).isFalse();
        assertThatThrownBy(() -> new HttpAppleSessions(none, SETTINGS, new JsonMapper()).start("X")).hasMessage("WALLET_NOT_ALLOWED");
        assertThatThrownBy(() -> new WalletProperties.Apple("merchant.test", "", "", "", false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WalletProperties.Google("bank", "id", "", true)).hasMessageContaining("production");
        var broken = Files.writeString(folder.resolve("broken.pem"), "nothing").toString();
        assertThatThrownBy(() -> new HttpAppleSessions(new WalletProperties(new WalletProperties.Apple("merchant.test", broken, broken, broken, true), none.google()), SETTINGS, new JsonMapper())).as("a wrong certificate stops the start").isInstanceOf(RuntimeException.class);
    }
}
