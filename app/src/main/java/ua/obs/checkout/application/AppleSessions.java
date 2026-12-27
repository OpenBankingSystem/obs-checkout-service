package ua.obs.checkout.application;

/** Proves to Apple that this page belongs to a registered merchant. The answer goes to the browser untouched. */
public interface AppleSessions { String start(String displayName); }
