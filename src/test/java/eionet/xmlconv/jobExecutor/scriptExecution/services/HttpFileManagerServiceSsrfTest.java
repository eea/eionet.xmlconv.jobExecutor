package eionet.xmlconv.jobExecutor.scriptExecution.services;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import eionet.xmlconv.jobExecutor.Properties;
import eionet.xmlconv.jobExecutor.exceptions.UnsafeUrlException;
import eionet.xmlconv.jobExecutor.scriptExecution.services.impl.HttpFileManagerServiceImpl;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.cache.CachingHttpClients;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeFalse;
import static org.junit.Assume.assumeTrue;

/**
 * Every way the worker downloads a QA source file must refuse internal addresses, non-http schemes and redirects to them (VG-015).
 *
 * The tests use the real service and a real caching Apache client, as in production,, which follows redirects on its own, so they also prove that the
 * service does not depend on how the client is configured. A throwaway HTTP server on the loopback address plays the source site.
 * Because loopback is "internal", tests that need a download to succeed put it on the allow-list.
 */
@RunWith(Parameterized.class)
public class HttpFileManagerServiceSsrfTest {

    /** What every fetcher returns for the content of /data (the redirect follower returns the URL it ended on). */
    private static final String CONTENT = "imported content";
    /** A non-empty allow-list that does not contain the test server: the check is on and loopback is not trusted. */
    private static final String CHECK_ON = "trusted.example.org";

    /** One of the service's ways of downloading a file. */
    interface Fetcher {
        String fetch(HttpFileManagerService service, String url) throws Exception;
    }

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> fetchers() {
        return Arrays.asList(new Object[][] {
                {"getFileByteArray", (Fetcher) (s, url) -> new String(s.getFileByteArray(url, null, false), StandardCharsets.UTF_8)},
                {"getFileInputStream", (Fetcher) (s, url) -> read(s.getFileInputStream(url, null, false))},
                {"getInputStream", (Fetcher) (s, url) -> read(s.getInputStream(url, null, false))},
                {"getHeaderResponse", (Fetcher) (s, url) -> {
                    try (CloseableHttpResponse response = s.getHeaderResponse(null, url, false)) {
                        return CONTENT; // reaching here means the server was contacted and answered 200
                    }
                }},
                {"followUrlRedirectIfNeeded", (Fetcher) (s, url) -> {
                    URL end = s.followUrlRedirectIfNeeded(new URL(url));
                    return end.getPath().equals("/data") ? CONTENT : end.toString();
                }},
        });
    }

    private final String name;
    private final Fetcher fetcher;

    private HttpServer server;
    private int port;
    private CloseableHttpClient client;
    private HttpFileManagerService service;
    private String savedWhitelist;
    private String savedConvertersUrl;

    public HttpFileManagerServiceSsrfTest(String name, Fetcher fetcher) {
        this.name = name;
        this.fetcher = fetcher;
    }

    @Before
    public void setUp() throws IOException {
        savedWhitelist = Properties.internalHostsWhitelist;
        savedConvertersUrl = Properties.convertersUrl;

        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        port = server.getAddress().getPort();
        server.createContext("/data", exchange -> reply(exchange, 200, CONTENT));
        server.createContext("/redirect-to-loopback-ip", exchange -> redirect(exchange, "http://127.0.0.1:" + port + "/data"));
        server.createContext("/redirect-to-file", exchange -> redirect(exchange, "file:///etc/passwd"));
        server.createContext("/redirect-to-metadata", exchange -> redirect(exchange, "http://169.254.169.254/latest/meta-data/"));
        server.createContext("/redirect-chain-ok", exchange -> redirect(exchange, "http://localhost:" + port + "/data"));
        server.createContext("/loop", exchange -> redirect(exchange, "http://localhost:" + port + "/loop"));
        server.createContext("/redirect-to-echo", exchange -> redirect(exchange, "http://127.0.0.1:" + port + "/echo-auth"));
        server.createContext("/echo-auth", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            reply(exchange, 200, "Authorization=" + auth);
        });
        server.start();

        // like the production client: a caching client, which follows redirects on its own unless told otherwise
        client = CachingHttpClients.createMemoryBound();
        service = new HttpFileManagerServiceImpl(client);
    }

    @After
    public void tearDown() throws IOException {
        service.closeQuietly();
        client.close();
        server.stop(0);
        Properties.internalHostsWhitelist = savedWhitelist;
        Properties.convertersUrl = savedConvertersUrl;
    }

    // ---------------------------------------------------------------- scheme

    @Test
    public void fileUrlIsRefused() throws Exception {
        Properties.internalHostsWhitelist = CHECK_ON;
        assertRefused("file:///etc/passwd", "http");
    }

    @Test
    public void fileUrlIsRefusedEvenWhenTheInternalAddressCheckIsOff() throws Exception {
        Properties.internalHostsWhitelist = "";
        assertRefused("file:///etc/passwd", "http");
    }

    // ------------------------------------------------------ internal addresses

    @Test
    public void loopbackAddressIsRefused() throws Exception {
        Properties.internalHostsWhitelist = CHECK_ON;
        assertRefused("http://127.0.0.1:" + port + "/data", "internal");
    }

    @Test
    public void cloudMetadataAddressIsRefused() throws Exception {
        Properties.internalHostsWhitelist = CHECK_ON;
        assertRefused("http://169.254.169.254/latest/meta-data/", "internal");
    }

    // --------------------------------------------------------------- redirects

    @Test
    public void redirectToAnInternalAddressIsRefused() throws Exception {
        // the first URL is on the allow-list ("localhost"), where it redirects to is not ("127.0.0.1")
        Properties.internalHostsWhitelist = "localhost";
        assertRefused("http://localhost:" + port + "/redirect-to-loopback-ip", "internal");
    }

    @Test
    public void redirectToTheMetadataAddressIsRefused() throws Exception {
        Properties.internalHostsWhitelist = "localhost";
        assertRefused("http://localhost:" + port + "/redirect-to-metadata", "internal");
    }

    @Test
    public void redirectToAFileUrlIsRefused() throws Exception {
        Properties.internalHostsWhitelist = "localhost";
        assertRefused("http://localhost:" + port + "/redirect-to-file", "http");
    }

    @Test
    public void redirectBetweenAllowedHostsIsFollowed() throws Exception {
        Properties.internalHostsWhitelist = "localhost";
        assertEquals(CONTENT, fetcher.fetch(service, "http://localhost:" + port + "/redirect-chain-ok"));
    }

    // ------------------------------------------------------------ normal use

    @Test
    public void allowListedHostReturnsItsContent() throws Exception {
        Properties.internalHostsWhitelist = "127.0.0.1";
        assertEquals(CONTENT, fetcher.fetch(service, "http://127.0.0.1:" + port + "/data"));
    }

    @Test
    public void emptyAllowListSwitchesTheInternalAddressCheckOff() throws Exception {
        Properties.internalHostsWhitelist = "";
        assertEquals(CONTENT, fetcher.fetch(service, "http://127.0.0.1:" + port + "/data"));
    }

    @Test
    public void theConvertersApplicationIsAlwaysReachable() throws Exception {
        // the worker downloads sources through XMLCONV's own address, which is internal
        Properties.internalHostsWhitelist = CHECK_ON;
        Properties.convertersUrl = "http://127.0.0.1:" + port + "/";
        assertEquals(CONTENT, fetcher.fetch(service, "http://127.0.0.1:" + port + "/data"));
    }

    // ------------------------------------------- behaviours of the fetching methods only

    @Test
    public void endlessRedirectsAreStopped() throws Exception {
        Properties.internalHostsWhitelist = "localhost";
        // followUrlRedirectIfNeeded follows a single hop by design and never fetches the content
        assumeFalse(name.equals("followUrlRedirectIfNeeded"));
        assertRefused("http://localhost:" + port + "/loop", "redirect");
    }

    @Test
    public void theTicketIsNotSentToAnotherHostAfterARedirect() throws Exception {
        Properties.internalHostsWhitelist = "localhost,127.0.0.1";
        // only these two methods take a ticket
        assumeTrue(name.equals("getFileByteArray") || name.equals("getInputStream"));
        String body;
        String url = "http://localhost:" + port + "/redirect-to-echo";
        if (name.equals("getFileByteArray")) {
            body = new String(service.getFileByteArray(url, "secret-ticket", false), StandardCharsets.UTF_8);
        } else {
            body = read(service.getInputStream(url, "secret-ticket", false));
        }
        assertTrue("The other host should have been reached: " + body, body.startsWith("Authorization="));
        assertFalse("The ticket was forwarded to another host: " + body, body.contains("secret-ticket"));
    }

    // ----------------------------------------------------------------- helpers

    /** The download must be refused with an UnsafeUrlException (possibly wrapped) whose message mentions the given word. */
    private void assertRefused(String url, String reasonKeyword) {
        try {
            String got = fetcher.fetch(service, url);
            fail("Expected the URL to be refused, but the fetch returned: " + got);
        } catch (Exception e) {
            for (Throwable t = e; t != null; t = t.getCause()) {
                if (t instanceof UnsafeUrlException) {
                    assertTrue("Reason should mention '" + reasonKeyword + "' but was: " + t.getMessage(),
                            t.getMessage().toLowerCase().contains(reasonKeyword));
                    return;
                }
            }
            throw new AssertionError("Expected an UnsafeUrlException but got: " + e, e);
        }
    }

    private static String read(InputStream in) throws IOException {
        try (InputStream stream = in) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (exchange.getRequestMethod().equalsIgnoreCase("HEAD")) {
            exchange.getResponseHeaders().add("Content-Length", String.valueOf(bytes.length));
            exchange.sendResponseHeaders(status, -1);
        } else {
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    private static void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().add("Location", location);
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }
}
