package eionet.xmlconv.jobExecutor.utils;

import eionet.xmlconv.jobExecutor.exceptions.UnsafeUrlException;
import org.junit.Test;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * The worker must only download source files from public http(s) addresses (VG-015). A host that resolves to an internal address
 * is refused unless it is on the allow-list or is the XMLCONV application itself, whose address the worker always needs.
 */
public class SafeUrlGuardTest {

    /** A non-empty allow-list that contains none of the hosts used below: the check is on. */
    private static final String CHECK_ON = "trusted.example.org";
    private static final String CONVERTERS = "http://127.0.0.1:8086/";

    // ---------------------------------------------------------------- scheme

    @Test
    public void onlyHttpAndHttpsAreAccepted() throws Exception {
        assertRefused("file:///etc/passwd", CHECK_ON, "http");
        assertRefused("ftp://example.org/a.xml", CHECK_ON, "http");
        assertRefused("jar:file:/tmp/x.jar!/a.xml", CHECK_ON, "http");
    }

    @Test
    public void schemeCheckStaysOnWhenTheInternalAddressCheckIsOff() throws Exception {
        assertRefused("file:///etc/passwd", "", "http");
        assertRefused("file:///etc/passwd", null, "http");
    }

    @Test
    public void emptyAndMalformedUrlsAreRefused() throws Exception {
        assertRefused(null, CHECK_ON, "http");
        assertRefused("  ", CHECK_ON, "http");
        assertRefused("not a url", CHECK_ON, "http");
    }

    // ------------------------------------------------------ internal addresses

    @Test
    public void loopbackIsRefused() throws Exception {
        assertRefused("http://127.0.0.1:8080/a.xml", CHECK_ON, "internal");
        assertRefused("http://localhost/a.xml", CHECK_ON, "internal");
        assertRefused("http://[::1]:8080/a.xml", CHECK_ON, "internal");
    }

    @Test
    public void cloudMetadataAddressIsRefused() throws Exception {
        assertRefused("http://169.254.169.254/latest/meta-data/", CHECK_ON, "internal");
    }

    @Test
    public void privateNetworkAddressesAreRefused() throws Exception {
        assertRefused("http://10.0.0.5/a.xml", CHECK_ON, "internal");
        assertRefused("http://192.168.1.1/a.xml", CHECK_ON, "internal");
        assertRefused("http://172.16.0.9/a.xml", CHECK_ON, "internal");
    }

    @Test
    public void hostThatCannotBeResolvedIsRefused() throws Exception {
        assertRefused("http://no-such-host.invalid/a.xml", CHECK_ON, "resolve");
    }

    // --------------------------------------------------------------- allow-list

    @Test
    public void allowListedHostIsAccepted() throws Exception {
        SafeUrlGuard.check("http://127.0.0.1:8080/a.xml", "127.0.0.1", null);
        SafeUrlGuard.check("http://localhost:8080/a.xml", "trusted.example.org, localhost", null);
    }

    @Test
    public void allowListEntryWithLeadingDotCoversSubdomains() throws Exception {
        SafeUrlGuard.check("http://app.localhost/a.xml", ".localhost", null);
    }

    @Test
    public void allowListMatchesTheHostNameAsWritten() throws Exception {
        // 127.0.0.1 is the same machine as "localhost", but the allow-list names only "localhost"
        assertRefused("http://127.0.0.1:8080/a.xml", "localhost", "internal");
    }

    @Test
    public void emptyAllowListSwitchesTheInternalAddressCheckOff() throws Exception {
        SafeUrlGuard.check("http://127.0.0.1:8080/a.xml", "", null);
        SafeUrlGuard.check("http://127.0.0.1:8080/a.xml", null, null);
        SafeUrlGuard.check("http://10.0.0.5/a.xml", "  ", null);
    }

    // -------------------------------------------------- the XMLCONV application itself

    @Test
    public void theConvertersApplicationIsAlwaysAllowed() throws Exception {
        SafeUrlGuard.check("http://127.0.0.1:8086/getsource?ticket=t&source_url=http://x", CHECK_ON, CONVERTERS);
    }

    @Test
    public void otherPortsOnTheConvertersHostAreRefused() throws Exception {
        assertRefused("http://127.0.0.1:9200/_search", CHECK_ON, CONVERTERS, "internal");
    }

    @Test
    public void otherInternalHostsAreStillRefusedWhenConvertersIsSet() throws Exception {
        assertRefused("http://10.0.0.5:8086/a.xml", CHECK_ON, CONVERTERS, "internal");
    }

    @Test
    public void emptyOrBlankConvertersUrlAllowsNothingExtra() throws Exception {
        assertRefused("http://127.0.0.1:8086/a.xml", CHECK_ON, "", "internal");
        assertRefused("http://127.0.0.1:8086/a.xml", CHECK_ON, null, "internal");
    }

    // ----------------------------------------------------------------- helpers

    private static void assertRefused(String url, String allowList, String reasonKeyword) {
        assertRefused(url, allowList, null, reasonKeyword);
    }

    private static void assertRefused(String url, String allowList, String convertersUrl, String reasonKeyword) {
        try {
            SafeUrlGuard.check(url, allowList, convertersUrl);
            fail("Expected the URL to be refused: " + url);
        } catch (UnsafeUrlException expected) {
            assertTrue("Reason should mention '" + reasonKeyword + "' but was: " + expected.getMessage(),
                    expected.getMessage().toLowerCase().contains(reasonKeyword));
        }
    }
}
