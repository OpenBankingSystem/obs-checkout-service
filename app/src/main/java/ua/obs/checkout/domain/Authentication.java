package ua.obs.checkout.domain;

/** Result of EMV 3-D Secure. The value proves it to the issuer and is not kept. */
public record Authentication(String version, String status, String eci, String value, String directoryServerTransactionId) {
    public Authentication {
        if (version == null || !version.matches("2\\.[0-9]{1,2}(\\.[0-9]{1,2})?") || status == null || !status.matches("[YNUACRI]") || eci != null && !eci.matches("[0-9]{2}") || value != null && !value.matches("[A-Za-z0-9+/=]{1,64}")
                || directoryServerTransactionId != null && !Texts.token(directoryServerTransactionId, 64)) throw CheckoutProblem.unavailable("INVALID_THREE_D_SECURE_RESPONSE");
    }
    /** The buyer was authenticated, or the issuer answers for having no means to do so. */
    public boolean passed() { return (status.equals("Y") || status.equals("A")) && value != null; }
    /** The issuer said no: such a payment is never sent for authorization. */
    public boolean refused() { return status.equals("N") || status.equals("R"); }
    public boolean challenge() { return status.equals("C"); }
}
