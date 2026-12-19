import org.junit.runner.JUnitCore;
import org.junit.runner.Request;
import org.junit.runner.Result;
import org.junit.internal.TextListener;
class ActualLedgerRegression {
 public static void main(String[] args) throws Exception {
  JUnitCore core = new JUnitCore(); core.addListener(new TextListener(System.out));
  Result result = core.run(Request.method(Class.forName("dev.chungjungsoo.gptmobile.data.github.GitHubProgressParserTest"), "actualRepositoryLedgerAndCurrentQualificationReceiptsDecodeTogether"));
  if (result.getRunCount() != 1 || !result.wasSuccessful()) System.exit(1);
 }
}
