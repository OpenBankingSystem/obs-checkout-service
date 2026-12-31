package ua.obs.checkout.interfaces.grpc;

import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Exact SPIFFE URI SANs. An empty list denies everyone. */
@ConfigurationProperties("checkout.grpc")
public record WorkloadAccessProperties(Set<String> acquiring, Set<String> cardHosts) {
    public WorkloadAccessProperties {
        acquiring = acquiring == null ? Set.of() : Set.copyOf(acquiring);
        cardHosts = cardHosts == null ? Set.of() : Set.copyOf(cardHosts);
        if (!java.util.Collections.disjoint(acquiring, cardHosts))
            throw new IllegalArgumentException("Acquiring and card-host workloads must be separate");
        java.util.stream.Stream.concat(acquiring.stream(), cardHosts.stream()).forEach(WorkloadAccessProperties::validate);
    }

    private static void validate(String id) {
        if (id.length() > 512 || !id.matches("spiffe://[a-z0-9._-]+(/[A-Za-z0-9._-]+)+")
                || !java.net.URI.create(id).normalize().toString().equals(id))
            throw new IllegalArgumentException("Expected an exact SPIFFE workload identity");
    }
}
