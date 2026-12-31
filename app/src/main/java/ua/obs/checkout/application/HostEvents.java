package ua.obs.checkout.application;

import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import ua.obs.checkout.domain.CheckoutProblem;
import ua.obs.checkout.domain.Session;

/** Changes of a payment after it was made. */
@Service
public class HostEvents {
    private final CheckoutStore store;
    private final CardHost host;
    private final TransactionOperations tx;
    private final Clock clock;
    public HostEvents(CheckoutStore store, CardHost host, TransactionOperations tx, Clock clock) { this.store = store; this.host = host; this.tx = tx; this.clock = clock; }

    public Session reversed(String processingPaymentId) {
        return tx.execute(status -> {
            var id = Session.idOf(processingPaymentId);
            var session = (id == null ? java.util.Optional.<Session>empty() : store.lock(id)).orElseThrow(() -> CheckoutProblem.notFound("PAYMENT_NOT_FOUND"));
            if (session.state() == Session.State.REVERSED) return session;
            if (session.state() != Session.State.PAID) throw CheckoutProblem.conflict("PAYMENT_NOT_PAID");
            var next = session.next(Session.State.REVERSED);
            store.update(next); store.report(next, store.latest(session.id()).orElseThrow(), clock.instant());
            return next;
        });
    }
    /**
     * Only what can never change is refused here: a refusal promises that no money was returned, and an earlier copy of this
     * refund may already be with the host. Payments made at terminals are unknown here and go straight to the host.
     */
    public byte[] refund(String processingPaymentId, String processingMerchantId, long amountMinor, String currency, byte[] request) {
        var id = Session.idOf(processingPaymentId);
        if (id != null) {
            var session = tx.execute(status -> store.find(id)).orElseThrow(() -> CheckoutProblem.unprocessable("PAYMENT_NOT_FOUND")); var order = session.order();
            if (session.state() == Session.State.OPEN) throw CheckoutProblem.unprocessable("PAYMENT_NOT_PAID");
            if (!order.processingMerchantId().equals(processingMerchantId) || !order.currency().equals(currency) || amountMinor < 1 || amountMinor > order.amountMinor()) throw CheckoutProblem.unprocessable("REFUND_MISMATCH");
        }
        return host.refund(request);
    }
    /** Only the host can prove anything: a refusal given here says nothing about an earlier copy of the refund. */
    public byte[] findRefund(byte[] request) { return host.findRefund(request); }
}
