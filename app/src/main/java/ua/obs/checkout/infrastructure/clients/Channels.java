package ua.obs.checkout.infrastructure.clients;

import io.grpc.ManagedChannel;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.AbstractStub;
import java.io.File;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/** mTLS channels. Retries are off: a card must never be charged by a transport that repeats calls. */
@Component
class Channels implements DisposableBean {
    final ManagedChannel acquiring, cardHost, threeDSecure;
    private final long deadlineMs;

    Channels(DependencyProperties config) {
        acquiring = open(config, config.acquiring()); cardHost = open(config, config.cardHost()); threeDSecure = open(config, config.threeDSecure()); deadlineMs = config.deadlineMs();
    }
    private static ManagedChannel open(DependencyProperties config, String address) {
        try {
            var tls = GrpcSslContexts.forClient().trustManager(new File(config.ca())).keyManager(new File(config.certificate()), new File(config.privateKey())).build();
            return NettyChannelBuilder.forTarget(address).sslContext(tls).maxInboundMessageSize(65_536).disableRetry().build();
        } catch (Exception invalid) { throw new IllegalStateException("Invalid mTLS configuration of a checkout dependency", invalid); }
    }
    <T extends AbstractStub<T>> T within(T stub) { return stub.withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS); }
    @Override public void destroy() { List.copyOf(Stream.of(acquiring, cardHost, threeDSecure).toList()).forEach(ManagedChannel::shutdownNow); }
}
