package eionet.xmlconv.jobExecutor.scriptExecution.services.impl.engines;

import org.basex.core.Context;
import org.basex.core.MainOptions;
import org.basex.core.users.Perm;
import org.basex.core.users.User;
import org.basex.query.QueryProcessor;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Checks the BaseX context that QA scripts run in: a user with CREATE permission instead of admin, and ordinary
 * queries still work in it.
 */
public class BaseXLocalEngineServiceImplTest {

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

    @Test
    public void queriesRunAsUserWithoutAdminRights() {
        User user = context.user();
        Assert.assertEquals(BaseXLocalEngineServiceImpl.QUERY_USER, user.name());
        Assert.assertTrue(user.has(Perm.READ));
        Assert.assertTrue(user.has(Perm.CREATE));
        Assert.assertFalse(user.has(Perm.ADMIN));
    }

    @Test
    public void queryOptionsAreSet() {
        Assert.assertTrue(context.options.get(MainOptions.INTPARSE));
        Assert.assertTrue(context.options.get(MainOptions.MAINMEM));
    }

    @Test
    public void simpleQueryStillWorks() throws Exception {
        Assert.assertEquals("4", query("1 + 3"));
    }

    @Test
    public void readingSourceDocumentStillWorks() throws Exception {
        File xml = File.createTempFile("basex-engine-test", ".xml");
        try {
            Files.write(xml.toPath(), "<rows><row/><row/><row/></rows>".getBytes(StandardCharsets.UTF_8));
            Assert.assertEquals("3", query("count(doc('" + xml.toURI() + "')//row)"));
        } finally {
            Files.deleteIfExists(xml.toPath());
        }
    }

    private String query(String xquery) throws Exception {
        try (QueryProcessor proc = new QueryProcessor(xquery, context)) {
            return proc.value().serialize().toString();
        }
    }
}
