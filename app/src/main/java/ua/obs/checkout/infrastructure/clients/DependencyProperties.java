package ua.obs.checkout.infrastructure.clients;

import java.util.stream.Stream;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("checkout.dependencies")
public record DependencyProperties(String acquiring, String cardHost, String threeDSecure, String certificate, String privateKey, String ca, @DefaultValue("25000") long deadlineMs) {
    public DependencyProperties {
        if (Stream.of(acquiring, cardHost, threeDSecure, certificate, privateKey, ca).anyMatch(value -> value == null || value.isBlank())) throw new IllegalArgumentException("Every address and TLS file of checkout.dependencies is required");
        // An authorization is looked up a minute after it was sent; by then the call itself must be over.
        if (deadlineMs < 100 || deadlineMs > 45_000) throw new IllegalArgumentException("checkout.dependencies.deadline-ms must be 100..45000");
    }
}
