package com.instanceguard.detector.rules;

/** Shared helpers for interpreting network exposure and evidence keys. */
public final class NetworkExposure {

    private static final String IPV4_ANY = "0.0.0.0/0";
    private static final String IPV6_ANY = "::/0";

    private NetworkExposure() {
    }

    /** True only for an unrestricted route (IPv4 or IPv6 any-address CIDR). */
    public static boolean isWorldOpen(String cidr) {
        if (cidr == null) {
            return false;
        }
        String normalized = cidr.trim();
        return IPV4_ANY.equals(normalized) || IPV6_ANY.equals(normalized);
    }
}
