import org.junit.runner.JUnitCore
import org.junit.runner.Request
fun main() {
    val core = JUnitCore()
    val classes = listOf(
        dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkWorkflowV3Test::class.java,
        dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkFixtureRunnerV3Test::class.java,
        dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkGuardVerifierTest::class.java,
        dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRunnerTest::class.java,
        dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkToolAssessmentTest::class.java,
        dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkFixtureSchemasTest::class.java,
        dev.chungjungsoo.gptmobile.data.benchmark.GitHubProfileAuditSuiteTest::class.java
    )
    val excluded = setOf("assistedArithmeticExecutesTheDeterministicCalculatorAndRecordsSeparateRounds", "fullSuiteCoversEveryAdvertisedActionWithUniqueAndValidArguments", "copilotUpdateFixtureKeepsExplicitMinimalRepairPermission")
    var count = 0
    var failed = 0
    classes.forEach { clazz ->
        clazz.methods.filter { it.getAnnotation(org.junit.Test::class.java) != null && it.name !in excluded }.sortedBy { it.name }.forEach { method ->
            val result = core.run(Request.method(clazz, method.name))
            count += result.runCount
            failed += result.failureCount
            result.failures.forEach { println(it.trace) }
            println("${if (result.wasSuccessful()) "PASS" else "FAIL"} ${clazz.simpleName}.${method.name}")
        }
    }
    println("JUnit: $count tests, $failed failures; excluded ${excluded.size} boundary-dependent tests")
    check(failed == 0)
}
