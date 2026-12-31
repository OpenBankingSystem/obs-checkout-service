package ua.obs.checkout.domain;

import java.net.URI;
import java.util.regex.Pattern;

public final class Texts {
    // Do not rely on a valid check digit when rejecting card-shaped bank metadata.
    private static final Pattern PAN_LIKE = Pattern.compile("[0-9](?:[._:-]*[0-9]){11}");
    private Texts() { }
    /** One non-blank line without control characters. */
    public static boolean line(String value, int max) { return value != null && !value.isBlank() && value.length() <= max && value.chars().noneMatch(Character::isISOControl); }
    public static boolean token(String value, int max) { return value != null && value.length() <= max && value.matches("[A-Za-z0-9._:-]+"); }
    public static boolean code(String value) { return value != null && value.matches("[A-Z][A-Z0-9_]{1,63}") && !PAN_LIKE.matcher(value).find(); }
    public static String declineCode(String value) { return code(value) ? value : "DECLINED_BY_BANK"; }
    public static boolean savedToken(String value) { return token(value, 256) && !PAN_LIKE.matcher(value).find(); }
    /** Absolute https address without user data or a fragment. */
    public static boolean https(String value, int max) {
        if (!line(value, max)) return false;
        try {
            var uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null && uri.getFragment() == null;
        } catch (IllegalArgumentException malformed) { return false; }
    }
}
