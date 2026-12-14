package dev.chungjungsoo.gptmobile.data.github

/** User-selected preflight scope; choosing read-only never changes saved approval authority. */
internal enum class GitHubFixtureTestMode(val label: String, val description: String) {
    EXISTING_READ_ONLY(
        "Read-only checks",
        "Check a declared representative sample within the effective budget and prove one continuation for each selected collection. The full catalog and remaining inventory stay available to resume."
    ),
    COMPLETE_READ_ONLY_INVENTORY(
        "Complete read-only inventory",
        "Traverse every requested page within the accepted call and time limits. Save exact continuations if inventory remains."
    ),
    SUPPORTED_FIXTURES(
        "Disposable fixture checks",
        "The task checks its saved fixture approval policy before creating anything. General tool auto-approval does not approve fixture changes. Completed reads remain available if a fixture decision is needed."
    ),
    EXACT_MUTATIONS(
        "Review mutation checks",
        "Prepare the exact changes and cleanup plan for approval. This selection does not authorize writes. Protected resources remain excluded."
    ),
    PROTECTED_RESOURCES(
        "Review protected-resource checks",
        "Prepare a separate plan for protected resources. Each exact operation requires its own approval and current repository permission."
    );

    fun prompt(original: String, effectiveToolCalls: Int? = null): String = when (this) {
        SUPPORTED_FIXTURES -> original + "\n" + GitHubIntegrationTestMode.FIXTURE.marker
        EXACT_MUTATIONS ->
            original + "\n" + GitHubIntegrationTestMode.MUTATION.marker
        PROTECTED_RESOURCES ->
            original + "\n" + GitHubIntegrationTestMode.PROTECTED_RESOURCE.marker
        EXISTING_READ_ONLY, COMPLETE_READ_ONLY_INVENTORY -> GitHubWorkflowPreset.selected("test_integration").copy(
            objective = "Test the authorized GitHub integration in read-only mode using existing resources and fixtures. Preflight the exact repository revision, authorized catalog, model context capacity and available workflow evidence. Do not create, change, publish or delete fixture resources. Reuse completed read receipts and report missing prerequisites explicitly.",
            acceptance = listOf(
                "Discover the authorized catalog and exercise representative read-only operations",
                GitHubReadOnlyAcceptance.INSPECTION,
                GitHubReadOnlyAcceptance.SCOPE,
                GitHubReadOnlyAcceptance.PRESERVATION,
                "Keep live account, device and mocked test evidence separate"
            )
        ).prompt().let { prompt ->
            if (this == COMPLETE_READ_ONLY_INVENTORY) prompt.replace(GitHubChecklistScope.BOUNDED_SCOPE, GitHubChecklistScope.PRESET_SCOPE) else prompt
        } + "\n" + GitHubIntegrationTestMode.READ_ONLY.marker +
            if (this == EXISTING_READ_ONLY) "\n" + GitHubRepresentativeScope.marker(effectiveToolCalls) else ""
    }
}
