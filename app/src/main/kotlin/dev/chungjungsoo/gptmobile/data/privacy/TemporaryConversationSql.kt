package dev.chungjungsoo.gptmobile.data.privacy

/** Local projections with no foreign key to chats_v2. Run inside the owner's transaction before deleting the chat. */
internal object TemporaryConversationSql {
    private const val ALL_TEMPORARY = "SELECT chat_id FROM chats_v2 WHERE is_temporary = 1"
    private const val ONE_TEMPORARY = "SELECT chat_id FROM chats_v2 WHERE is_temporary = 1 AND chat_id = ?"

    fun gateway(backup: Boolean, includeParts: Boolean = true): List<String> {
        val owners = if (backup) ALL_TEMPORARY else ONE_TEMPORARY
        val conversations = "SELECT `key` FROM gateway_conversations WHERE localChatId IN ($owners)"
        return buildList {
            add("DELETE FROM gateway_messages WHERE conversationKey IN ($conversations)")
            if (includeParts) add("DELETE FROM gateway_message_parts WHERE conversationKey IN ($conversations)")
            add("DELETE FROM gateway_jobs WHERE conversationKey IN ($conversations)")
            add("DELETE FROM gateway_conversations WHERE localChatId IN ($owners)")
            add("DELETE FROM gateway_engineering_events WHERE requestId IN (SELECT requestId FROM gateway_engineering_bindings WHERE chatId IN ($owners))")
            add("DELETE FROM gateway_engineering_bindings WHERE chatId IN ($owners)")
            add("DELETE FROM gateway_submissions WHERE chatId IN ($owners)")
            add("DELETE FROM gateway_migrations WHERE `key` IN (SELECT 'conversation-client-key:' || chat_id FROM chats_v2 WHERE chat_id IN ($owners))")
        }
    }

    // Some invocation receipts have only a turn key. Match the whole leading id, so 2 never matches 20.
    const val BACKUP_INVOCATIONS = "DELETE FROM model_invocations WHERE parentRunId IN (SELECT run_id FROM agent_runs WHERE chat_id IN ($ALL_TEMPORARY)) OR substr(turnKey, 1, instr(turnKey, ':') - 1) IN (SELECT CAST(chat_id AS TEXT) FROM chats_v2 WHERE is_temporary = 1) AND instr(turnKey, ':') > 1"
    const val BACKUP_RUN_WORKSPACE = "DELETE FROM workspace_records WHERE chatId IS NULL AND runId IN (SELECT run_id FROM agent_runs WHERE chat_id IN ($ALL_TEMPORARY))"
    const val DELETE_RUN_WORKSPACE = "DELETE FROM workspace_records WHERE chatId IS NULL AND runId IN (SELECT run_id FROM agent_runs WHERE chat_id = ?)"
}
