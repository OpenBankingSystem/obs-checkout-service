package ua.obs.checkout.interfaces.http;

import java.util.Arrays;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Buyers' browsers may not offer the hybrid key exchange that OBS services require of each other; it is preferred here, not required. */
@Component
class PageTls implements WebServerFactoryCustomizer<TomcatServletWebServerFactory> {
    private static final String GROUPS = "X25519MLKEM768,x25519,secp256r1";
    PageTls(Environment environment) {
        if (!environment.getProperty("server.ssl.enabled", Boolean.class, true)) throw new IllegalArgumentException("The payment page must be served over TLS");
    }
    @Override public void customize(TomcatServletWebServerFactory factory) {
        factory.addConnectorCustomizers(connector -> Arrays.stream(connector.findSslHostConfigs()).forEach(host -> host.setGroups(GROUPS)));
    }
}
