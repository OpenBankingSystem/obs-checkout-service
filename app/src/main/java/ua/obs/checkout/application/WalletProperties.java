package ua.obs.checkout.application;

import java.util.stream.Stream;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Each wallet is configured completely or not at all. */
@ConfigurationProperties("checkout.wallets")
public record WalletProperties(@DefaultValue Apple apple, @DefaultValue Google google) {
    /** certificate and privateKey: the merchant identity certificate. domainAssociation: the file with which Apple checks the domain. */
    public record Apple(String merchantId, String certificate, String privateKey, String domainAssociation, @DefaultValue("false") boolean sandbox) {
        public Apple { complete("apple", merchantId, certificate, privateKey, domainAssociation); }
        public boolean enabled() { return present(merchantId); }
    }
    /** gateway and gatewayMerchantId: as Google knows the bank's card host. merchantId is given by Google for production. */
    public record Google(String gateway, String gatewayMerchantId, String merchantId, @DefaultValue("false") boolean production) {
        public Google {
            complete("google", gateway, gatewayMerchantId);
            if (production && !present(merchantId)) throw new IllegalArgumentException("checkout.wallets.google.merchant-id is required for production");
        }
        public boolean enabled() { return present(gateway); }
    }
    private static boolean present(String value) { return value != null && !value.isBlank(); }
    private static void complete(String name, String... values) {
        long count = Stream.of(values).filter(WalletProperties::present).count();
        if (count != 0 && count != values.length) throw new IllegalArgumentException("Configure checkout.wallets." + name + " completely or not at all");
    }
}
