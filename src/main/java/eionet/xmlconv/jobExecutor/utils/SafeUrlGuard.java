package eionet.xmlconv.jobExecutor.utils;

import eionet.xmlconv.jobExecutor.Properties;
import eionet.xmlconv.jobExecutor.exceptions.UnsafeUrlException;

import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * Decides whether the worker may download a source file from a URL, so that a caller cannot make the worker read local files or
 * reach internal network services (SSRF, VG-015). The rules are applied to the URL and again to every redirect it leads to:
 * <ul>
 * <li>only http and https are allowed, always;</li>
 * <li>the host must not resolve to a loopback, link-local (cloud metadata), private or otherwise internal address, unless the host
 * is on the allow-list or is the XMLCONV application itself. An empty allow-list switches this second check off.</li>
 * </ul>
 */
public final class SafeUrlGuard {

    private SafeUrlGuard() {
        // utility class
    }

    /**
     * Checks the URL against the configured allow-list ({@link Properties#internalHostsWhitelist}) and always allows the
     * XMLCONV application's own address ({@link Properties#convertersUrl}).
     *
     * @param url the URL to check
     * @throws UnsafeUrlException if the URL must not be fetched
     */
    public static void check(String url) throws UnsafeUrlException {
        check(url, Properties.internalHostsWhitelist, Properties.convertersUrl);
    }

    /**
     * @param url the URL to check
     * @param internalHostsWhitelist comma-separated hosts that may resolve to an internal address; a leading dot also covers
     *        subdomains; empty or null switches the internal-address check off
     * @param alwaysAllowedBaseUrl a URL whose host and port are always allowed (the XMLCONV application); may be empty
     * @throws UnsafeUrlException if the URL must not be fetched
     */
    public static void check(String url, String internalHostsWhitelist, String alwaysAllowedBaseUrl) throws UnsafeUrlException {
        if (url == null || url.trim().isEmpty()) {
            throw new UnsafeUrlException("No http(s) URL was given.");
        }

        URL parsed;
        try {
            parsed = new URL(url.trim());
        } catch (MalformedURLException e) {
            throw new UnsafeUrlException("The value is not a valid http(s) URL.");
        }

        String protocol = parsed.getProtocol().toLowerCase(Locale.ROOT);
        if (!protocol.equals("http") && !protocol.equals("https")) {
            throw new UnsafeUrlException("Only http and https URLs are allowed.");
        }

        String host = stripBrackets(parsed.getHost());
        if (host.isEmpty()) {
            throw new UnsafeUrlException("The URL has no host name; only http(s) URLs are allowed.");
        }

        if (internalHostsWhitelist == null || internalHostsWhitelist.trim().isEmpty()) {
            return; // internal-address check is switched off
        }
        if (isSameServer(parsed, alwaysAllowedBaseUrl) || isWhitelisted(host, internalHostsWhitelist)) {
            return;
        }

        // every address the name resolves to must be public, otherwise a name could hide an internal one among public ones
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new UnsafeUrlException("The host cannot be resolved.");
        }
        for (InetAddress address : addresses) {
            if (isInternal(address)) {
                throw new UnsafeUrlException("The URL points to an internal network address, which is not allowed.");
            }
        }
    }

    /** True when the URL has the same scheme, host and port as the always-allowed application URL. */
    private static boolean isSameServer(URL url, String baseUrl) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            return false;
        }
        try {
            URL base = new URL(baseUrl.trim());
            return base.getProtocol().equalsIgnoreCase(url.getProtocol())
                    && base.getHost().equalsIgnoreCase(url.getHost())
                    && effectivePort(base) == effectivePort(url);
        } catch (MalformedURLException e) {
            return false;
        }
    }

    private static int effectivePort(URL url) {
        return url.getPort() != -1 ? url.getPort() : url.getDefaultPort();
    }

    private static boolean isWhitelisted(String host, String whitelist) {
        String lowerHost = host.toLowerCase(Locale.ROOT);
        for (String entry : whitelist.split(",")) {
            String allowed = entry.trim().toLowerCase(Locale.ROOT);
            if (allowed.isEmpty()) {
                continue;
            }
            String bare = allowed.startsWith(".") ? allowed.substring(1) : allowed;
            if (lowerHost.equals(bare) || lowerHost.endsWith("." + bare)) {
                return true;
            }
        }
        return false;
    }

    static boolean isInternal(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        byte[] b = address.getAddress();
        if (b.length == 16) {
            return (b[0] & 0xfe) == 0xfc; // IPv6 unique-local fc00::/7
        }
        return (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64; // 100.64.0.0/10 carrier-grade NAT
    }

    private static String stripBrackets(String host) {
        if (host.startsWith("[") && host.endsWith("]")) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }
}
