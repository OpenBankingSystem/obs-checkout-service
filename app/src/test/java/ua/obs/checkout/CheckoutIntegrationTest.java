package ua.obs.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.ByteString;
import com.google.protobuf.Timestamp;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.NettyServerBuilder;
import io.netty.handler.ssl.ClientAuth;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.grpc.server.lifecycle.GrpcServerLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.acquiring.api.v1.*;
import ua.obs.checkout.api.v1.*;
import ua.obs.checkout.application.Checkouts;
import ua.obs.checkout.application.AppleSessions;
import ua.obs.checkout.application.Reports;
import ua.obs.checkout.application.SavedCards;

/** Real PostgreSQL, HTTPS and mTLS; the bank and obs-acquiring-service are controlled stand-ins. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
class CheckoutIntegrationTest {
    private static final Instant NOON = Instant.parse("2026-12-23T10:00:00Z");
    private static final String VISA = "4444333322221111", MASTERCARD = "5555555555554444", CVV = "739";
    private static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-alpine");
    private static final TlsTestMaterial tls;
    private static final Server bank;
    private static final HttpClient http;
    private static volatile Instant now = NOON;
    static {
        try {
            tls = new TlsTestMaterial(); postgres.start(); Bank.reset();
            var server = NettyServerBuilder.forPort(0).sslContext(GrpcSslContexts.forServer(tls.connector.certificate().toFile(), tls.connector.key().toFile()).trustManager(tls.caCertificate.toFile()).clientAuth(ClientAuth.REQUIRE).build());
            Bank.services().forEach(server::addService);
            bank = server.build().start();
            http = HttpClient.newBuilder().sslContext(trusting()).build();
        } catch (Exception failure) { throw new ExceptionInInitializerError(failure); }
    }
    private static SSLContext trusting() throws Exception {
        var store = KeyStore.getInstance(KeyStore.getDefaultType()); store.load(null);
        try (var in = Files.newInputStream(tls.caCertificate)) { store.setCertificateEntry("ca", CertificateFactory.getInstance("X.509").generateCertificate(in)); }
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); trust.init(store);
        var context = SSLContext.getInstance("TLS"); context.init(null, trust.getTrustManagers(), null);
        return context;
    }
    @TestConfiguration static class Controlled {
        @Bean @Primary Clock testClock() {
            return new Clock() {
                @Override public ZoneId getZone() { return ZoneOffset.UTC; }
                @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
                @Override public Instant instant() { return now; }
            };
        }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl); registry.add("spring.datasource.username", postgres::getUsername); registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.grpc.server.port", () -> 0); registry.add("management.server.port", () -> 0); registry.add("checkout.jobs.enabled", () -> false);
        registry.add("checkout.grpc.acquiring", () -> "spiffe://obs.test/acquiring"); registry.add("checkout.grpc.card-hosts", () -> "spiffe://obs.test/bank-connector");
        registry.add("checkout.keys.link", () -> Base64.getEncoder().encodeToString(new byte[32])); registry.add("checkout.keys.card", () -> { var key = new byte[32]; key[0] = 1; return Base64.getEncoder().encodeToString(key); });
        registry.add("checkout.settings.public-url", () -> "https://pay.bank.test"); registry.add("checkout.settings.attempts", () -> 3); registry.add("checkout.settings.attempts-per-address", () -> 8);
        for (var name : List.of("acquiring", "card-host", "three-d-secure")) registry.add("checkout.dependencies." + name, () -> "localhost:" + bank.getPort());
        registry.add("checkout.dependencies.certificate", () -> tls.authorized.certificate().toString()); registry.add("checkout.dependencies.private-key", () -> tls.authorized.key().toString()); registry.add("checkout.dependencies.ca", () -> tls.caCertificate.toString());
        registry.add("checkout.wallets.google.gateway", () -> "example"); registry.add("checkout.wallets.google.gateway-merchant-id", () -> "exampleGatewayMerchantId");
        registry.add("checkout.wallets.apple.merchant-id", () -> "merchant.test"); registry.add("checkout.wallets.apple.certificate", () -> tls.acquiring.certificate().toString()); registry.add("checkout.wallets.apple.private-key", () -> tls.acquiring.key().toString());
        registry.add("checkout.wallets.apple.domain-association", () -> tls.caCertificate.toString());
        for (var bundle : List.of("grpc-server", "page")) {
            registry.add("spring.ssl.bundle.pem." + bundle + ".keystore.certificate", () -> tls.authorized.certificate().toString()); registry.add("spring.ssl.bundle.pem." + bundle + ".keystore.private-key", () -> tls.authorized.key().toString());
        }
        registry.add("spring.ssl.bundle.pem.grpc-server.truststore.certificate", () -> tls.caCertificate.toString());
    }
    @Autowired JdbcTemplate sql;
    @Autowired Checkouts checkouts;
    @Autowired Reports reports;
    @Autowired ua.obs.checkout.application.PendingCards pendingCards;
    @Autowired SavedCards savedCards;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean ua.obs.checkout.application.CheckoutProperties settings;
    @org.springframework.test.context.bean.override.mockito.MockitoBean AppleSessions apple;
    @Autowired GrpcServerLifecycle grpc;
    @Value("${local.server.port}") int port;
    @Value("${local.management.port}") int management;
    private static final JsonMapper json = new JsonMapper();
    private final List<ManagedChannel> channels = new ArrayList<>();

    @BeforeEach void reset() { pendingCards.clear(); sql.execute("TRUNCATE checkout.sessions CASCADE"); Bank.reset(); now = NOON; }
    @AfterEach void closeChannels() { channels.forEach(ManagedChannel::shutdownNow); channels.clear(); }
    @AfterAll static void close() { bank.shutdownNow(); postgres.stop(); http.close(); }

    @Test void chargesACardConfirmedWithoutAChallenge(CapturedOutput output) throws Exception {
        var request = order(); var opened = acquiring().openCheckout(request);
        assertThat(acquiring().openCheckout(request)).as("the same payment has one page").isEqualTo(opened);
        assertStatus(Status.Code.FAILED_PRECONDITION, () -> acquiring().openCheckout(request.toBuilder().setAmountMinor(1).build()));
        var page = page(opened);
        assertThat(opened.getCheckoutUrl()).isEqualTo("https://pay.bank.test" + page);
        assertThat(sql.queryForObject("SELECT row_to_json(s)::text FROM checkout.sessions s", String.class)).as("the link itself is not stored").doesNotContain(page.substring(5));
        var shown = state(page);
        assertThat(shown.path("step").stringValue()).isEqualTo("OPEN"); assertThat(shown.path("merchant").stringValue()).isEqualTo("Крамниця"); assertThat(shown.path("amount").stringValue()).isEqualTo("100.50");

        var paid = ok(pay(page, VISA));
        assertThat(paid.path("step").stringValue()).isEqualTo("PAID");
        assertThat(Bank.CHARGES).singleElement().satisfies(charge -> {
            assertThat(charge.getCard().getNumber()).isEqualTo(VISA); assertThat(charge.getCard().getExpiry()).isEqualTo("2812"); assertThat(charge.getCvv()).isEqualTo(CVV); assertThat(charge.getAuthentication().getAuthenticationValue()).isNotEmpty();
            assertThat(charge.getProcessingPaymentId()).isEqualTo(opened.getProcessingPaymentId());
        });
        assertThat(Bank.AUTHENTICATIONS.getFirst().getBrowser().getIpAddress()).isNotEmpty();
        assertThat(error(pay(page, VISA))).isEqualTo("409 PAYMENT_ALREADY_PAID");

        Bank.acquiringDown = true; assertThat(reports.deliverNext()).isTrue(); assertThat(reports.deliverNext()).isFalse();
        Bank.acquiringDown = false; now = NOON.plusSeconds(3); assertThat(reports.deliverNext()).isTrue(); assertThat(reports.deliverNext()).isFalse();
        assertThat(Bank.REPORTS).singleElement().satisfies(report -> {
            assertThat(report.getState()).isEqualTo(PaymentState.PAYMENT_STATE_PAID); assertThat(report.getPaymentId()).isEqualTo(request.getPaymentId()); assertThat(report.getVersion()).isEqualTo(1);
            assertThat(report.getCard().getMaskedNumber()).isEqualTo("444433******1111"); assertThat(report.getThreeDSecure().getStatus()).isEqualTo("Y"); assertThat(report.getOccurredAt().getSeconds()).isEqualTo(NOON.getEpochSecond());
        });
        assertNoCardAnywhere(output);
    }

    @Test void waitsForTheChallengeOfTheIssuer(CapturedOutput output) throws Exception {
        Bank.authenticate = Bank::challenge; Bank.result = request -> GetResultResponse.getDefaultInstance();
        var page = page(acquiring().openCheckout(order())); var first = pay(page, VISA); var waiting = ok(first);
        assertThat(waiting.path("step").stringValue()).isEqualTo("CHALLENGE"); assertThat(waiting.path("acsUrl").stringValue()).isEqualTo("https://acs.issuer.test/challenge");
        var cookie = first.headers().firstValue("Set-Cookie").orElseThrow();
        assertThat(cookie).contains("Secure", "HttpOnly", "SameSite=Strict", "Path=" + page);
        var secret = cookie.substring(0, cookie.indexOf(';'));
        assertThat(sql.queryForObject("SELECT length(sealed) FROM checkout.attempts", Integer.class)).isNull();
        assertThatThrownBy(() -> sql.update("UPDATE checkout.attempts SET sealed = decode('00', 'hex')"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(error(pay(page, MASTERCARD))).isEqualTo("409 PAYMENT_IN_PROGRESS");
        assertThat(ok(post(page + "/complete", "{}", secret)).path("step").stringValue()).as("the buyer came back too early").isEqualTo("CHALLENGE");

        Bank.result = request -> GetResultResponse.newBuilder().setAuthentication(Bank.secure("Y")).build();
        assertThat(error(post(page + "/complete", "{}", null))).isEqualTo("403 ANOTHER_BROWSER");
        assertThat(error(post(page + "/complete", "{}", "__Secure-obs-card=" + "A".repeat(43)))).isEqualTo("403 ANOTHER_BROWSER");
        assertThat(Bank.CHARGES).isEmpty();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<Integer> complete = () -> post(page + "/complete", "{}", secret).statusCode();
            assertThat(workers.invokeAll(List.of(complete, complete, complete, complete)).stream().map(Future::resultNow)).containsOnly(200);
        }
        assertThat(Bank.CHARGES).as("parallel returns charge once").singleElement().satisfies(charge -> { assertThat(charge.getCard().getNumber()).isEqualTo(VISA); assertThat(charge.getCvv()).isEqualTo(CVV); });
        assertThat(state(page).path("step").stringValue()).isEqualTo("PAID");
        assertThat(sql.queryForObject("SELECT count(*) FROM checkout.attempts WHERE sealed IS NOT NULL OR creq IS NOT NULL", Integer.class)).isZero();
        assertNoCardAnywhere(output);
    }

    @Test void letsTheIssuerLookAtTheBrowserFirst(CapturedOutput output) throws Exception {
        Bank.prepare = Bank::method;
        var page = page(acquiring().openCheckout(order())); var first = pay(page, VISA); var waiting = ok(first); var secret = secret(first);
        assertThat(waiting.path("step").stringValue()).isEqualTo("METHOD"); assertThat(waiting.path("methodUrl").stringValue()).isEqualTo("https://acs.issuer.test/method"); assertThat(waiting.path("methodData").stringValue()).isEqualTo("eyJtZXRob2QiOjF9");
        assertThat(Bank.AUTHENTICATIONS).isEmpty(); assertNoCardAnywhere(output);
        assertThat(error(pay(page, MASTERCARD))).isEqualTo("409 PAYMENT_IN_PROGRESS");
        assertThat(error(post(page + "/authenticate", method(true), null))).isEqualTo("403 ANOTHER_BROWSER");
        assertThat(ok(post(page + "/complete", "{}", secret)).path("step").stringValue()).as("a step cannot be skipped").isEqualTo("METHOD");
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<Integer> proceed = () -> post(page + "/authenticate", method(true), secret).statusCode();
            assertThat(workers.invokeAll(List.of(proceed, proceed, proceed)).stream().map(Future::resultNow)).containsOnly(200);
        }
        assertThat(state(page).path("step").stringValue()).isEqualTo("PAID"); assertThat(Bank.CHARGES).hasSize(1);
        assertThat(Bank.AUTHENTICATIONS).singleElement().satisfies(call -> { assertThat(call.getMethodCompletion()).isEqualTo(MethodCompletion.METHOD_COMPLETION_COMPLETED); assertThat(call.getTransactionId()).isEqualTo("T-" + call.getAttemptId()); assertThat(call.getCard().getNumber()).isEqualTo(VISA); });

        Bank.authenticate = Bank::challenge;
        var next = page(acquiring().openCheckout(order())); var challenged = post(next + "/authenticate", method(false), secret(pay(next, VISA)));
        assertThat(ok(challenged).path("step").stringValue()).isEqualTo("CHALLENGE"); assertThat(Bank.AUTHENTICATIONS.getLast().getMethodCompletion()).isEqualTo(MethodCompletion.METHOD_COMPLETION_NOT_COMPLETED);
        assertThat(ok(post(next + "/complete", "{}", secret(challenged))).path("step").stringValue()).isEqualTo("PAID");

        var left = page(acquiring().openCheckout(order())); ok(pay(left, VISA)); now = NOON.plusSeconds(120); assertThat(checkouts.resolve()).isEqualTo(1);
        assertThat(state(left).path("step").stringValue()).isEqualTo("OPEN"); assertThat(sql.queryForObject("SELECT count(*) FROM checkout.attempts WHERE sealed IS NOT NULL OR method_data IS NOT NULL", Integer.class)).isZero();
        assertNoCardAnywhere(output);
    }

    @Test void aBrokenPreparationNeverChargesAndABrokenMethodDoesNotStopThePayment() throws Exception {
        Bank.prepare = request -> null;
        assertThat(ok(pay(page(acquiring().openCheckout(order())), VISA)).path("declineCode").stringValue()).isEqualTo("THREE_D_SECURE_UNAVAILABLE");
        Bank.prepare = request -> PrepareResponse.newBuilder().setTransactionId("OTHER").build();
        assertThat(ok(pay(page(acquiring().openCheckout(order())), VISA)).path("declineCode").stringValue()).as("an answer about another transaction").isEqualTo("THREE_D_SECURE_UNAVAILABLE");
        assertThat(Bank.CHARGES).isEmpty();
        Bank.prepare = request -> Bank.method(request).toBuilder().setMethodUrl("http://acs.issuer.test/method").build();
        assertThat(ok(pay(page(acquiring().openCheckout(order())), VISA)).path("step").stringValue()).isEqualTo("PAID");
        assertThat(Bank.AUTHENTICATIONS.getLast().getMethodCompletion()).isEqualTo(MethodCompletion.METHOD_COMPLETION_UNAVAILABLE);
    }

    @Test void aRetryMustMatchTheWholeOrderAndTheExistingLink() {
        var request = order().toBuilder().setExpiresAt(Timestamp.newBuilder().setSeconds(NOON.plusSeconds(60).getEpochSecond()).setNanos(123456789)).build();
        var original = acquiring().openCheckout(request);
        assertThat(acquiring().openCheckout(request)).isEqualTo(original);
        for (var changed : List.of(request.toBuilder().setMerchantName("Another shop"), request.toBuilder().setMerchantCategoryCode("5999"),
                request.toBuilder().setMerchantUrl("https://another.example"), request.toBuilder().setDescription("Another order"),
                request.toBuilder().setExpiresAt(request.getExpiresAt().toBuilder().setNanos(0)))) {
            assertStatus(Status.Code.FAILED_PRECONDITION, () -> acquiring().openCheckout(changed.build()));
        }
        sql.update("UPDATE checkout.sessions SET link_hash = repeat('a', 64)");
        assertStatus(Status.Code.FAILED_PRECONDITION, () -> acquiring().openCheckout(request));
    }

    @Test void losingTheLocalContinuationAbandonsTheAttemptWithoutAuthorizing() throws Exception {
        Bank.prepare = Bank::method;
        var page = page(acquiring().openCheckout(order()));
        var methodCookie = secret(pay(page, VISA));
        assertThat(sql.queryForObject("SELECT sealed IS NULL FROM checkout.attempts", Boolean.class)).isTrue();
        pendingCards.clear();
        assertThat(ok(post(page + "/authenticate", method(true), methodCookie)).path("step").stringValue()).isEqualTo("OPEN");
        assertThat(Bank.AUTHENTICATIONS).isEmpty();
        Bank.prepare = null;
        Bank.authenticate = Bank::challenge;
        var challengeCookie = secret(pay(page, VISA));
        pendingCards.clear();
        assertThat(ok(post(page + "/complete", "{}", challengeCookie)).path("step").stringValue()).isEqualTo("OPEN");
        assertThat(sql.queryForObject("SELECT count(*) FROM checkout.attempts WHERE state='ABANDONED' AND sealed IS NULL", Integer.class)).isEqualTo(2);
        assertThat(Bank.CHARGES).isEmpty();
        Bank.reset();
        assertThat(ok(pay(page, VISA)).path("step").stringValue()).isEqualTo("PAID");
        assertThat(Bank.CHARGES).hasSize(1);
    }

    @Test void aDifferentOriginCannotSubmitAPaymentOrReadTheCardFormAsAnIssuerReturn() throws Exception {
        var page = page(acquiring().openCheckout(order()));
        for (var foreign : List.of("https://app.bank.test", "https://pay.bank.test.example", "null")) {
            var response = send(HttpRequest.newBuilder(uri(page + "/card")).header("Origin", foreign)
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(form(VISA, "12/28", CVV))));
            assertThat(response.statusCode()).isEqualTo(403);
        }
        assertThat(Bank.CHARGES).isEmpty();
        assertThat(Bank.AUTHENTICATIONS).isEmpty();
        assertThat(send(HttpRequest.newBuilder(uri("/3ds/return")).header("Origin", "https://acs.issuer.test")
                .POST(HttpRequest.BodyPublishers.ofString("cres=x"))).statusCode()).isEqualTo(200);
        assertThat(ok(send(HttpRequest.newBuilder(uri(page + "/card")).header("Origin", "https://pay.bank.test")
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(form(VISA, "12/28", CVV))))).path("step").stringValue()).isEqualTo("PAID");
    }

    @Test void productionStartsOnlyWithSeparateCertificatesAndPrivateControlPorts() {
        var env = new org.springframework.mock.env.MockEnvironment()
                .withProperty("server.ssl.bundle", "page").withProperty("server.port", "8109")
                .withProperty("spring.grpc.server.ssl.client-auth", "REQUIRE").withProperty("spring.grpc.server.ssl.enabled", "true")
                .withProperty("spring.grpc.server.ssl.bundle", "grpc-server")
                .withProperty("management.server.address", "127.0.0.1").withProperty("management.server.port", "8119")
                .withProperty("spring.datasource.url", "jdbc:postgresql://db/checkout?sslmode=verify-full")
                .withProperty("spring.ssl.bundle.pem.page.keystore.certificate", tls.denied.certificate().toString())
                .withProperty("spring.ssl.bundle.pem.grpc-server.keystore.certificate", tls.authorized.certificate().toString())
                .withProperty("checkout.dependencies.certificate", tls.connector.certificate().toString());
        CheckoutIsolation.validate(env);
        var unsafe = Map.of("spring.grpc.server.ssl.client-auth", "OPTIONAL", "spring.grpc.server.ssl.enabled", "false",
                "management.server.address", "0.0.0.0", "management.server.port", "8109", "checkout.jobs.enabled", "false",
                "spring.datasource.url", "jdbc:postgresql://db/checkout?sslmode=verify-full&sslmode=disable",
                "spring.datasource.hikari.jdbc-url", "jdbc:postgresql://db/checkout?sslmode=require",
                "spring.ssl.bundle.pem.page.keystore.certificate", tls.authorized.certificate().toString(),
                "checkout.dependencies.certificate", tls.denied.certificate().toString(), "checkout.settings.allow-unauthenticated", "true");
        unsafe.forEach((key, value) -> {
            var original = env.getProperty(key);
            env.setProperty(key, value);
            assertThatThrownBy(() -> CheckoutIsolation.validate(env)).as(key).isInstanceOf(IllegalStateException.class);
            if (original == null) ((org.springframework.core.env.MapPropertySource) env.getPropertySources().get("mockProperties")).getSource().remove(key);
            else env.setProperty(key, original);
        });
    }

    @Test void checksRunUnlessTheDeploymentDeclaresItselfDevelopment() {
        for (var profile : List.of("", "prdo", "prod", "production,dev"))
            assertThatThrownBy(() -> new org.springframework.boot.SpringApplication(CheckoutApplication.class).run("--spring.profiles.active=" + profile,
                    "--CHECKOUT_DB_URL=jdbc:postgresql://db.example/checkout", "--CHECKOUT_ALLOW_UNAUTHENTICATED=false").close())
                    .as(profile).hasStackTraceContaining("Checkout PostgreSQL requires sslmode=verify-full");
        assertThatThrownBy(() -> new org.springframework.boot.SpringApplication(CheckoutApplication.class).run("--spring.profiles.active=",
                "--CHECKOUT_DB_URL=jdbc:postgresql://db.example/checkout?sslmode=verify-full", "--CHECKOUT_ALLOW_UNAUTHENTICATED=true").close())
                .hasStackTraceContaining("Checkout requires 3DS");
    }

    @Test void hostCannotBeGivenBothAcquiringAndReversalRoles() {
        var host = Set.of("spiffe://obs.test/host");
        assertThatThrownBy(() -> new ua.obs.checkout.interfaces.grpc.WorkloadAccessProperties(host, host)).isInstanceOf(IllegalArgumentException.class);
        for (var invalid : List.of("spiffe://obs.test/*", "spiffe://obs.test/a/../host", "gateway"))
            assertThatThrownBy(() -> new ua.obs.checkout.interfaces.grpc.WorkloadAccessProperties(host, Set.of(invalid))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void fallbackNeverOverridesBadProofOrAConflictingTransaction() throws Exception {
        org.mockito.Mockito.doReturn(true).when(settings).allowUnauthenticated();
        for (var proof : List.of(Bank.secure("Y").toBuilder().clearAuthenticationValue().build(),
                Bank.secure("A").toBuilder().setAuthenticationValue("====").build(), Bank.secure("N"), Bank.secure("R"), Bank.secure("I"), Bank.secure("C"))) {
            Bank.authenticate = request -> AuthenticateResponse.newBuilder().setTransactionId("T").setAuthentication(proof).build();
            assertThat(ok(pay(page(acquiring().openCheckout(order())), VISA)).path("step").stringValue()).isEqualTo("OPEN");
        }
        Bank.prepare = r -> PrepareResponse.newBuilder().setTransactionId("EXPECTED").build();
        Bank.authenticate = r -> AuthenticateResponse.newBuilder().setTransactionId("OTHER").setAuthentication(Bank.secure("Y")).build();
        assertThat(ok(pay(page(acquiring().openCheckout(order())), VISA)).path("step").stringValue()).isEqualTo("OPEN");
        Bank.prepare = null;
        Bank.authenticate = r -> AuthenticateResponse.getDefaultInstance();
        assertThat(ok(pay(page(acquiring().openCheckout(order())), VISA)).path("step").stringValue()).isEqualTo("OPEN");
        assertThat(Bank.CHARGES).isEmpty();
    }

    @Test void fallbackOnlyAppliesToOneTimeChargesWithoutASavedCard() throws Exception {
        org.mockito.Mockito.doReturn(true).when(settings).allowUnauthenticated();
        var id = saveForLater();
        Bank.authenticate = r -> null;
        var existing = page(acquiring().openCheckout(customer(false)));
        assertThat(ok(saved(existing, id, false)).path("step").stringValue()).isEqualTo("OPEN");
        assertThat(ok(post(existing + "/card", form(VISA, "12/28", CVV, true), null)).path("step").stringValue()).isEqualTo("OPEN");
        assertThat(Bank.CHARGES).isEmpty();
        assertThat(ok(pay(page(acquiring().openCheckout(order())), VISA)).path("step").stringValue()).isEqualTo("PAID");
        assertThat(Bank.CHARGES).hasSize(1);
    }

    @Test void lateMethodOrChallengeCannotChargeEvenBeforeTheExpiryJob() throws Exception {
        Bank.prepare = Bank::method;
        var page = page(acquiring().openCheckout(order()));
        var pending = pay(page, VISA);
        now = NOON.plusSeconds(120);
        assertThat(ok(post(page + "/authenticate", method(true), secret(pending))).path("step").stringValue()).isEqualTo("OPEN");
        assertThat(Bank.AUTHENTICATIONS).isEmpty();
        Bank.prepare = null;
        Bank.authenticate = Bank::challenge;
        var challenged = pay(page, VISA);
        now = now.plusSeconds(540);
        assertThat(ok(post(page + "/complete", "{}", secret(challenged))).path("step").stringValue()).isEqualTo("OPEN");
        var last = pay(page, VISA);
        Bank.result = request -> {
            now = NOON.plusSeconds(3600);
            return GetResultResponse.newBuilder().setAuthentication(Bank.secure("Y")).build();
        };
        assertThat(ok(post(page + "/complete", "{}", secret(last))).path("step").stringValue()).isEqualTo("CLOSED");
        assertThat(sql.queryForObject("SELECT count(*) FROM checkout.attempts WHERE sealed IS NOT NULL", Integer.class)).isZero();
        assertThat(Bank.CHARGES).isEmpty();
    }

    @Test void pageExpiryDoesNotCancelAnAuthorizationAlreadySent() throws Exception {
        Bank.authorize = r -> null;
        var page = page(acquiring().openCheckout(order()));
        assertThat(ok(pay(page, VISA)).path("step").stringValue()).isEqualTo("PROCESSING");
        now = NOON.plusSeconds(3600);
        assertThat(state(page).path("step").stringValue()).isEqualTo("PROCESSING");
        assertThat(checkouts.resolve()).isEqualTo(1);
        assertThat(state(page).path("step").stringValue()).isEqualTo("PAID");
        assertThat(Bank.CHARGES).hasSize(1);
    }

    private String saveForLater() throws Exception {
        var page = page(acquiring().openCheckout(customer(true)));
        assertThat(ok(post(page + "/card", form(VISA, "12/28", CVV, true), null)).path("step").stringValue()).isEqualTo("PAID");
        Bank.CHARGES.clear();
        return cards("client-7").getFirst().getCardId();
    }

    @Test void deletedOrExpiredCardsCannotBeCharged() throws Exception {
        var id = saveForLater();
        var page = page(acquiring().openCheckout(customer(false)));
        sql.update("UPDATE checkout.saved_cards SET expiry = '2611'");
        assertThat(error(saved(page, id, false))).isEqualTo("422 CARD_EXPIRED");
        assertStatus(Status.Code.FAILED_PRECONDITION, () -> cards().chargeSavedCard(charge("client-7", id)));
        sql.update("UPDATE checkout.saved_cards SET expiry = '2612'");
        Bank.authenticate = Bank::challenge;
        var pending = saved(page, id, false);
        cards().deleteSavedCard(DeleteSavedCardRequest.newBuilder().setProcessingMerchantId("M-1").setCustomerId("client-7").setCardId(id).build());
        assertThat(ok(post(page + "/complete", "{}", secret(pending))).path("step").stringValue()).isEqualTo("OPEN");
        assertThat(sql.queryForObject("SELECT count(*) FROM checkout.attempts WHERE sealed IS NOT NULL", Integer.class)).isZero();
        assertThat(Bank.CHARGES).isEmpty();
    }

    @Test void expiredMerchantOrderCanRecoverAReceiptButCannotStartACharge() throws Exception {
        var id = saveForLater();
        var request = charge("client-7", id);
        var receipt = cards().chargeSavedCard(request);
        org.awaitility.Awaitility.await().until(() -> sql.queryForObject("SELECT count(*) FROM checkout.sessions WHERE kind = 'MERCHANT' AND state = 'PAID'", Integer.class) == 1);
        now = NOON.plusSeconds(3600);
        assertThat(cards().chargeSavedCard(request)).isEqualTo(receipt);
        assertStatus(Status.Code.FAILED_PRECONDITION, () -> cards().chargeSavedCard(charge("client-7", id)));
        assertThat(sql.queryForObject("SELECT count(*) FROM checkout.sessions WHERE kind = 'MERCHANT'", Integer.class)).isEqualTo(1);
        assertThat(Bank.CHARGES).hasSize(1);
    }

    @Test void keepsACardOnlyWithPermissionAndChargesItLater(CapturedOutput output) throws Exception {
        var customer = order().toBuilder().setCustomerId("client-7").build(); var page = page(acquiring().openCheckout(customer));
        assertThat(state(page).path("customer").booleanValue()).isTrue(); assertThat(state(page).path("cards").isEmpty()).isTrue();
        ok(post(page + "/card", form(VISA, "12/28", CVV).replaceAll("\"save\":false,|,\"save\":false", ""), null)); assertThat(cards("client-7")).as("not asked, not kept").isEmpty();
        assertThat(error(post(page(acquiring().openCheckout(order())) + "/card", form(VISA, "12/28", CVV, true), null))).as("nobody to keep it for").isEqualTo("400 CUSTOMER_REQUIRED");

        var second = page(acquiring().openCheckout(customer(false))); ok(post(second + "/card", form(VISA, "12/28", CVV, true), null));
        var kept = cards("client-7"); assertThat(kept).singleElement().satisfies(card -> { assertThat(card.getMaskedNumber()).isEqualTo("444433******1111"); assertThat(card.getExpiry()).isEqualTo("2812"); assertThat(card.getChargeable()).isFalse(); });
        var id = kept.getFirst().getCardId();
        assertThat(cards("client-8")).isEmpty(); assertThat(sql.queryForObject("SELECT row_to_json(c)::text || encode(token, 'escape') FROM checkout.saved_cards c", String.class)).doesNotContain("bank-token-77");
        assertStatus(Status.Code.FAILED_PRECONDITION, () -> cards().chargeSavedCard(charge("client-7", id)));

        sql.update("UPDATE checkout.saved_cards SET key_id = NULL"); assertThat(savedCards.reseal()).isEqualTo(1); assertThat(savedCards.reseal()).isZero();

        // A subscription: the buyer must allow later charges, here with the card kept before.
        Bank.authenticate = Bank::challenge;
        var third = page(acquiring().openCheckout(customer(true))); assertThat(state(third).path("cards").get(0).path("expiry").stringValue()).isEqualTo("12/28");
        assertThat(error(pay(third, MASTERCARD))).isEqualTo("422 CONSENT_REQUIRED"); assertThat(error(saved(third, id, false))).isEqualTo("422 CONSENT_REQUIRED");
        var challenged = saved(third, id, true); assertThat(ok(challenged).path("step").stringValue()).as("a kept card also passes 3-D Secure").isEqualTo("CHALLENGE");
        assertThat(ok(post(third + "/complete", "{}", secret(challenged))).path("step").stringValue()).isEqualTo("PAID");
        assertThat(Bank.CHARGES.getLast()).satisfies(call -> { assertThat(call.getCard().getToken()).isEqualTo("bank-token-77"); assertThat(call.getCard().getNumber() + call.getCvv()).isEmpty(); assertThat(call.hasConsentAuthorizationId()).isFalse(); });
        var consent = Bank.CHARGES.getLast().getAuthorizationId(); assertThat(cards("client-7").getFirst().getChargeable()).isTrue();

        int before = Bank.AUTHENTICATIONS.size(), charges = Bank.CHARGES.size(); var later = charge("client-7", id); var charged = cards().chargeSavedCard(later);
        assertThat(cards().chargeSavedCard(later)).isEqualTo(charged);
        org.awaitility.Awaitility.await().untilAsserted(() -> assertThat(sql.queryForObject("SELECT state FROM checkout.sessions WHERE payment_id = ?::uuid", String.class, later.getPayment().getPaymentId())).isEqualTo("PAID"));
        assertThat(Bank.CHARGES).hasSize(charges + 1); assertThat(Bank.CHARGES.getLast().getConsentAuthorizationId()).isEqualTo(consent); assertThat(Bank.AUTHENTICATIONS).hasSize(before);
        assertStatus(Status.Code.FAILED_PRECONDITION, () -> cards().chargeSavedCard(later.toBuilder().setPayment(later.getPayment().toBuilder().setAmountMinor(1)).build()));
        assertStatus(Status.Code.NOT_FOUND, () -> cards().chargeSavedCard(charge("client-8", id)));
        assertThat(sql.queryForObject("SELECT count(*) FROM checkout.sessions WHERE customer_id = 'client-8'", Integer.class)).as("a refused charge leaves nothing").isZero();

        var fourth = page(acquiring().openCheckout(customer(false)));
        cards().deleteSavedCard(DeleteSavedCardRequest.newBuilder().setProcessingMerchantId("M-1").setCustomerId("client-8").setCardId(id).build()); assertThat(cards("client-7")).hasSize(1);
        var delete = DeleteSavedCardRequest.newBuilder().setProcessingMerchantId("M-1").setCustomerId("client-7").setCardId(id).build(); cards().deleteSavedCard(delete); cards().deleteSavedCard(delete);
        assertThat(cards("client-7")).isEmpty(); assertThat(error(saved(fourth, id, false))).isEqualTo("404 CARD_NOT_FOUND"); assertStatus(Status.Code.NOT_FOUND, () -> cards().chargeSavedCard(charge("client-7", id)));
        Bank.forgetDown = true; assertThat(savedCards.forgetNext()).isFalse(); Bank.forgetDown = false; assertThat(savedCards.forgetNext()).isTrue(); assertThat(savedCards.forgetNext()).isFalse();
        assertThat(Bank.FORGOTTEN).containsExactly("bank-token-77"); assertThat(sql.queryForObject("SELECT count(*) FROM checkout.saved_cards WHERE token IS NOT NULL", Integer.class)).isZero();
        assertThat(sql.queryForObject("""
                SELECT count(*) FROM checkout.saved_cards WHERE state='DELETED' AND forgotten_at IS NOT NULL
                  AND token_hash IS NULL AND customer_id IS NULL AND masked_number IS NULL AND expiry IS NULL
                  AND scheme IS NULL AND key_id IS NULL AND consent_attempt_id IS NOT NULL""", Integer.class)).isEqualTo(1);
        assertNoCardAnywhere(output); assertThat(output.getAll()).doesNotContain("bank-token-77");
    }

    @Test void aLostChargeWithoutTheBuyerIsNeverRepeated() throws Exception {
        ok(post(page(acquiring().openCheckout(customer(true))) + "/card", form(VISA, "12/28", CVV, true), null)); var id = cards("client-7").getFirst().getCardId(); Bank.CHARGES.clear();
        Bank.authorize = request -> null; Bank.find = request -> Bank.declined("INSUFFICIENT_FUNDS");
        var later = charge("client-7", id); cards().chargeSavedCard(later);
        org.awaitility.Awaitility.await().until(() -> Bank.CHARGES.size() == 1);
        now = NOON.plusSeconds(61); checkouts.resolve(); cards().chargeSavedCard(later);
        assertThat(sql.queryForObject("SELECT a.decline_code FROM checkout.attempts a JOIN checkout.sessions s USING (session_id) WHERE kind = 'MERCHANT'", String.class)).isEqualTo("INSUFFICIENT_FUNDS"); assertThat(Bank.CHARGES).hasSize(1);
        assertThat(sql.queryForObject("SELECT count(*) FROM checkout.reports r JOIN checkout.sessions s USING (session_id) WHERE kind = 'MERCHANT' AND r.state = 'DECLINED'", Integer.class)).isEqualTo(1);
    }

    @Test void walletsAreOpenedByTheBank(CapturedOutput output) throws Exception {
        assertThatThrownBy(() -> new ua.obs.checkout.domain.BankToken(VISA, "444433******1111", "VISA", true))
                .isInstanceOf(ua.obs.checkout.domain.CheckoutProblem.class).hasMessage("INVALID_CARD_HOST_RESPONSE");
        var page = page(acquiring().openCheckout(order())); var wallets = state(page).path("wallets");
        assertThat(wallets.path("google").path("environment").stringValue()).isEqualTo("TEST"); assertThat(wallets.path("apple").booleanValue()).isTrue(); assertThat(wallets.path("schemes").toString()).isEqualTo("[\"MASTERCARD\",\"VISA\"]");
        org.mockito.Mockito.when(apple.start("Крамниця")).thenReturn("{\"session\":1}");
        assertThat(ok(post(page + "/apple-session", "{}", null)).path("session").intValue()).isEqualTo(1);
        assertThat(ok(wallet(page, "APPLE_PAY")).path("step").stringValue()).isEqualTo("PAID");
        assertThat(Bank.WALLETS).singleElement().satisfies(call -> { assertThat(call.getWalletToken()).isEqualTo("{\"secret-wallet\":1}"); assertThat(call.getAmountMinor()).isEqualTo(10_050); assertThat(call.getWallet()).isEqualTo(Wallet.WALLET_APPLE_PAY); });
        assertThat(Bank.AUTHENTICATIONS).as("the wallet has authenticated the buyer").isEmpty(); assertThat(Bank.CHARGES).singleElement().satisfies(call -> assertThat(call.getCard().getToken()).isEqualTo("wallet-token-1"));
        assertThat(error(post(page + "/apple-session", "{}", null))).isEqualTo("409 PAYMENT_CLOSED");

        // The bank, not the browser, says that the buyer is not authenticated.
        Bank.wallet = Bank.opened(false); var second = page(acquiring().openCheckout(order())); ok(wallet(second, "GOOGLE_PAY")); assertThat(Bank.AUTHENTICATIONS).hasSize(1);
        Bank.authenticate = request -> AuthenticateResponse.newBuilder().setTransactionId("T").setAuthentication(Bank.secure("N")).build();
        assertThat(ok(wallet(page(acquiring().openCheckout(order())), "GOOGLE_PAY")).path("declineCode").stringValue()).isEqualTo("THREE_D_SECURE_FAILED");
        Bank.wallet = OpenWalletResponse.getDefaultInstance(); var third = page(acquiring().openCheckout(order())); assertThat(error(wallet(third, "GOOGLE_PAY"))).isEqualTo("422 WALLET_REFUSED");
        Bank.wallet = null; assertThat(error(wallet(third, "GOOGLE_PAY"))).isEqualTo("503 CARD_HOST_UNAVAILABLE");
        assertThat(error(wallet(page(acquiring().openCheckout(customer(true))), "GOOGLE_PAY"))).as("a wallet token cannot be charged later").isEqualTo("422 WALLET_NOT_ALLOWED");
        assertThat(Bank.CHARGES).hasSize(2); assertThat(output.getAll()).doesNotContain("secret-wallet", "wallet-token-1");
        assertThat(send(HttpRequest.newBuilder(uri(page + "/wallet"))).headers().firstValue("Content-Security-Policy").orElseThrow()).contains("script-src 'self' https://pay.google.com;", "frame-ancestors 'none'");
        assertThat(send(HttpRequest.newBuilder(uri("/.well-known/apple-developer-merchantid-domain-association"))).body()).contains("CERTIFICATE");
    }

    @Test void stolenCardsCannotBeTestedOnManyPayments() throws Exception {
        Bank.authorize = request -> Bank.declined("DO_NOT_HONOR");
        for (int i = 0; i < 8; i++) ok(pay(page(acquiring().openCheckout(order())), VISA));
        var next = page(acquiring().openCheckout(order()));
        assertThat(error(pay(next, MASTERCARD))).isEqualTo("429 TOO_MANY_ATTEMPTS"); assertThat(error(wallet(next, "GOOGLE_PAY"))).isEqualTo("429 TOO_MANY_ATTEMPTS"); assertThat(Bank.CHARGES).hasSize(8); assertThat(Bank.WALLETS).isEmpty();
        assertThat(sql.queryForList("SELECT DISTINCT client_hash FROM checkout.attempts", String.class)).singleElement().asString().hasSize(64);
        now = NOON.plusSeconds(3601); var later = order().toBuilder().setExpiresAt(Timestamp.newBuilder().setSeconds(NOON.plusSeconds(9000).getEpochSecond())).build();
        assertThat(ok(pay(page(acquiring().openCheckout(later)), VISA)).path("declineCode").stringValue()).isEqualTo("DO_NOT_HONOR");

        Bank.wallet = OpenWalletResponse.getDefaultInstance(); var garbage = page(acquiring().openCheckout(later.toBuilder().setPaymentId(UUID.randomUUID().toString()).build()));
        for (int i = 0; i < 3; i++) assertThat(error(wallet(garbage, "APPLE_PAY"))).isEqualTo("422 WALLET_REFUSED");
        assertThat(error(wallet(garbage, "APPLE_PAY"))).isEqualTo("429 TOO_MANY_ATTEMPTS"); assertThat(Bank.WALLETS).hasSize(3);
    }

    @Test void refusesLargeBodies() throws Exception {
        var page = page(acquiring().openCheckout(order()));
        assertThat(post(page + "/card", "x".repeat(70_000), null).statusCode()).isEqualTo(413);
        var unknown = HttpRequest.newBuilder(uri(page + "/card")).header("Content-Type", "application/json").version(HttpClient.Version.HTTP_1_1).POST(HttpRequest.BodyPublishers.ofInputStream(() -> new java.io.ByteArrayInputStream(new byte[10])));
        assertThat(send(unknown).statusCode()).isEqualTo(411);
    }

    @Test void neverChargesACardTheIssuerDidNotConfirm() throws Exception {
        for (var answer : List.<java.util.function.Function<AuthenticateRequest, AuthenticateResponse>>of(r -> AuthenticateResponse.newBuilder().setTransactionId("T").setAuthentication(Bank.secure("N")).build(), r -> null, r -> AuthenticateResponse.newBuilder().setTransactionId("T").build())) {
            Bank.authenticate = answer;
            var state = ok(pay(page(acquiring().openCheckout(order())), VISA));
            assertThat(state.path("step").stringValue()).isEqualTo("OPEN"); assertThat(state.path("declineCode").stringValue()).startsWith("THREE_D_SECURE_");
        }
        Bank.authenticate = Bank::challenge; Bank.result = request -> GetResultResponse.newBuilder().setAuthentication(Bank.secure("N")).build();
        var page = page(acquiring().openCheckout(order())); var cookie = pay(page, VISA).headers().firstValue("Set-Cookie").orElseThrow();
        assertThat(ok(post(page + "/complete", "{}", cookie.substring(0, cookie.indexOf(';')))).path("declineCode").stringValue()).isEqualTo("THREE_D_SECURE_FAILED");
        Bank.authenticate = request -> Bank.challenge(request).toBuilder().setAcsUrl("javascript:alert(1)").build();
        assertThat(ok(pay(page, VISA)).path("declineCode").stringValue()).isEqualTo("THREE_D_SECURE_UNAVAILABLE");
        assertThat(Bank.CHARGES).isEmpty();
    }

    @Test void aDeclinedBuyerMayTryAnotherCardButNotForever() throws Exception {
        var opened = acquiring().openCheckout(order()); var page = page(opened);
        Bank.authorize = request -> Bank.declined("INSUFFICIENT_FUNDS");
        assertThat(ok(pay(page, VISA)).path("declineCode").stringValue()).isEqualTo("INSUFFICIENT_FUNDS");
        Bank.authenticate = Bank::challenge; ok(pay(page, VISA));
        assertThat(ok(post(page + "/abandon", "{}", null)).path("step").stringValue()).isEqualTo("OPEN");
        assertThat(sql.queryForObject("SELECT count(*) FROM checkout.attempts WHERE sealed IS NOT NULL", Integer.class)).isZero();
        Bank.reset(); Bank.authorize = request -> Bank.declined("bad code with 4444333322221111");
        assertThat(ok(pay(page, MASTERCARD)).path("step").stringValue()).as("three attempts are over").isEqualTo("CLOSED");
        assertThat(error(pay(page, VISA))).isEqualTo("409 PAYMENT_CLOSED");
        while (reports.deliverNext()) { }
        assertThat(Bank.REPORTS).extracting(ReportPaymentRequest::getDeclineCode).containsExactly("INSUFFICIENT_FUNDS", "DECLINED_BY_BANK");
        assertThat(Bank.REPORTS).extracting(ReportPaymentRequest::getVersion).containsExactly(1L, 2L);
        assertStatus(Status.Code.FAILED_PRECONDITION, () -> host().reportReversal(ReportReversalRequest.newBuilder().setProcessingPaymentId(opened.getProcessingPaymentId()).build()));
    }

    @Test void aLostAnswerIsFoundOutAndNeverChargedAgain() throws Exception {
        Bank.authorize = request -> null; Bank.find = request -> null;
        var page = page(acquiring().openCheckout(order()));
        assertThat(ok(pay(page, VISA)).path("step").stringValue()).isEqualTo("PROCESSING");
        assertThat(error(pay(page, VISA))).isEqualTo("409 PAYMENT_IN_PROGRESS");
        assertThat(checkouts.resolve()).as("the call itself may still be running").isZero();
        now = NOON.plusSeconds(61); assertThat(checkouts.resolve()).isEqualTo(1); assertThat(checkouts.resolve()).isZero();
        assertThat(state(page).path("step").stringValue()).isEqualTo("PROCESSING");
        Bank.find = request -> Bank.approved(); now = NOON.plusSeconds(120); checkouts.resolve();
        assertThat(state(page).path("step").stringValue()).isEqualTo("PAID"); assertThat(Bank.CHARGES).hasSize(1);

        now = NOON; Bank.find = request -> AuthorizationResult.newBuilder().setOutcome(AuthorizationOutcome.AUTHORIZATION_OUTCOME_NOT_FOUND).build();
        var lost = page(acquiring().openCheckout(order())); ok(pay(lost, VISA)); now = NOON.plusSeconds(61); checkouts.resolve();
        assertThat(state(lost).path("declineCode").stringValue()).isEqualTo("AUTHORIZATION_LOST"); assertThat(state(lost).path("step").stringValue()).isEqualTo("OPEN");
    }

    @Test void anAbandonedChallengeForgetsTheCard() throws Exception {
        Bank.authenticate = Bank::challenge;
        var page = page(acquiring().openCheckout(order())); var cookie = pay(page, VISA).headers().firstValue("Set-Cookie").orElseThrow();
        now = NOON.plusSeconds(9 * 60); assertThat(checkouts.resolve()).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT count(*) FROM checkout.attempts WHERE sealed IS NOT NULL", Integer.class)).isZero();
        assertThat(ok(post(page + "/complete", "{}", cookie.substring(0, cookie.indexOf(';')))).path("step").stringValue()).isEqualTo("OPEN"); assertThat(Bank.CHARGES).isEmpty();
        now = NOON.plusSeconds(3600); assertThat(error(pay(page, VISA))).isEqualTo("409 PAYMENT_CLOSED");
    }

    @Test void parallelCardsChargeOnce() throws Exception {
        var page = page(acquiring().openCheckout(order()));
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<Integer> pay = () -> pay(page, VISA).statusCode();
            assertThat(workers.invokeAll(List.of(pay, pay, pay, pay)).stream().map(Future::resultNow).sorted().toList()).containsExactly(200, 409, 409, 409);
        }
        assertThat(Bank.CHARGES).hasSize(1);
    }

    @Test void refusesBrokenInputWithoutRepeatingIt(CapturedOutput output) throws Exception {
        var page = page(acquiring().openCheckout(order()));
        assertThat(error(pay(page, "4444333322221112"))).isEqualTo("400 INVALID_CARD_NUMBER");
        assertThat(error(pay(page, "2200000000000004"))).isEqualTo("422 CARD_NOT_SUPPORTED");
        assertThat(error(post(page + "/card", form(VISA, "11/26", CVV), null))).isEqualTo("422 CARD_EXPIRED");
        assertThat(error(post(page + "/card", form(VISA, "13/28", CVV), null))).isEqualTo("400 INVALID_CARD_EXPIRY");
        assertThat(error(post(page + "/card", form(VISA, "12/28", "12"), null))).isEqualTo("400 INVALID_CVV");
        for (var body : List.of("{\"number\":\"" + VISA + "\"", "{\"browser\":\"" + VISA + "\"}", "{\"" + VISA + "\":\"" + CVV + "\"}")) { var response = post(page + "/card", body, null); assertThat(error(response)).isEqualTo("400 INVALID_REQUEST"); assertThat(response.body()).doesNotContain(VISA); }
        assertThat(error(send(HttpRequest.newBuilder(uri(page + "/card")).header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString(form(VISA, "12/28", CVV)))))).as("another site cannot post here").isEqualTo("415 UNSUPPORTED_MEDIA_TYPE");
        assertThat(error(send(HttpRequest.newBuilder(uri("/pay/" + "A".repeat(43) + "/state"))))).isEqualTo("404 PAYMENT_NOT_FOUND");
        assertThat(sql.queryForObject("SELECT count(*) FROM checkout.attempts", Integer.class)).isZero();
        assertNoCardAnywhere(output);
    }

    @Test void thePageIsIsolatedAndReachableForOrdinaryBrowsers() throws Exception {
        var page = page(acquiring().openCheckout(order())); var response = send(HttpRequest.newBuilder(uri(page)));
        assertThat(response.statusCode()).isEqualTo(200); assertThat(response.body()).contains("/assets/page.js").doesNotContain("http://", "https://");
        assertThat(response.headers().firstValue("Content-Security-Policy").orElseThrow()).contains("default-src 'none'", "script-src 'self'", "frame-ancestors 'none'", "form-action 'none'");
        assertThat(response.headers().firstValue("Cache-Control").orElseThrow()).isEqualTo("no-store"); assertThat(response.headers().firstValue("Referrer-Policy").orElseThrow()).isEqualTo("no-referrer");
        assertThat(response.headers().firstValue("Content-Security-Policy").orElseThrow()).doesNotContain("frame-src", "https:");
        assertThat(send(HttpRequest.newBuilder(uri(page + "/method"))).headers().firstValue("Content-Security-Policy").orElseThrow()).contains("frame-ancestors 'none'").endsWith("frame-src 'self' https:");
        assertThat(send(HttpRequest.newBuilder(uri(page + "/challenge"))).headers().firstValue("Content-Security-Policy").orElseThrow()).endsWith("form-action https:");
        assertThat(send(HttpRequest.newBuilder(uri("/3ds/return")).header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("cres=x"))).statusCode()).isEqualTo(200);
        for (var path : List.of("/actuator/health", "/", "/assets/../application.yml")) assertThat(send(HttpRequest.newBuilder(uri(path))).statusCode()).as(path).isIn(400, 404);
        assertThat(send(HttpRequest.newBuilder(URI.create("http://localhost:" + management + "/actuator/health/readiness"))).statusCode()).isEqualTo(200);
        for (var group : List.of("X25519MLKEM768", "x25519", "secp256r1")) assertThat(handshake("TLSv1.3", group)).as(group).isEqualTo("TLSv1.3");
        assertThatThrownBy(() -> handshake("TLSv1.3", "secp521r1")).isInstanceOf(SSLException.class);
    }

    @Test void reversalsAndRefundsFollowThePayment() throws Exception {
        var request = order(); var opened = acquiring().openCheckout(request); var refund = SubmitRefundRequest.newBuilder().setRefundId(UUID.randomUUID().toString()).setProcessingMerchantId("M-1").setProcessingPaymentId(opened.getProcessingPaymentId())
                .setAmountMinor(5_000).setCurrency("UAH").setReason("Повернення").setSignedBody(ByteString.copyFromUtf8("{\"signed\": true}")).build();
        assertThat(acquiring().submitRefund(refund).getCode()).isEqualTo("PAYMENT_NOT_PAID");
        ok(pay(page(opened), VISA));
        assertThat(acquiring().submitRefund(refund).getProcessingRefundId()).isEqualTo("RF-1"); assertThat(Bank.REFUNDS).containsExactly(refund);
        for (var wrong : List.of(refund.toBuilder().setProcessingMerchantId("M-2"), refund.toBuilder().setAmountMinor(10_051), refund.toBuilder().setCurrency("USD"))) assertThat(acquiring().submitRefund(wrong.build()).getCode()).isEqualTo("REFUND_MISMATCH");
        acquiring().submitRefund(refund.toBuilder().setProcessingPaymentId("POS-1").build()); assertThat(Bank.REFUNDS).as("a terminal payment goes straight to the host").hasSize(2);
        Bank.refund = call -> null; assertStatus(Status.Code.UNAVAILABLE, () -> acquiring().submitRefund(refund));
        // Only the card host says what became of a refund: a lost answer never turns into a proof here.
        var lookup = LookupRefundRequest.newBuilder().setRefundId(refund.getRefundId()).setProcessingMerchantId("M-1").setProcessingPaymentId(opened.getProcessingPaymentId()).setContentHash("a".repeat(64)).build();
        Bank.refundLookup = call -> LookupRefundResponse.newBuilder().setRefundId(call.getRefundId()).setContentHash(call.getContentHash()).setStatus(RefundLookupStatus.REFUND_LOOKUP_STATUS_NOT_ACCEPTED).build();
        assertThat(acquiring().lookupRefund(lookup)).isEqualTo(Bank.refundLookup.apply(lookup));
        Bank.refundLookup = call -> null; assertStatus(Status.Code.UNAVAILABLE, () -> acquiring().lookupRefund(lookup));

        var reversal = ReportReversalRequest.newBuilder().setProcessingPaymentId(opened.getProcessingPaymentId()).build();
        assertStatus(Status.Code.PERMISSION_DENIED, () -> CardHostEventServiceGrpc.newBlockingStub(channel(tls.acquiring)).reportReversal(reversal));
        assertStatus(Status.Code.PERMISSION_DENIED, () -> AcquiringProcessorGrpc.newBlockingStub(channel(tls.denied)).openCheckout(request));
        host().reportReversal(reversal); host().reportReversal(reversal);
        while (reports.deliverNext()) { }
        assertThat(Bank.REPORTS).extracting(ReportPaymentRequest::getState).containsExactly(PaymentState.PAYMENT_STATE_PAID, PaymentState.PAYMENT_STATE_REVERSED);
    }

    private void assertNoCardAnywhere(CapturedOutput output) {
        for (var table : List.of("sessions", "attempts", "reports")) for (var row : sql.queryForList("SELECT row_to_json(t)::text FROM checkout." + table + " t", String.class)) assertThat(row).doesNotContain(VISA, MASTERCARD, "\"" + CVV + "\"");
        assertThat(output.getAll()).doesNotContain(VISA, MASTERCARD, "4444333322221112");
    }
    private static OpenCheckoutRequest order() {
        return OpenCheckoutRequest.newBuilder().setPaymentId(UUID.randomUUID().toString()).setProcessingMerchantId("M-1").setOrderId("A-1").setAmountMinor(10_050).setCurrency("UAH").setDescription("Замовлення A-1").setReturnUrl("https://shop.example/thanks")
                .setExpiresAt(Timestamp.newBuilder().setSeconds(NOON.plusSeconds(3600).getEpochSecond())).setMerchantName("Крамниця").setMerchantCategoryCode("5732").setMerchantUrl("https://shop.example").build();
    }
    private static String page(OpenCheckoutResponse opened) { return URI.create(opened.getCheckoutUrl()).getPath(); }
    private static String secret(HttpResponse<String> response) { var cookie = response.headers().firstValue("Set-Cookie").orElseThrow(); return cookie.substring(0, cookie.indexOf(';')); }
    private static String method(boolean completed) {
        return json.writeValueAsString(Map.of("methodCompleted", completed, "browser", Map.of("language", "uk-UA", "colorDepth", 24, "screenWidth", 1440, "screenHeight", 900, "timeZoneOffset", -120)));
    }
    private static OpenCheckoutRequest customer(boolean recurring) { return order().toBuilder().setCustomerId("client-7").setRecurring(recurring).build(); }
    private static ChargeSavedCardRequest charge(String customer, String card) { return ChargeSavedCardRequest.newBuilder().setPayment(order().toBuilder().setCustomerId(customer)).setCardId(card).build(); }
    private SavedCardProcessorGrpc.SavedCardProcessorBlockingStub cards() { return SavedCardProcessorGrpc.newBlockingStub(channel(tls.acquiring)).withDeadlineAfter(10, TimeUnit.SECONDS); }
    private List<ua.obs.acquiring.api.v1.SavedCard> cards(String customer) { return cards().listSavedCards(ListSavedCardsRequest.newBuilder().setProcessingMerchantId("M-1").setCustomerId(customer).build()).getCardsList(); }
    private static final Map<String, Object> BROWSER = Map.of("language", "uk-UA", "colorDepth", 24, "screenWidth", 1440, "screenHeight", 900, "timeZoneOffset", -120);
    private HttpResponse<String> saved(String page, String card, boolean consent) throws Exception { return post(page + "/saved", json.writeValueAsString(Map.of("cardId", card, "consent", consent, "browser", BROWSER)), null); }
    private HttpResponse<String> wallet(String page, String wallet) throws Exception { return post(page + "/wallet", json.writeValueAsString(Map.of("wallet", wallet, "token", "{\"secret-wallet\":1}", "browser", BROWSER)), null); }
    private static String form(String number, String expiry, String cvv) { return form(number, expiry, cvv, false); }
    private static String form(String number, String expiry, String cvv, boolean save) {
        return json.writeValueAsString(Map.of("number", number, "expiry", expiry, "cvv", cvv, "save", save, "browser", Map.of("language", "uk-UA", "colorDepth", 24, "screenWidth", 1440, "screenHeight", 900, "timeZoneOffset", -120)));
    }
    private HttpResponse<String> pay(String page, String number) throws Exception { return post(page + "/card", form(number, "12/28", CVV), null); }
    private HttpResponse<String> post(String path, String body, String cookie) throws Exception {
        var request = HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        if (cookie != null) request.header("Cookie", cookie);
        return send(request);
    }
    private JsonNode state(String page) throws Exception { return ok(send(HttpRequest.newBuilder(uri(page + "/state")))); }
    private URI uri(String path) { return URI.create("https://localhost:" + port + path); }
    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception { return http.send(request.build(), HttpResponse.BodyHandlers.ofString()); }
    private static JsonNode ok(HttpResponse<String> response) { assertThat(response.statusCode()).as(response.body()).isEqualTo(200); return json.readTree(response.body()); }
    private static String error(HttpResponse<String> response) { return response.statusCode() + " " + json.readTree(response.body()).path("code").stringValue(); }
    private String handshake(String protocol, String group) throws Exception {
        try (var socket = (SSLSocket) trusting().getSocketFactory().createSocket()) {
            var parameters = socket.getSSLParameters(); parameters.setProtocols(new String[] {protocol}); parameters.setNamedGroups(new String[] {group}); socket.setSSLParameters(parameters);
            socket.connect(new InetSocketAddress("localhost", port), 5_000); socket.setSoTimeout(5_000); socket.startHandshake();
            return socket.getSession().getProtocol();
        }
    }
    private AcquiringProcessorGrpc.AcquiringProcessorBlockingStub acquiring() { return AcquiringProcessorGrpc.newBlockingStub(channel(tls.acquiring)).withDeadlineAfter(10, TimeUnit.SECONDS); }
    private CardHostEventServiceGrpc.CardHostEventServiceBlockingStub host() { return CardHostEventServiceGrpc.newBlockingStub(channel(tls.connector)).withDeadlineAfter(10, TimeUnit.SECONDS); }
    private ManagedChannel channel(TlsTestMaterial.Leaf leaf) {
        try {
            var channel = NettyChannelBuilder.forAddress("localhost", grpc.getPort()).sslContext(GrpcSslContexts.forClient().trustManager(tls.caCertificate.toFile()).keyManager(leaf.certificate().toFile(), leaf.key().toFile()).build()).build();
            channels.add(channel);
            return channel;
        } catch (Exception failure) { throw new IllegalStateException(failure); }
    }
    private static void assertStatus(Status.Code code, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) { assertThatThrownBy(call).satisfies(failure -> assertThat(Status.fromThrowable(failure).getCode()).isEqualTo(code)); }
}
