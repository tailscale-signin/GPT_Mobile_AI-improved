package dev.chungjungsoo.gptmobile.data.privacy

/** Executed only inside the existing conversation deletion transaction, before run rows disappear. */
internal object ConversationInvocationDeletionSql {
    val anonymizePaid = """
        UPDATE model_invocations SET
            id = 'deleted:' || lower(hex(randomblob(16))),
            parentRunId = '', turnKey = 'deleted', provider = 'Deleted conversation', model = '', kind = 'anonymous_cost',
            inputTokens = 0, outputTokens = 0, estimated = 1, durationMs = 0, firstTokenMs = NULL,
            profileUid = NULL, priceSource = NULL, inputTokenSource = 'estimated', outputTokenSource = 'estimated',
            finishReason = NULL, actualRuntime = NULL, executionPolicyJson = NULL,
            consumedAssistInvocationIds = NULL, requestAdmissionReceipts = NULL, assistInclusionVerified = 0,
            observedInputTokens = NULL, observedOutputTokens = NULL, usageEvidenceJson = NULL,
            startedAt = (startedAt / 86400000) * 86400000, status = 'COMPLETED'
        WHERE (parentRunId IN (SELECT run_id FROM agent_runs WHERE chat_id = ?)
            OR turnKey LIKE CAST(? AS TEXT) || ':%') AND costMicros > 0
    """.trimIndent()

    val deleteRemaining = """
        DELETE FROM model_invocations
        WHERE parentRunId IN (SELECT run_id FROM agent_runs WHERE chat_id = ?)
            OR turnKey LIKE CAST(? AS TEXT) || ':%'
    """.trimIndent()
}
