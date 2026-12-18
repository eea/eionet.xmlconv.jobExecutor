package eionet.xmlconv.jobExecutor.scriptExecution.services.impl;

import eionet.xmlconv.jobExecutor.Constants;
import eionet.xmlconv.jobExecutor.Properties;
import eionet.xmlconv.jobExecutor.SpringApplicationContext;
import eionet.xmlconv.jobExecutor.exceptions.FollowRedirectException;
import eionet.xmlconv.jobExecutor.exceptions.ScriptExecutionException;
import eionet.xmlconv.jobExecutor.exceptions.UnsafeUrlException;
import eionet.xmlconv.jobExecutor.factories.HttpCacheClientFactory;
import eionet.xmlconv.jobExecutor.models.CustomURI;
import eionet.xmlconv.jobExecutor.scriptExecution.services.DataRetrieverService;
import eionet.xmlconv.jobExecutor.scriptExecution.services.HttpFileManagerService;
import eionet.xmlconv.jobExecutor.utils.SafeUrlGuard;
import eionet.xmlconv.jobExecutor.utils.Utils;
import org.apache.commons.lang3.StringUtils;
import org.apache.http.Header;
import org.apache.http.HttpEntity;
import org.apache.http.HttpHeaders;
import org.apache.http.client.cache.CacheResponseStatus;
import org.apache.http.client.cache.HttpCacheContext;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpHead;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.util.EntityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.DependsOn;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import javax.annotation.Resource;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.Hashtable;

@Service
@DependsOn({"cacheManager"})
public class HttpFileManagerServiceImpl implements HttpFileManagerService , EnvironmentAware {
    private static final Logger LOGGER = LoggerFactory.getLogger(HttpFileManagerService.class);
    /** Redirects followed by hand before giving up (VG-015: each one is checked, the HTTP clients must not follow any). */
    private static final int MAX_REDIRECTS = 5;
    private static final int DEFAULT_TIMEOUT_MS = 30000;
    private CloseableHttpClient client;
    private CloseableHttpResponse response;

    @Autowired
    private DataRetrieverService dataRetrieverService;

    Environment environment;

    @Autowired
    public HttpFileManagerServiceImpl() {
    }

    @PostConstruct
    void properlyInitialize(){
        LOGGER.info("Cache Temp Dir:"+  this.environment.getProperty("cache.temp.dir"));
         this.client = HttpCacheClientFactory.getInstance(this.environment);
    }

    public HttpFileManagerServiceImpl(CloseableHttpClient client){
        this.client = client;
    }

    /**
     * Fills outputstream with file content.
     * @param response Servlet response
     * @param ticket Authorization ticket
     * @param url File url
     * @throws IOException When an IO error occurs.
     * @throws URISyntaxException When the URL provided isn't a valid URI.
     */
    @Override
    public void getHttpResponse(HttpServletResponse response, String ticket, String url) throws IOException, URISyntaxException, ScriptExecutionException {
        CustomURI customURI = new CustomURI(url);
        String parsedURL = customURI.getHttpURL();
        HttpEntity entity = getFileEntity(parsedURL, ticket);

        String contentType = null;
        Header contentTypeHeader = entity.getContentType();
        if (contentTypeHeader != null) {
            contentType = contentTypeHeader.getValue();
        }
        long contentLength = entity.getContentLength();

        String contentEncoding = null;
        Header contentEncodingHeader = entity.getContentEncoding();
        if (contentEncodingHeader != null) {
            contentEncoding = contentEncodingHeader.getValue();
        }

        // If content type is null, then fall back to most likely content type
        if (contentType == null || "text/xml".equals(contentType)) {
            contentType = "text/xml;charset=utf-8";
        }
        // set response properties
        response.setContentType(contentType);
        response.setContentLengthLong(contentLength);
        /*response.setCharacterEncoding(contentEncoding);*/
        entity.writeTo(response.getOutputStream());
    }

    @Override
    public CloseableHttpResponse getHeaderResponse(String ticket, String url, boolean isTrustedMode) throws IOException, ScriptExecutionException {
        CloseableHttpClient headClient = HttpClientBuilder.create().disableContentCompression().disableRedirectHandling().build();
        String current = url;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            SafeUrlGuard.check(current);
            HttpHead httpHead = new HttpHead(current);
            httpHead.setConfig(noRedirectsConfig());

            if (  ! Utils.isNullStr(ticket) && isTrustedMode && isSameServer(url, current)) {
                httpHead.addHeader(HttpHeaders.AUTHORIZATION, " Basic " + ticket);
            }

            httpHead.addHeader(HttpHeaders.ACCEPT, "*/*");
            CloseableHttpResponse response = headClient.execute(httpHead);

            int statusCode = response.getStatusLine().getStatusCode();
            if (isRedirect(statusCode)) {
                Header location = response.getFirstHeader("Location");
                response.close();
                current = safeRedirectTarget(current, location == null ? null : location.getValue());
                continue;
            }
            if ( statusCode == 200)
                return response;
            else {
                response.close();
                throw new ScriptExecutionException("Remote file status code not ok: " + statusCode);
            }
        }
        throw new UnsafeUrlException("Too many redirects.");
    }

    @Override
    public long getSourceURLSize(String ticket, String url, boolean isTrustedMode) {
        try {
            return Long.parseLong(getHeaderResponse(ticket, url, isTrustedMode).getFirstHeader("Content-Length").getValue() );
        } catch (Exception e) {
            LOGGER.error( "ERROR Retrieving Content Length for " + url , e );
            return -1;
        }
    }

    @Override
    public String getSourceUrlWithTicket(String ticket, String sourceUrl, boolean isTrustedMode) throws URISyntaxException, ScriptExecutionException {
        CustomURI uri = new CustomURI(sourceUrl);
        String parsedURL = uri.getHttpURL();
        if (Utils.isNullStr(ticket) && isTrustedMode) {
            ticket = getHostAuthentication(uri.getHost());
        }
        StringBuffer url = new StringBuffer();
        if (isTrustedMode && !Utils.isNullStr(ticket)) {
            /**
             * XXX: the purpose of the next line is to bypass any load balancer. Load balancers can have small timeouts which
             * can result in broken http transfers. We obviously need a better solution.
             */

            url.append(Properties.convertersUrl);
            url.append(Constants.GETSOURCE_URL);
            url.append("?");
            url.append(Constants.TICKET_PARAM);
            url.append("=");
            url.append(ticket);
            url.append("&");
            url.append(Constants.SOURCE_URL_PARAM);
            url.append("=");
            url.append(parsedURL);
        } else {
            url.append(parsedURL);
        }
        return url.toString();
    }

    /**
     * Opens stream to file url.
     * @param srcUrl File Url
     * @param ticket Authorization ticket
     * @param isTrustedMode Request is from a trusted source.
     * @return File input stream
     * @throws IOException When an IO error occurs.
     * @throws URISyntaxException When the URL provided isn't a valid URI.
     */
    @Override
    public InputStream getInputStream(String srcUrl, String ticket, boolean isTrustedMode) throws IOException, URISyntaxException {
        CustomURI customURL = new CustomURI(srcUrl);
        String first = customURL.getRawURL().toString();
        if (ticket == null && isTrustedMode) {
            ticket = getHostAuthentication(customURL.getHost());
        }
        String current = first;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            SafeUrlGuard.check(current);
            HttpURLConnection uc = (HttpURLConnection) new URL(current).openConnection();
            uc.setInstanceFollowRedirects(false);
            uc.setConnectTimeout(timeoutMs("http.connect.timeout"));
            uc.setReadTimeout(timeoutMs("http.socket.timeout"));
            uc.addRequestProperty("Accept", "*/*");

            if (ticket != null && isSameServer(first, current)) {
                // String auth = Utils.getEncodedAuthentication(user,pwd);
                uc.addRequestProperty("Authorization", " Basic " + ticket);
            }

            int statusCode = uc.getResponseCode();
            if (isRedirect(statusCode)) {
                String location = uc.getHeaderField("Location");
                uc.disconnect();
                current = safeRedirectTarget(current, location);
                continue;
            }
            LOGGER.info("Opened stream to file: " + current);
            return uc.getInputStream();
        }
        throw new UnsafeUrlException("Too many redirects.");
    }

    /**
     * Opens Stream to file URL
     * @param url File url
     * @param ticket Authorization ticket
     * @param isTrustedMode Request is from a trusted source.
     * @return File input stream
     * @throws IOException When an IO error occurs.
     * @throws URISyntaxException When the URL provided isn't a valid URI.
     */
    @Override
    public InputStream getFileInputStream(String url, String ticket, boolean isTrustedMode) throws IOException, URISyntaxException, ScriptExecutionException {
        CustomURI customURL = new CustomURI(url);
        String parsedUrl = customURL.getHttpURL();
        if (ticket == null && isTrustedMode) {
            ticket = getHostAuthentication(customURL.getHost());
        }
        HttpEntity entity = getFileEntity(parsedUrl, ticket);
        if (entity != null) {
            return entity.getContent();
        }
        return null;
    }

    @Override
    public byte[] getFileByteArray(String url, String ticket, boolean isTrustedMode) throws URISyntaxException, ScriptExecutionException, IOException {
        CustomURI customURL = new CustomURI(url);
        String parsedUrl = customURL.getHttpURL();
        if (ticket == null && isTrustedMode) {
            ticket = getHostAuthentication(customURL.getHost());
        }
        HttpEntity entity = getFileEntity(parsedUrl, ticket);
        if (entity != null) {
            return EntityUtils.toByteArray(entity);
        }
        return null;
    }

    /**
     * Returns response entity that should include the requested file content.
     * @param url File url
     * @param ticket Authorization ticket
     * @return Entity
     * @throws IOException When an IO error occurs.
     * @throws URISyntaxException When the URL provided isn't a valid URI.
     */
    private HttpEntity getFileEntity(String url, String ticket) throws IOException, URISyntaxException {
        if (StringUtils.contains(url, Constants.SOURCE_URL_PARAM)) {
            LOGGER.error("File proxy URL detected: " + url);
            throw new URISyntaxException(url, "File proxy URL detected, aborting download");
        }
        String current = url;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            SafeUrlGuard.check(current);
            LOGGER.info("Start to download file: " + current);
            HttpCacheContext context = HttpCacheContext.create();
            HttpGet httpget = new HttpGet(current);
            httpget.setConfig(noRedirectsConfig());
            if (ticket != null && isSameServer(url, current)) {
                httpget.addHeader(HttpHeaders.AUTHORIZATION, " Basic " + ticket);
            }
            httpget.addHeader(HttpHeaders.ACCEPT, "*/*");
            httpget.addHeader(HttpHeaders.ACCEPT_ENCODING, "gzip");
            response = client.execute(httpget, context);

            CacheResponseStatus responseStatus = context.getCacheResponseStatus();
            if (responseStatus == null) {
                LOGGER.info("The response did not come through a cache.");
            } else {
                switch (responseStatus) {
                    case VALIDATED:
                        LOGGER.info("The response was generated from the cache after validating the entry with the origin server.");
                        break;
                    case CACHE_MISS:
                        LOGGER.info("Entry not found in cache.");
                        break;
                    default:
                        LOGGER.info("Response from cache: " + responseStatus);
                }
            }
            int statusCode = response.getStatusLine().getStatusCode();
            if (isRedirect(statusCode)) {
                Header location = response.getFirstHeader("Location");
                response.close();
                current = safeRedirectTarget(current, location == null ? null : location.getValue());
                continue;
            }
            if (statusCode == HttpServletResponse.SC_OK) {
                return response.getEntity();
            } else {
                throw new IOException("The file could not be retrieved");
            }
        }
        throw new UnsafeUrlException("Too many redirects.");
    }

    @Override
    public void closeQuietly() {
        try {
            if (response != null) {
                response.close();
            }
        } catch (IOException e) {
            LOGGER.error("Could not close resource: " + e);
        }
    }

    private String getHostAuthentication(String host) {
        try {
            return dataRetrieverService.getHostAuthentication(host);
        } catch (Exception e) {
            LOGGER.error("Error when retrieving host authentication from converters " + e.getMessage());
            LOGGER.error("Conversion proceeded");
        }
        return null;
    }

    /**
     * @param url the Url to check for redirection
     * @return url the Url redirected if required
     * */
    @Override
    public URL followUrlRedirectIfNeeded(URL url) throws FollowRedirectException {

        LOGGER.info("Checking URL:"+ url.toString()+" for redirects.");
        try {
            SafeUrlGuard.check(url.toString());
            HttpURLConnection con = (HttpURLConnection)(url.openConnection());
            con.setInstanceFollowRedirects(false);
            con.setConnectTimeout(timeoutMs("http.connect.timeout"));
            con.setReadTimeout(timeoutMs("http.socket.timeout"));
            con.connect();
            int responseCode = con.getResponseCode();
            LOGGER.info("URL Redirection Mechanism Response Code :"+ responseCode);
            if (isRedirect(responseCode)) {
                String location = con.getHeaderField( "Location" );
                LOGGER.info("Redirect Location is:"+location);
                con.disconnect();
                return new URL(safeRedirectTarget(url.toString(), location));
            }
        } catch (IOException e) {
            // an UnsafeUrlException (a refused URL or redirect target) stays reachable as the cause
            throw new FollowRedirectException("Error trying to invoke Server with Url:"+url.toString(), e);
        }
        return url;
    }

    private static boolean isRedirect(int statusCode) {
        return statusCode == 301 || statusCode == 302 || statusCode == 303 || statusCode == 307 || statusCode == 308;
    }

    /**
     * Turns the Location header of a redirect into an absolute URL (it may be relative to the URL that sent it) and refuses it
     * if it is not safe to fetch.
     */
    private static String safeRedirectTarget(String from, String location) throws UnsafeUrlException {
        if (Utils.isNullStr(location)) {
            throw new UnsafeUrlException("The server sent a redirect without a target.");
        }
        String target;
        try {
            target = new URL(new URL(from), location.trim()).toString();
        } catch (MalformedURLException e) {
            throw new UnsafeUrlException("The server sent a redirect to an invalid URL.");
        }
        SafeUrlGuard.check(target);
        return target;
    }

    /** True when both URLs have the same scheme, host and port: the login ticket must not be sent anywhere else. */
    private static boolean isSameServer(String first, String other) {
        try {
            URL a = new URL(first);
            URL b = new URL(other);
            return a.getProtocol().equalsIgnoreCase(b.getProtocol()) && a.getHost().equalsIgnoreCase(b.getHost())
                    && (a.getPort() != -1 ? a.getPort() : a.getDefaultPort()) == (b.getPort() != -1 ? b.getPort() : b.getDefaultPort());
        } catch (MalformedURLException e) {
            return false;
        }
    }

    /**
     * Request settings that stop the HTTP client from following redirects, so that every redirect target can be checked first.
     * Set on each request, so the safety does not depend on how the client was built. Timeouts are the configured ones.
     */
    private RequestConfig noRedirectsConfig() {
        return RequestConfig.custom()
                .setRedirectsEnabled(false)
                .setSocketTimeout(timeoutMs("http.socket.timeout"))
                .setConnectTimeout(timeoutMs("http.connect.timeout"))
                .build();
    }

    private int timeoutMs(String property) {
        Integer configured = environment == null ? null : environment.getProperty(property, Integer.class);
        return configured != null ? configured : DEFAULT_TIMEOUT_MS;
    }

    @Override
    public void setEnvironment(Environment environment) {
        this.environment= environment;
    }
}
