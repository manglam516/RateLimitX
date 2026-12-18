package com.ratelimitx.route;

import java.net.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class Origins extends org.apache.hc.client5.http.SystemDefaultDnsResolver {
    private final Set<URI> approved = new HashSet<>();

    public Origins(@Value("${gateway.origins}") String origins) {
        if (origins.isBlank()) return; // Fail closed until an operator supplies destinations.
        for (String entry : origins.split(",", -1)) {
            URI uri;
            try {
                uri = URI.create(entry.strip());
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Invalid gateway origin");
            }
            String host = uri.getHost();
            if (host == null || uri.getScheme() == null || !Set.of("http", "https").contains(uri.getScheme())
                    || uri.getPort() < 1 || uri.getPort() > 65535 || uri.getRawUserInfo() != null
                    || !uri.getRawPath().isEmpty() || uri.getRawQuery() != null || uri.getFragment() != null
                    || uri.toString().length() > 512 || !host.matches("[A-Za-z0-9.-]+")
                    || host.toLowerCase(Locale.ROOT).startsWith("metadata") || host.startsWith("169.254.")
                    || host.equals("100.100.100.200") || host.equals("168.63.129.16")) {
                throw new IllegalArgumentException("Invalid gateway origin");
            }
            approved.add(uri);
        }
    }

    public boolean permits(String value) {
        try {
            URI uri = URI.create(value);
            if (value.length() > 512 || !approved.contains(uri)) return false;
            resolve(uri.getHost());
            return true;
        } catch (IllegalArgumentException | UnknownHostException ex) {
            return false;
        }
    }

    // Also check the actual address set supplied to the HTTP connection manager.
    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        if (approved.stream().noneMatch(origin -> origin.getHost().equalsIgnoreCase(host)))
            throw new UnknownHostException("Unapproved host");
        InetAddress[] addresses = super.resolve(host);
        boolean localName = !host.contains(".") || host.matches("[0-9.]+");
        for (InetAddress address : addresses) {
            boolean local = address.isLoopbackAddress() || address.isSiteLocalAddress()
                    || (address instanceof Inet6Address && (address.getAddress()[0] & 0xfe) == 0xfc);
            if (address.isLinkLocalAddress() || address.isAnyLocalAddress() || address.isMulticastAddress()
                    || (local && !localName)
                    || Set.of("100.100.100.200", "168.63.129.16").contains(address.getHostAddress()))
                throw new UnknownHostException("Disallowed destination address");
        }
        return addresses;
    }
}
