package com.oozly.crawler.core.security;

import org.apache.hc.client5.http.DnsResolver;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Prevents TOCTOU DNS rebinding by performing a single DNS lookup per host within a thread-local
 * request scope, validating every returned IP against SSRF rules, and pinning one validated IP.
 */
public final class PinningDnsResolver implements DnsResolver {

    private final DnsResolverPort dnsResolverPort;
    private final SsrfAddressValidator validator;
    private final ThreadLocal<Map<String, InetAddress[]>> scopeCache = new ThreadLocal<>();

    public PinningDnsResolver(DnsResolverPort dnsResolverPort, SsrfAddressValidator validator) {
        this.dnsResolverPort = dnsResolverPort;
        this.validator = validator;
    }

    public Scope openScope() {
        Map<String, InetAddress[]> existing = scopeCache.get();
        if (existing == null) {
            scopeCache.set(new HashMap<>());
            return () -> scopeCache.remove();
        }
        return () -> {
        };
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        Map<String, InetAddress[]> active = scopeCache.get();
        if (active != null && active.containsKey(host)) {
            return active.get(host).clone();
        }

        validator.validateHostname(host);
        InetAddress[] resolved = dnsResolverPort.resolveAll(host);
        if (resolved == null || resolved.length == 0) {
            throw new UnknownHostException("Empty DNS resolution for host: " + host);
        }
        try {
            validator.validateResolvedAddresses(host, Arrays.asList(resolved));
        } catch (SsrfPolicyException ex) {
            throw new UnknownHostException("SSRF policy blocked DNS resolution for " + host + ": " + ex.getMessage());
        }

        InetAddress[] pinned = new InetAddress[]{resolved[0]};
        if (active != null) {
            active.put(host, pinned);
        }
        return pinned.clone();
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        InetAddress[] resolved = resolve(host);
        return resolved[0].getHostName();
    }

    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
