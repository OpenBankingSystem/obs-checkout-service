package ua.obs.checkout.application;

import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import ua.obs.checkout.domain.Texts;

@ConfigurationProperties("checkout.settings")
public record CheckoutProperties(String publicUrl, @DefaultValue({"VISA", "MASTERCARD", "PROSTIR"}) Set<String> schemes, @DefaultValue("5") int attempts, @DefaultValue("30") int attemptsPerAddress,
        @DefaultValue("false") boolean allowUnauthenticated) {
    public CheckoutProperties {
        if (!Texts.https(publicUrl, 200) || publicUrl.endsWith("/") || publicUrl.contains("?")) throw new IllegalArgumentException("checkout.settings.public-url must be an https address without a trailing slash");
        if (schemes.isEmpty() || !Set.of("VISA", "MASTERCARD", "PROSTIR").containsAll(schemes)) throw new IllegalArgumentException("Unknown card scheme in checkout.settings.schemes");
        if (attemptsPerAddress < 0) throw new IllegalArgumentException("checkout.settings.attempts-per-address must not be negative");
        if (attempts < 1 || attempts > 20) throw new IllegalArgumentException("checkout.settings.attempts must be 1..20");
    }
}
