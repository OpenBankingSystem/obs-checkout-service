package ua.obs.checkout.domain;

/** What is charged: a card entered on the page or a token of the bank. */
public sealed interface Funding permits Card, BankToken {
    String masked();
    String scheme();
}
