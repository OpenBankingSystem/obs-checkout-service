package ua.obs.checkout.domain;

/** Stable failure code without request content. */
public final class CheckoutProblem extends RuntimeException {
    public enum Kind { INVALID, UNPROCESSABLE, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, CONFLICT, LIMITED, UNAVAILABLE }
    private final Kind kind;
    public CheckoutProblem(Kind kind, String code) {
        super(code, null, false, false);
        this.kind = kind;
    }
    public Kind kind() { return kind; }
    public String code() { return getMessage(); }

    public static CheckoutProblem limited(String code) { return new CheckoutProblem(Kind.LIMITED, code); }
    public static CheckoutProblem invalid(String code) { return new CheckoutProblem(Kind.INVALID, code); }
    public static CheckoutProblem conflict(String code) { return new CheckoutProblem(Kind.CONFLICT, code); }
    public static CheckoutProblem forbidden(String code) { return new CheckoutProblem(Kind.FORBIDDEN, code); }
    public static CheckoutProblem unavailable(String code) { return new CheckoutProblem(Kind.UNAVAILABLE, code); }
    public static CheckoutProblem notFound(String code) { return new CheckoutProblem(Kind.NOT_FOUND, code); }
    public static CheckoutProblem unprocessable(String code) { return new CheckoutProblem(Kind.UNPROCESSABLE, code); }
}
