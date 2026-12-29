package dev.chungjungsoo.gptmobile.data.github

/**
 * Choose dependencies from the accepted work. Availability in the catalog alone
 * cannot add a prerequisite. These decisions never qualify an API operation.
 */
internal object GitHubInspectionPlan {
    fun includesPull(selectedOperations: Set<String>?, explicitPull: Boolean): Boolean =
        selectedOperations == null || "github_pr:list" in selectedOperations || explicitPull

    fun awaitingPull(includesPull: Boolean, listAvailable: Boolean, listObserved: Boolean): Boolean =
        includesPull && listAvailable && !listObserved

    data class Coverage(
        val sampleComplete: Boolean,
        val repositoryComplete: Boolean,
        val preparationFinished: Boolean,
        val continueIndex: Boolean
    )

    /** An explicitly named selection can finish before unrelated directories are discovered. */
    fun coverage(
        sampleSize: Int?,
        eligible: Int,
        position: Int,
        observed: Boolean,
        indexed: Int,
        supported: Int,
        partial: Int,
        truncated: Boolean,
        treeComplete: Boolean,
        canDiscover: Boolean
    ): Coverage {
        val sample = sampleSize != null
        val reachedEnd = position == eligible
        val inspected = observed && indexed == eligible
        val qualified = sample &&
            sampleSize == eligible &&
            eligible > 0 &&
            inspected &&
            supported == eligible &&
            partial == 0 &&
            !truncated
        val complete = !sample && inspected && treeComplete
        return Coverage(
            sampleComplete = qualified,
            repositoryComplete = complete,
            preparationFinished = if (sample) qualified else reachedEnd && treeComplete,
            continueIndex = !complete && !qualified && (position < eligible || !sample && !treeComplete && canDiscover)
        )
    }
}
