package ua.obs.checkout.interfaces.grpc;

import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Exact SPIFFE URI SANs. An empty list denies everyone. */
@ConfigurationProperties("checkout.grpc")
public record WorkloadAccessProperties(Set<String> acquiring, Set<String> cardHosts) {
    public WorkloadAccessProperties {
        acquiring = acquiring == null ? Set.of() : Set.copyOf(acquiring);
        cardHosts = cardHosts == null ? Set.of() : Set.copyOf(cardHosts);
    }
}
