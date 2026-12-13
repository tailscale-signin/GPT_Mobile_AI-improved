package dev.chungjungsoo.gptmobile.data.agent

/** A narrow routing hint, never a claim that the answer is correct or needs no validation. */
internal enum class RoutineTaskKind { GREETING, INLINE_TEXT_TRANSFORMATION }

internal object RoutineTaskPolicy {
    private val greeting = Regex("(?i)^(?:hi|hello|hey|thanks|thank you|good morning|good afternoon|good evening)[!.\\s]*$")
    private val transformation = Regex("(?is)^(?:please\\s+)?(?:rephrase|reword|rewrite|proofread|fix (?:the )?grammar|correct (?:the )?spelling)(?:\\s+(?:this|the following|this sentence|this text))?\\s*:\\s*\\S")
    private val translation = Regex("(?is)^(?:please\\s+)?translate(?:\\s+this)?\\s+(?:to|into)\\s+[\\p{L}][\\p{L}\\s-]{0,40}:\\s*\\S")
    private val externalOrAdditionalWork = Regex("(?i)https?://|www\\.|\\b(?:attachments?|attached|files?|documents?|spreadsheets?|images?|repositories|repository|then|also|afterwards)\\b")

    // A colon can introduce content, but it does not prove all subsequent text is quoted.
    // Commas, dashes and list markers can also introduce another action.
    // Ambiguous additional instructions keep normal preparation rather than using the shortcut.
    private val additionalInstruction = Regex(
        """(?i)(?:[:.!?;,…—–\n]\s*(?:(?:[-*•]|\d+[.)])\s+)?|\band\s+|\s[-/&]\s+)(?:(?:please|now)\s+){0,2}(?:(?:I\s+(?:need|want)\s+you\s+to|I(?:['’]d|\s+would)\s+like\s+you\s+to|you\s+(?:should|must|need\s+to))\s+)?(?:send|email|message|post|publish|upload|download|open|search|browse|look\s+up|check|find|fetch|read|save|delete|remove|install|run|execute|book|order|buy|schedule|call|contact|submit|share|update|change|test|commit|merge|deploy|restart|reboot|approve|cancel|retry|repair|fix|forward|reply|export|import|sync|synchronize|enable|disable|grant|revoke|authorize|sign|pay|transfer|rename|move|archive|unarchive|pause|resume|stop|start|turn\s+(?:on|off)|ask|consult|tell\s+me|give\s+me|show\s+me|answer|explain|calculate|compare|summarize|translate|rewrite)\b"""
    )
    private val additionalQuestion = Regex(
        """(?i)(?:[.!?;,…—–\n]\s*(?:(?:[-*•]|\d+[.)])\s+)?|\band\s+|\s[-/&]\s+)(?:(?:please|now)\s+){0,2}(?:what|who|where|when|why|how|which|can\s+you|could\s+you|would\s+you)\b"""
    )

    fun classify(request: String): RoutineTaskKind? {
        val text = request.trim()
        if (!CombinedRequestScope.isStraightforward(text) || CombinedRequestScope.requestsExplicitParticipants(text)) return null
        if (greeting.matches(text)) return RoutineTaskKind.GREETING
        if (externalOrAdditionalWork.containsMatchIn(text) || additionalInstruction.containsMatchIn(text) || additionalQuestion.containsMatchIn(text)) return null
        return RoutineTaskKind.INLINE_TEXT_TRANSFORMATION.takeIf {
            transformation.containsMatchIn(text) || translation.containsMatchIn(text)
        }
    }
}
