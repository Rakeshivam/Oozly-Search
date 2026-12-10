package com.oozly.crawler.core.security;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Validates hostnames and resolved IPv4/IPv6 addresses against SSRF and metadata attacks.
 */
public final class SsrfAddressValidator {

    private static final Set<String> BLOCKED_HOSTNAMES = Set.of(
            "localhost",
            "localhost.localdomain",
            "ip6-localhost",
            "ip6-loopback",
            "metadata.google.internal",
            "metadata.goog",
            "169.254.169.254"
    );

    private final boolean allowLoopbackForTest;

    public SsrfAddressValidator() {
        this(false);
    }

    public SsrfAddressValidator(boolean allowLoopbackForTest) {
        this.allowLoopbackForTest = allowLoopbackForTest;
    }

    public void validateHostname(String host) {
        if (host == null || host.isBlank()) {
            throw new SsrfPolicyException("Blank host rejected by SSRF policy");
        }
        String lower = host.toLowerCase(Locale.ROOT);
        if (!allowLoopbackForTest && BLOCKED_HOSTNAMES.contains(lower)) {
            throw new SsrfPolicyException("Blocked internal/metadata hostname: " + host);
        }
        if (!allowLoopbackForTest && (lower.endsWith(".localhost") || lower.endsWith(".local") || lower.endsWith(".internal"))) {
            throw new SsrfPolicyException("Blocked internal domain suffix: " + host);
        }
    }

    public void validateResolvedAddresses(String host, List<InetAddress> addresses) {
        validateHostname(host);
        if (addresses == null || addresses.isEmpty()) {
            throw new SsrfPolicyException("No resolved IP addresses for host: " + host);
        }
        for (InetAddress address : addresses) {
            validateAddress(host, address);
        }
    }

    public void validateAddress(String host, InetAddress address) {
        if (address == null) {
            throw new SsrfPolicyException("Null IP address for host: " + host);
        }
        if (allowLoopbackForTest && address.isLoopbackAddress()) {
            return;
        }
        if (!isPublicRoutableAddress(address)) {
            throw new SsrfPolicyException("Blocked non-public IP " + address.getHostAddress() + " for host " + host);
        }
    }

    public boolean isPublicRoutableAddress(InetAddress address) {
        if (address == null) {
            return false;
        }
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }

        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            return isPublicIpv4(raw);
        }
        if (raw.length == 16) {
            // Inspect IPv4-mapped IPv6 addresses (::ffff:a.b.c.d) explicitly.
            if (isIpv4MappedIpv6(raw)) {
                byte[] v4 = new byte[]{raw[12], raw[13], raw[14], raw[15]};
                try {
                    InetAddress mappedV4 = InetAddress.getByAddress(v4);
                    return isPublicRoutableAddress(mappedV4);
                } catch (UnknownHostException ex) {
                    return false;
                }
            }
            return isPublicIpv6((Inet6Address) address, raw);
        }
        return false;
    }

    private static boolean isPublicIpv4(byte[] raw) {
        int b0 = raw[0] & 0xFF;
        int b1 = raw[1] & 0xFF;
        int b2 = raw[2] & 0xFF;

        // 0.0.0.0/8 ("This host on this network")
        if (b0 == 0) {
            return false;
        }
        // 10.0.0.0/8 (RFC 1918)
        if (b0 == 10) {
            return false;
        }
        // 100.64.0.0/10 (Carrier-grade NAT / Shared Address Space)
        if (b0 == 100 && (b1 >= 64 && b1 <= 127)) {
            return false;
        }
        // 127.0.0.0/8 (Loopback)
        if (b0 == 127) {
            return false;
        }
        // 169.254.0.0/16 (Link-local and Cloud Metadata IMDS)
        if (b0 == 169 && b1 == 254) {
            return false;
        }
        // 172.16.0.0/12 (RFC 1918)
        if (b0 == 172 && (b1 >= 16 && b1 <= 31)) {
            return false;
        }
        // 192.0.0.0/24 (IETF Protocol Assignments) & 192.0.2.0/24 (TEST-NET-1)
        if (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) {
            return false;
        }
        // 192.168.0.0/16 (RFC 1918)
        if (b0 == 192 && b1 == 168) {
            return false;
        }
        // 198.18.0.0/15 (Benchmarking) & 198.51.100.0/24 (TEST-NET-2)
        if (b0 == 198 && ((b1 == 18 || b1 == 19) || (b1 == 51 && b2 == 100))) {
            return false;
        }
        // 203.0.113.0/24 (TEST-NET-3)
        if (b0 == 203 && b1 == 0 && b2 == 113) {
            return false;
        }
        // 224.0.0.0/4 (Multicast) and 240.0.0.0/4 (Reserved / Broadcast)
        if (b0 >= 224) {
            return false;
        }
        return true;
    }

    private static boolean isPublicIpv6(Inet6Address address, byte[] raw) {
        int b0 = raw[0] & 0xFF;
        int b1 = raw[1] & 0xFF;

        // Unique Local Addresses fc00::/7 (includes fd00:ec2::254 AWS IMDSv2)
        if ((b0 & 0xFE) == 0xFC) {
            return false;
        }
        // Site-local deprecated fec0::/10
        if (b0 == 0xFE && (b1 & 0xC0) == 0xC0) {
            return false;
        }
        // Link-local fe80::/10
        if (b0 == 0xFE && (b1 & 0xC0) == 0x80) {
            return false;
        }
        // Documentation prefix 2001:db8::/32
        if (b0 == 0x20 && b1 == 0x01 && (raw[2] & 0xFF) == 0x0D && (raw[3] & 0xFF) == 0xB8) {
            return false;
        }
        return !address.isMCSiteLocal() && !address.isMCNodeLocal() && !address.isMCLinkLocal();
    }

    private static boolean isIpv4MappedIpv6(byte[] raw) {
        for (int i = 0; i < 10; i++) {
            if (raw[i] != 0) {
                return false;
            }
        }
        return (raw[10] & 0xFF) == 0xFF && (raw[11] & 0xFF) == 0xFF;
    }
}
