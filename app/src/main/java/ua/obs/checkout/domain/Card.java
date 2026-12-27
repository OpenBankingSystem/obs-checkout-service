package ua.obs.checkout.domain;

import java.time.YearMonth;

/** The full card. It lives in memory only and never prints itself. */
public record Card(String number, YearMonth expiry, String cvv) implements Funding {
    public Card {
        if (number == null || !number.matches("[0-9]{16,19}") || !luhn(number)) throw CheckoutProblem.invalid("INVALID_CARD_NUMBER");
        if (expiry == null) throw CheckoutProblem.invalid("INVALID_CARD_EXPIRY");
        if (cvv == null || !cvv.matches("[0-9]{3}")) throw CheckoutProblem.invalid("INVALID_CVV");
    }
    public String masked() { return number.substring(0, 6) + "*".repeat(number.length() - 10) + number.substring(number.length() - 4); }
    /** Null for a scheme this service does not know. */
    public String scheme() {
        int two = Integer.parseInt(number.substring(0, 2)), four = Integer.parseInt(number.substring(0, 4));
        if (number.charAt(0) == '4') return "VISA";
        if (two >= 51 && two <= 55 || four >= 2221 && four <= 2720) return "MASTERCARD";
        return four == 9804 ? "PROSTIR" : null;
    }
    @Override public String toString() { return "Card[" + masked() + "]"; }

    private static boolean luhn(String digits) {
        int sum = 0;
        for (int i = 0; i < digits.length(); i++) { int digit = digits.charAt(digits.length() - 1 - i) - '0'; if (i % 2 == 1) digit = digit > 4 ? digit * 2 - 9 : digit * 2; sum += digit; }
        return sum % 10 == 0;
    }
}
