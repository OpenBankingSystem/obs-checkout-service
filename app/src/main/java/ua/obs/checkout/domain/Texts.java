package ua.obs.checkout.domain;

import java.net.URI;

public final class Texts {
    private Texts() { }
    /** One non-blank line without control characters. */
    public static boolean line(String value, int max) { return value != null && !value.isBlank() && value.length() <= max && value.chars().noneMatch(Character::isISOControl); }
    public static boolean token(String value, int max) { return value != null && value.length() <= max && value.matches("[A-Za-z0-9._:-]+"); }
    public static boolean code(String value) { return value != null && value.matches("[A-Z][A-Z0-9_]{1,63}"); }
    /** Absolute https address without user data or a fragment. */
    public static boolean https(String value, int max) {
        if (!line(value, max)) return false;
        try {
            var uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null && uri.getFragment() == null;
        } catch (IllegalArgumentException malformed) { return false; }
    }
}
