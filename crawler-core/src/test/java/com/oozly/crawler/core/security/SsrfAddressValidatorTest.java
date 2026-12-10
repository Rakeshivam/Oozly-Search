package com.oozly.crawler.core.security;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SsrfAddressValidatorTest {

    private final SsrfAddressValidator validator = new SsrfAddressValidator();

    @Test
    void shouldBlockLocalhostPrivateLinkLocalMetadataAndCgnatIpv4() throws UnknownHostException {
        List<String> blockedIps = List.of(
                "127.0.0.1",
                "127.10.0.5",
                "0.0.0.0",
                "10.0.0.1",
                "172.16.0.1",
                "172.31.255.254",
                "192.168.1.10",
                "169.254.169.254",
                "100.64.0.1",
                "224.0.0.1"
        );

        for (String ip : blockedIps) {
            InetAddress addr = InetAddress.getByName(ip);
            assertThat(validator.isPublicRoutableAddress(addr))
                    .as("Expected IP %s to be blocked", ip)
                    .isFalse();
        }
    }

    @Test
    void shouldBlockIpv6LoopbackLinkLocalUlaAndIpv4MappedIpv6() throws UnknownHostException {
        List<String> blockedIpv6 = List.of(
                "::1",
                "fe80::1",
                "fc00::1",
                "fd00:ec2::254",
                "::ffff:127.0.0.1",
                "::ffff:169.254.169.254",
                "::ffff:10.0.0.1"
        );

        for (String ip : blockedIpv6) {
            InetAddress addr = InetAddress.getByName(ip);
            assertThat(validator.isPublicRoutableAddress(addr))
                    .as("Expected IPv6 %s to be blocked", ip)
                    .isFalse();
        }
    }

    @Test
    void shouldAllowPublicRoutableAddresses() throws UnknownHostException {
        assertThat(validator.isPublicRoutableAddress(InetAddress.getByName("93.184.216.34"))).isTrue();
        assertThat(validator.isPublicRoutableAddress(InetAddress.getByName("1.1.1.1"))).isTrue();
        assertThat(validator.isPublicRoutableAddress(InetAddress.getByName("2606:2800:220:1:248:1893:25c8:1946"))).isTrue();
    }

    @Test
    void shouldRejectBlockedHostnames() {
        assertThatThrownBy(() -> validator.validateHostname("localhost"))
                .isInstanceOf(SsrfPolicyException.class);
        assertThatThrownBy(() -> validator.validateHostname("metadata.google.internal"))
                .isInstanceOf(SsrfPolicyException.class);
        assertThatThrownBy(() -> validator.validateHostname("db.internal"))
                .isInstanceOf(SsrfPolicyException.class);
    }

    @Test
    void shouldPreventDnsRebindingViaSingleLookupScopePinning() throws UnknownHostException {
        AtomicInteger dnsCalls = new AtomicInteger();
        DnsResolverPort rebindingDns = host -> {
            int attempt = dnsCalls.incrementAndGet();
            if (attempt == 1) {
                return new InetAddress[]{InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34})};
            }
            // Second lookup tries to swap to loopback (DNS rebinding attack).
            return new InetAddress[]{InetAddress.getByAddress(host, new byte[]{127, 0, 0, 1})};
        };

        PinningDnsResolver resolver = new PinningDnsResolver(rebindingDns, validator);
        try (PinningDnsResolver.Scope ignored = resolver.openScope()) {
            InetAddress[] first = resolver.resolve("rebind.example.com");
            InetAddress[] second = resolver.resolve("rebind.example.com");

            assertThat(dnsCalls.get()).isEqualTo(1);
            assertThat(first[0].getAddress()).containsExactly(93, (byte) 184, (byte) 216, 34);
            assertThat(second[0].getAddress()).containsExactly(93, (byte) 184, (byte) 216, 34);
        }
    }

    @Test
    void shouldRejectMixedPublicAndPrivateDnsRecords() {
        DnsResolverPort poisonedDns = host -> new InetAddress[]{
                InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34}),
                InetAddress.getByAddress(host, new byte[]{10, 0, 0, 5})
        };

        PinningDnsResolver resolver = new PinningDnsResolver(poisonedDns, validator);
        try (PinningDnsResolver.Scope ignored = resolver.openScope()) {
            assertThatThrownBy(() -> resolver.resolve("poison.example.com"))
                    .isInstanceOf(UnknownHostException.class);
        }
    }
}
