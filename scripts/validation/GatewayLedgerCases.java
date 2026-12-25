import java.util.HashSet;
import org.junit.Test;
import org.junit.runner.JUnitCore;
import org.junit.runner.Request;
import org.junit.runner.Result;

/** Run individual ledger cases against a freshly compiled Kotlin host suite.
 * Pass pairs of fully qualified class and test method names. Use the suite's
 * production classpath, never a mutation output. A skipped case is an error.
 */
public final class GatewayLedgerCases {
    private GatewayLedgerCases() {}

    public static void main(String[] args) throws ReflectiveOperationException {
        if (args.length == 0 || args.length % 2 != 0) {
            throw new IllegalArgumentException("Expected test class and method pairs");
        }
        var seen = new HashSet<String>();
        for (int i = 0; i < args.length; i += 2) {
            Class<?> suite = Class.forName(args[i]);
            String method = args[i + 1];
            String id = suite.getName() + "." + method;
            if (!seen.add(id) || !suite.getMethod(method).isAnnotationPresent(Test.class)) {
                throw new IllegalArgumentException("Duplicate or missing JUnit case " + id);
            }
            Result outcome = new JUnitCore().run(Request.method(suite, method));
            if (!outcome.wasSuccessful() || outcome.getRunCount() != 1 || outcome.getIgnoreCount() != 0
                    || outcome.getAssumptionFailureCount() != 0) {
                throw new AssertionError("Expected one passing execution of " + id + ", observed "
                    + outcome.getRunCount() + " runs and " + outcome.getFailureCount() + " failures");
            }
            System.out.println("PASS " + id);
        }
    }
}
