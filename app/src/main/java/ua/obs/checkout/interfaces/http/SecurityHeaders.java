package ua.obs.checkout.interfaces.http;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import ua.obs.checkout.application.WalletProperties;
import org.springframework.web.filter.OncePerRequestFilter;

/** No foreign script, frame or connection can get near the card fields. */
@Component
class SecurityHeaders extends OncePerRequestFilter {
    private static final String COMMON = "default-src 'none'; base-uri 'none'; ", POLICY = COMMON + "script-src 'self'; style-src 'self'; connect-src 'self'; ";
    /** What the script of Google Pay needs. */
    private static final String GOOGLE = COMMON + "script-src 'self' https://pay.google.com; style-src 'self' 'unsafe-inline'; img-src https://www.gstatic.com data:; font-src https://fonts.gstatic.com; "
            + "connect-src 'self' https://pay.google.com https://google.com https://www.google.com; frame-src https://pay.google.com; frame-ancestors 'none'; form-action 'none'";
    private final boolean google;
    private final String pageOrigin;
    SecurityHeaders(WalletProperties wallets, ua.obs.checkout.application.CheckoutProperties settings) {
        google = wallets.google().enabled();
        var page = java.net.URI.create(settings.publicUrl());
        pageOrigin = "https://" + page.getHost() + (page.getPort() < 0 || page.getPort() == 443 ? "" : ":" + page.getPort());
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        // The issuer's address is not known in advance, so pages without card fields may open any https one.
        response.setHeader("Content-Security-Policy", google && request.getRequestURI().endsWith("/wallet") ? GOOGLE : POLICY + switch (request.getRequestURI().substring(request.getRequestURI().lastIndexOf('/') + 1)) {
            case "challenge" -> "frame-ancestors 'none'; form-action https:";
            case "method" -> request.getRequestURI().equals("/3ds/method") ? "frame-ancestors 'self' https:; form-action 'none'" : "frame-ancestors 'none'; form-action https:; frame-src 'self' https:";
            default -> "frame-ancestors 'none'; form-action 'none'";
        });
        response.setHeader("Strict-Transport-Security", "max-age=31536000");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
        response.setHeader("Cache-Control", "no-store");
        // Issuer returns are cross-site POSTs. They have no authority over a payment and ignore the body.
        if ("POST".equals(request.getMethod()) && !request.getRequestURI().equals("/3ds/method")
                && !request.getRequestURI().equals("/3ds/return")) {
            var origin = request.getHeader("Origin");
            var site = request.getHeader("Sec-Fetch-Site");
            if ((origin != null && !pageOrigin.equalsIgnoreCase(origin))
                    || (site != null && !"same-origin".equals(site))) {
                response.setStatus(403);
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
