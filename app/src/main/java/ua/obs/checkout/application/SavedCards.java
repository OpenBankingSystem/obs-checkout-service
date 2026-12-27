package ua.obs.checkout.application;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import ua.obs.checkout.domain.CheckoutProblem;
import ua.obs.checkout.domain.SavedCard;
import ua.obs.checkout.domain.Texts;

/** Cards that buyers have let a shop keep. */
@Service
public class SavedCards {
    private final CheckoutStore store;
    private final CardHost host;
    private final CardSeal seal;
    private final TransactionOperations tx;
    public SavedCards(CheckoutStore store, CardHost host, CardSeal seal, TransactionOperations tx) { this.store = store; this.host = host; this.seal = seal; this.tx = tx; }

    public List<SavedCard> list(String processingMerchantId, String customerId) {
        if (!Texts.token(processingMerchantId, 64) || !Texts.token(customerId, 64)) throw CheckoutProblem.invalid("INVALID_CUSTOMER_ID");
        return tx.execute(status -> store.cards(processingMerchantId, customerId));
    }
    /** Unusable at once; the bank is told in the background. */
    public void delete(String processingMerchantId, String customerId, UUID id) { tx.executeWithoutResult(status -> store.delete(processingMerchantId, customerId, id)); }

    /** Moves tokens to the current key. Returns how many; when it is 0, the previous key is no longer needed. */
    public int reseal() {
        return tx.execute(status -> {
            var cards = store.cardsOfOtherKeys(seal.keyId(), 100);
            for (var card : cards) store.reseal(card.id(), seal.sealToken(card.id(), seal.openToken(card.id(), card.sealedToken())), seal.keyId());
            return cards.size();
        });
    }

    /** False when nothing is left or the bank is silent. */
    public boolean forgetNext() {
        var card = tx.execute(status -> store.nextDeleted()).orElse(null);
        if (card == null || !host.forget(seal.openToken(card.id(), card.sealedToken()))) return false;
        tx.executeWithoutResult(status -> store.forgotten(card.id()));
        return true;
    }
}
