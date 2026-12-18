package eionet.xmlconv.jobExecutor.scriptExecution.services.impl.engines;

import com.sun.net.httpserver.HttpServer;
import eionet.xmlconv.jobExecutor.exceptions.ScriptExecutionException;
import eionet.xmlconv.jobExecutor.models.Script;
import eionet.xmlconv.jobExecutor.rabbitmq.model.WorkerJobInfoRabbitMQResponseMessage;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * VG-007 end to end: a whole QA job goes through the BaseX engine, as the worker runs it, with the script text a
 * caller supplied. The attack is a script that reads a local file; ordinary scripts over a source file must still run.
 */
public class BaseXLocalEngineQaScriptAttackTest {

    private HttpServer server;
    private File secret;
    private String sourceUrl;

    @Before
    public void setUp() throws Exception {
        secret = File.createTempFile("vg007-secret", ".txt");
        Files.write(secret.toPath(), "TOP-SECRET-CONTENT".getBytes(StandardCharsets.UTF_8));

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/source.xml", exchange -> {
            byte[] body = "<rows><row/><row/><row/></rows>".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/xml");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        sourceUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/source.xml";
    }

    @After
    public void tearDown() throws Exception {
        server.stop(0);
        Files.deleteIfExists(secret.toPath());
    }

    @Test
    public void scriptThatReadsALocalFileIsRefusedAndTheContentIsNotReturned() throws Exception {
        String uri = secret.toURI().toString();
        String[] attacks = {
                "declare namespace f = 'http://basex.org/modules/fetch'; f:text('" + uri + "')",
                "unparsed-text('" + uri + "')",
                "declare variable $source_url external; unparsed-text-lines('" + uri + "')",
        };
        for (String attack : attacks) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try {
                runJob(attack, out);
                Assert.fail("The script should have been refused: " + attack);
            } catch (ScriptExecutionException e) {
                Assert.assertTrue(e.getMessage(), e.getMessage().contains("not allowed on the worker"));
            }
            Assert.assertFalse(new String(out.toByteArray(), StandardCharsets.UTF_8).contains("TOP-SECRET-CONTENT"));
            Assert.assertFalse(resultFile.exists() && new String(Files.readAllBytes(resultFile.toPath()), StandardCharsets.UTF_8).contains("TOP-SECRET-CONTENT"));
        }
    }

    @Test
    public void ordinaryScriptOverTheSourceFileStillRuns() throws Exception {
        runJob("declare variable $source_url external; <result rows=\"{count(doc($source_url)//row)}\"/>", new ByteArrayOutputStream());
        String result = new String(Files.readAllBytes(resultFile.toPath()), StandardCharsets.UTF_8);
        Assert.assertTrue(result, result.contains("rows=\"3\""));
    }

    private File resultFile;

    private void runJob(String xquery, ByteArrayOutputStream out) throws Exception {
        resultFile = File.createTempFile("vg007-result", ".xml");
        resultFile.deleteOnExit();
        Script script = new Script(xquery, null, "xml");
        script.setScriptType(Script.SCRIPT_LANG_XQUERY3);
        script.setSrcFileUrl(sourceUrl);
        script.setStrResultFile(resultFile.getAbsolutePath());
        script.setJobId("vg007");
        new BaseXLocalEngineServiceImpl().getResult(script, out, new WorkerJobInfoRabbitMQResponseMessage());
    }
}
