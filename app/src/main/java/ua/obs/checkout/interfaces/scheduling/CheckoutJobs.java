package ua.obs.checkout.interfaces.scheduling;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ua.obs.checkout.application.Checkouts;
import ua.obs.checkout.application.Reports;
import ua.obs.checkout.application.SavedCards;

@Component
@ConditionalOnProperty(name = "checkout.jobs.enabled", havingValue = "true", matchIfMissing = true)
class CheckoutJobs {
    private final Checkouts checkouts;
    private final Reports reports;
    private final SavedCards cards;
    CheckoutJobs(Checkouts checkouts, Reports reports, SavedCards cards) { this.checkouts = checkouts; this.reports = reports; this.cards = cards; }
    @Scheduled(fixedDelayString = "PT1M") void resealCards() { while (cards.reseal() == 100) { } }
    @Scheduled(fixedDelayString = "PT30S") void forgetCards() { while (cards.forgetNext()) { } }
    @Scheduled(fixedDelayString = "PT5S") void resolveAttempts() { checkouts.resolve(); }
    @Scheduled(fixedDelayString = "PT0.5S") void sendReports() { for (int i = 0; i < 100 && reports.deliverNext(); i++) { } }
}
