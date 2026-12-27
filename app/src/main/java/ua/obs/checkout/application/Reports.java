package ua.obs.checkout.application;

import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/** Reports are written with the change itself and repeated until obs-acquiring-service has taken them. */
@Service
public class Reports {
    private static final Logger LOG = LoggerFactory.getLogger(Reports.class);
    private static final Duration LEASE = Duration.ofMinutes(2);
    private final CheckoutStore store;
    private final PaymentReporter reporter;
    private final TransactionOperations tx;
    private final Clock clock;
    public Reports(CheckoutStore store, PaymentReporter reporter, TransactionOperations tx, Clock clock) { this.store = store; this.reporter = reporter; this.tx = tx; this.clock = clock; }

    /** False when nothing was due. */
    public boolean deliverNext() {
        var report = tx.execute(status -> store.claimReport(clock.instant(), clock.instant().plus(LEASE))).orElse(null);
        if (report == null) return false;
        boolean sent = reporter.send(report);
        if (!sent && report.tries() % 10 == 0) LOG.error("Report {} version {} is not accepted after {} tries", report.session().processingPaymentId(), report.version(), report.tries());
        var delay = Duration.ofSeconds(1L << Math.min(10, report.tries()));
        tx.executeWithoutResult(status -> { if (sent) store.delivered(report, clock.instant()); else store.retryReport(report, clock.instant().plus(delay)); });
        return true;
    }
}
