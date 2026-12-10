package com.oozly.crawler.core.fetch;

import com.oozly.crawler.core.robots.RobotsPolicy;

import java.time.Instant;
import java.util.Optional;

/**
 * Port for obtaining and caching host robots.txt policies.
 */
public interface RobotsPolicyProvider {

    /**
     * Resolves the effective robots policy for a target host, or empty if robots.txt is temporarily unavailable (5xx).
     */
    Optional<RobotsPolicy> policyForHost(String scheme, String host, int port, Instant now);
}
