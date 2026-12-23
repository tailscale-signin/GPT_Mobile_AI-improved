package dev.chungjungsoo.gptmobile.data.privacy

import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/** Runs each test as an admitted private conversation would. */
class PrivateConversationRule : TestRule {
    override fun apply(base: Statement, description: Description) = object : Statement() {
        override fun evaluate() = inPrivateConversation { base.evaluate() }
    }
}

internal fun <T> inPrivateConversation(block: () -> T): T = ConversationPrivacyContext.withCaptured(ConversationPrivacyContext(1, true), block)
