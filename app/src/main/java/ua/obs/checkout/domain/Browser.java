package ua.obs.checkout.domain;

/** What 3-D Secure asks about the buyer's browser. */
public record Browser(String acceptHeader, String userAgent, String ipAddress, String language, int colorDepth, int screenWidth, int screenHeight, int timeZoneOffset) {
    public Browser {
        if (acceptHeader == null || acceptHeader.length() > 2048 || userAgent == null || userAgent.length() > 2048 || language == null || !language.matches("[A-Za-z0-9-]{1,35}") || colorDepth < 1 || colorDepth > 64
                || screenWidth < 0 || screenWidth > 99_999 || screenHeight < 0 || screenHeight > 99_999 || Math.abs(timeZoneOffset) > 900) throw CheckoutProblem.invalid("INVALID_BROWSER");
    }
}
