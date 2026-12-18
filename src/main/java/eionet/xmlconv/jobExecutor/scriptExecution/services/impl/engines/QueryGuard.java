package eionet.xmlconv.jobExecutor.scriptExecution.services.impl.engines;

import eionet.xmlconv.jobExecutor.exceptions.ScriptExecutionException;
import org.basex.query.QueryException;
import org.basex.query.QueryProcessor;
import org.basex.query.func.StaticFunc;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Refuses XQuery scripts that call functions a QA script has no business with: reading local files as text, running
 * programs, evaluating further queries, or calling Java. The BaseX user a script runs as (see
 * {@link BaseXLocalEngineServiceImpl#createQueryContext}) already blocks the process, file and Java modules, but
 * fetch:text() and unparsed-text() still read any local file, so those are refused here too.
 * <p>
 * The check runs on the parsed query, where BaseX writes every standard function with its own prefix, so a script
 * can't get past it by declaring a different prefix for a module namespace. The bodies of the functions the script
 * (and the modules it imports) declares are checked as well. Reading XML with doc() and collection(), and HTTP
 * requests, are not affected.
 */
final class QueryGuard {

    /** A string literal in the parsed query; removed so text that only looks like a call doesn't count. */
    private static final Pattern STRING_LITERAL = Pattern.compile("\"(?:[^\"]|\"\")*\"");

    private static final Pattern DENIED = Pattern.compile(
            "(?<![\\w.:-])(?:"
                    + "(?:fetch|file|proc|xquery|jobs|admin|user|repo|sql|client):(?=[A-Za-z])"
                    + "|unparsed-text(?:-lines|-available)?(?=\\s*\\()"
                    + "|function-lookup(?=\\s*\\()"
                    + "|load-xquery-module(?=\\s*\\()"
                    + "|Q\\{java:"
                    + ")");

    private QueryGuard() {
    }

    /**
     * Parses the query and throws when it calls one of the refused functions. Call it after binding the external
     * variables and before running the query.
     */
    static void check(QueryProcessor proc) throws QueryException, ScriptExecutionException {
        proc.parse();
        StringBuilder parsed = new StringBuilder(proc.qc.root.toString());
        for (StaticFunc function : proc.qc.funcs.funcs()) {
            parsed.append('\n').append(function);
        }
        Matcher matcher = DENIED.matcher(STRING_LITERAL.matcher(parsed).replaceAll("\"\""));
        if (matcher.find()) {
            throw new ScriptExecutionException("The XQuery script uses a function that is not allowed on the worker: "
                    + (matcher.group().endsWith(":") ? matcher.group() + "*" : matcher.group() + "()"));
        }
    }
}
