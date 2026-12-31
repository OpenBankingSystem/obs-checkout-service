package ua.obs.checkout;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.Set;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

/**
 * Stop before the datasource, Flyway or listeners start with a weakened configuration. Applies to every deployment that does
 * not declare itself dev, test or local, so a forgotten profile cannot switch the protection off.
 */
@Configuration(proxyBeanMethods = false)
@Profile(ua.obs.tls.DeploymentProfile.STRICT)
class CheckoutIsolation {
    @Bean static BeanFactoryPostProcessor checkoutIsolationCheck(Environment env) {
        return factory -> validate(env);
    }

    static void validate(Environment env) {
        if (!env.getProperty("server.ssl.enabled", Boolean.class, true)
                || !"page".equals(env.getProperty("server.ssl.bundle"))
                || !env.getProperty("spring.grpc.server.ssl.enabled", Boolean.class, false)
                || !"grpc-server".equals(env.getProperty("spring.grpc.server.ssl.bundle"))
                || !"REQUIRE".equalsIgnoreCase(env.getProperty("spring.grpc.server.ssl.client-auth"))
                || env.getProperty("spring.grpc.server.reflection.enabled", Boolean.class, false))
            throw new IllegalStateException("Checkout requires page TLS and private gRPC mTLS without reflection");
        if (!Set.of("127.0.0.1", "::1").contains(env.getProperty("management.server.address", ""))
                || env.getRequiredProperty("management.server.port", Integer.class).equals(env.getRequiredProperty("server.port", Integer.class)))
            throw new IllegalStateException("Checkout management must use a separate loopback listener");
        if (env.getProperty("checkout.settings.allow-unauthenticated", Boolean.class, false)
                || !env.getProperty("checkout.jobs.enabled", Boolean.class, true)
                || env.getProperty("checkout.settings.attempts-per-address", Integer.class, 30) <= 0)
            throw new IllegalStateException("Checkout requires 3DS, address limits and cleanup jobs");
        verifyDatabase(env.getRequiredProperty("spring.datasource.url"));
        if (env.containsProperty("spring.datasource.hikari.jdbc-url"))
            verifyDatabase(env.getRequiredProperty("spring.datasource.hikari.jdbc-url"));
        var page = publicKey(env.getRequiredProperty("spring.ssl.bundle.pem.page.keystore.certificate"));
        if (Arrays.equals(page, publicKey(env.getRequiredProperty("spring.ssl.bundle.pem.grpc-server.keystore.certificate")))
                || Arrays.equals(page, publicKey(env.getRequiredProperty("checkout.dependencies.certificate"))))
            throw new IllegalStateException("Checkout page and workload certificates must use different keys");
    }

    private static void verifyDatabase(String url) {
        boolean verified = false;
        if (url.startsWith("jdbc:postgresql://") && url.contains("?") && !url.contains("#")) {
            for (var part : url.substring(url.indexOf('?') + 1).split("&")) {
                String name = part.split("=", 2)[0];
                if (!name.matches("[A-Za-z0-9_.-]+") || "sslfactory".equalsIgnoreCase(name)
                        || "sslhostnameverifier".equalsIgnoreCase(name)) throw invalidUrl();
                if (name.equalsIgnoreCase("sslmode")) {
                    if (verified || !part.equals("sslmode=verify-full")) throw invalidUrl();
                    verified = true;
                }
            }
        }
        if (!verified) throw invalidUrl();
    }
    private static IllegalStateException invalidUrl() {
        return new IllegalStateException("Checkout PostgreSQL requires sslmode=verify-full");
    }

    private static byte[] publicKey(String file) {
        try (var input = Files.newInputStream(file.startsWith("file:") ? Path.of(URI.create(file)) : Path.of(file))) {
            return CertificateFactory.getInstance("X.509").generateCertificate(input).getPublicKey().getEncoded();
        } catch (Exception invalid) {
            throw new IllegalStateException("Unable to verify checkout certificate isolation");
        }
    }
}
