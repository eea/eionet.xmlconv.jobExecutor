package eionet.xmlconv.jobExecutor.scriptExecution.services.impl.engines;

import eionet.xmlconv.jobExecutor.exceptions.ScriptExecutionException;
import org.basex.core.Context;
import org.basex.query.QueryProcessor;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * The attacks from VG-007 (fetching local files and running programs from an XQuery QA script) must be refused,
 * while the XQuery that real QA scripts use must still run in the context the worker gives them.
 */
public class QueryGuardTest {

    private Context mainContext;
    private Context context;

    @Before
    public void setUp() throws Exception {
        mainContext = new Context();
        context = new BaseXLocalEngineServiceImpl().createQueryContext(mainContext);
    }

    @After
    public void tearDown() {
        mainContext.close();
    }

    // ---- refused

    @Test
    public void refusesFetchingALocalFileAsText() throws Exception {
        assertRefused("declare namespace f = 'http://basex.org/modules/fetch'; f:text('file:///etc/hostname')", "fetch:");
    }

    @Test
    public void refusesTheFetchModuleWhateverPrefixTheScriptDeclares() throws Exception {
        assertRefused("declare namespace zzz = 'http://basex.org/modules/fetch'; zzz:binary('file:///etc/hostname')", "fetch:");
    }

    @Test
    public void refusesUnparsedText() throws Exception {
        assertRefused("unparsed-text('file:///etc/hostname')", "unparsed-text");
        assertRefused("fn:unparsed-text-lines('file:///etc/hostname')", "unparsed-text-lines");
        assertRefused("unparsed-text-available('file:///etc/hostname')", "unparsed-text-available");
    }

    @Test
    public void refusesRunningAProgram() throws Exception {
        assertRefused("declare namespace p = 'http://basex.org/modules/proc'; p:system('id')", "proc:");
    }

    @Test
    public void refusesFileModule() throws Exception {
        assertRefused("declare namespace f = 'http://expath.org/ns/file'; f:list('/')", "file:");
    }

    @Test
    public void refusesEvaluatingAnotherQuery() throws Exception {
        assertRefused("xquery:eval('1')", "xquery:");
    }

    @Test
    public void refusesLookingUpAFunctionByName() throws Exception {
        assertRefused("let $f := function-lookup(xs:QName('Q{http://basex.org/modules/fetch}text'), 1) return $f('file:///etc/hostname')",
                "function-lookup");
    }

    @Test
    public void refusesJavaBinding() throws Exception {
        assertRefused("declare namespace j = 'java:java.lang.Runtime'; j:getRuntime()", "Q{java:");
    }

    @Test
    public void refusesTheCallInsideAFunctionTheScriptDeclares() throws Exception {
        assertRefused("declare function local:read($u) { unparsed-text($u) }; declare function local:go($u) { local:read($u) }; local:go('file:///etc/hostname')",
                "unparsed-text");
    }

    @Test
    public void refusesTheCallThroughANamedFunctionReference() throws Exception {
        assertRefused("declare namespace f = 'http://basex.org/modules/fetch'; let $g := f:text#1 return $g('file:///etc/hostname')", "fetch:");
    }

    // ---- still works

    @Test
    public void ordinaryQueryIsAccepted() throws Exception {
        Assert.assertEquals("3", run("count((1, 2, 3))"));
    }

    @Test
    public void externalSourceUrlVariableStillBindsAndRuns() throws Exception {
        File xml = File.createTempFile("query-guard-test", ".xml");
        try {
            Files.write(xml.toPath(), "<rows><row/><row/></rows>".getBytes(StandardCharsets.UTF_8));
            try (QueryProcessor proc = new QueryProcessor("declare variable $source_url external; count(doc($source_url)//row)", context)) {
                proc.bind("source_url", xml.toURI().toString(), "xs:string");
                QueryGuard.check(proc);
                Assert.assertEquals("2", proc.value().serialize().toString());
            }
        } finally {
            Files.deleteIfExists(xml.toPath());
        }
    }

    @Test
    public void userDeclaredFunctionsAndFlworStillWork() throws Exception {
        Assert.assertEquals("6", run("declare function local:double($x) { $x * 2 }; sum(for $i in 1 to 2 return local:double($i))"));
    }

    @Test
    public void textThatOnlyLooksLikeARefusedCallIsAccepted() throws Exception {
        Assert.assertEquals("fetch:text('x') and unparsed-text('y')", run("\"fetch:text('x') and unparsed-text('y')\""));
    }

    @Test
    public void similarlyNamedFunctionsAreAccepted() throws Exception {
        Assert.assertEquals("true", run("starts-with('abc', 'a')"));
        Assert.assertEquals("x", run("string-join(('x'), ',')"));
    }

    private void assertRefused(String xquery, String expectedInMessage) throws Exception {
        try (QueryProcessor proc = new QueryProcessor(xquery, context)) {
            QueryGuard.check(proc);
            Assert.fail("The script should have been refused: " + xquery);
        } catch (ScriptExecutionException e) {
            Assert.assertTrue("Unexpected message: " + e.getMessage(), e.getMessage().contains(expectedInMessage));
        }
    }

    private String run(String xquery) throws Exception {
        try (QueryProcessor proc = new QueryProcessor(xquery, context)) {
            QueryGuard.check(proc);
            return proc.value().serialize().toString();
        }
    }
}
