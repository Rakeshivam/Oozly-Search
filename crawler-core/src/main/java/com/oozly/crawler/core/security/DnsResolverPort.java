package com.oozly.crawler.core.security;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * Port for DNS resolution so tests can deterministically simulate DNS rebinding and multi-A-record attacks.
 */
@FunctionalInterface
public interface DnsResolverPort {

    InetAddress[] resolveAll(String host) throws UnknownHostException;

    static DnsResolverPort systemDns() {
        return InetAddress::getAllByName;
    }
}
