package dev.chungjungsoo.gptmobile.data.github

import org.junit.runner.Description
import org.junit.runner.JUnitCore
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener

/** Emit each real JUnit execution; the Python owner validates the exact retained suite. */
object CriterionHostMain {
    @JvmStatic fun main(args: Array<String>) {
        val junit = JUnitCore()
        junit.addListener(object : RunListener() {
            override fun testStarted(description: Description) {
                println("TEST_STARTED ${description.methodName}")
            }
            override fun testFinished(description: Description) {
                println("TEST_FINISHED ${description.methodName}")
            }
            override fun testFailure(failure: Failure) {
                println("TEST_FAILED ${failure.description.methodName}\n${failure.trace}")
            }
            override fun testIgnored(description: Description) {
                println("TEST_IGNORED ${description.methodName}")
            }
        })
        val suites = listOf(GitHubCriterionIncrementalTest::class.java) + if (args.singleOrNull() == "remaining-work") listOf(Class.forName("dev.chungjungsoo.gptmobile.data.github.GitHubRemainingWorkTest")) else emptyList()
        val expected = suites.sumOf { suite -> suite.methods.count { it.getAnnotation(org.junit.Test::class.java) != null } }
        val result = junit.run(*suites.toTypedArray())
        println("BOUNDARY_ABSENT_REPOSITORY_LIFECYCLE ${CriterionHostPorts.absentRepositoryLifecycleChecks}")
        println("BOUNDARY_ABSENT_RECOVERY ${CriterionHostPorts.absentRecoveryChecks}")
        println("JUNIT_RESULT run=${result.runCount} failed=${result.failureCount} ignored=${result.ignoreCount}")
        if (!result.wasSuccessful() || result.runCount != expected || result.ignoreCount != 0) kotlin.system.exitProcess(1)
    }
}
