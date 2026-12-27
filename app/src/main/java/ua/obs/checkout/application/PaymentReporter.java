package ua.obs.checkout.application;

/** Tells obs-acquiring-service what happened. False when it has to be repeated. */
public interface PaymentReporter { boolean send(CheckoutStore.Report report); }
