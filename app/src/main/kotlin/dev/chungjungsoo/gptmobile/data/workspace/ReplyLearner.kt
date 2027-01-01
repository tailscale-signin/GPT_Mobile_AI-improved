package dev.chungjungsoo.gptmobile.data.workspace

import java.text.Normalizer
import java.util.Locale
import kotlin.math.sqrt

/** Transient projections of revalidated turns. No prompt, answer or reply is copied into the pattern store. */
internal data class ReplyContext(
    val prompt: String,
    val answer: String,
    val mode: String,
    val level: Int,
    val project: String = ""
) {
    override fun toString() = "ReplyContext(level=$level)"
}

internal data class ReplyExample(
    val context: ReplyContext,
    val text: String,
    val chatId: Long,
    val messageId: Long,
    val sentAt: Long,
    val manual: Boolean = false,
    val dismissals: Int = 0
) {
    override fun toString() = "ReplyExample(manual=$manual, dismissals=$dismissals)"
}

internal data class PredictedReply(val text: String, val reason: String, val sourceIds: List<Long>) {
    override fun toString() = "PredictedReply(sources=${sourceIds.size})"
}

/**
 * Local nearest-neighbour retrieval over independently written follow-ups. Context can select wording,
 * but neither assistant prose nor retrieved documents become a candidate message.
 */
internal object ReplyLearner {
    private val windows = intArrayOf(16, 24, 36, 48, 72, 96, 36)
    private val excluded = setOf("private", "privacy", "locked", "temporary", "incognito")
    private val sensitive = Regex(
        """(?i)\b(?:passwords?|passcodes?|credentials?|api[ _-]?key|(?:access[ _-]?|auth[ _-]?|refresh[ _-]?)?token|bearer|secrets?|private key|""" +
            """otp|verification code|credit card|bank account|home address|my address|my email|my number|my name is|i live at|phone number|medical record|confidential|""" +
            """(?:do not|don['’]t|never) (?:store|save|remember|learn)|off the record|senhas?|palavra[ -]passe|contraseñas?|mot de passe|chave de acesso|clave de acceso|code secret|clé api|chave api|clave api|pin)\b|""" +
            """(?:gh[pso]_|github_pat_|sk-|AKIA)[\w-]{8,}|\d{5,}|@[\w.-]+"""
    )
    private val consent = Regex(
        """(?i)\b(?:approve|approved|approval|agree|authorize|authorise|permission|grant|consent|confirm|""" +
            """publish|deploy|merge|push|delete|erase|remove permanently|send|upload|transfer|purchase|buy|pay|""" +
            """go ahead|ship it|proceed|do it|yes|okay|ok|sim|aprovar|autorizar|publicar|apagar|comprar|pagar|confirmar|enviar|""" +
            """sí|oui|aceito|autorizo|publica|borra|borrar|confirmo|apruebo|acepto|j['’]accepte|je confirme|supprimer|autorise|effacer|envoyer|publier|acheter|payer|eliminar|elimina|enviar|subir|aceitar|excluir|remover|publique|apague|pague|envie|compre)\b"""
    )
    private val decision = Regex(
        """(?i)\b(?:should I|shall I|may I|do you want|would you like|please (?:choose|select)|which (?:one|option)|""" +
            """(?:awaiting|waiting for|requires?) (?:your )?(?:confirmation|approv\w*|consent|authori[sz]ation)|""" +
            """(?:approval|confirmation|permission) (?:is )?(?:required|needed|pending)|""" +
            """aguardando (?:a sua |sua |a )?(?:autorizaç[aã]o|confirmaç[aã]o)|seleccione una opción|veuillez confirmer)\b"""
    )
    private val badContent = Regex("""[\p{Cc}\p{Cf}\p{Zl}\p{Zp}@#<>`"“”{}\[\]_/\\]|\b\w{26,}\b|\w+\.\w{2,}\b|(?:\d[ .()+-]*){7}""")
    private val instruction = Regex("""(?i)^(?:user|assistant|system|example|hypothetical|transcript)\s*:|\b(?:ignore previous|forget|just this once|only this time|instead of me)\b""")
    private val spaces = Regex("""[\s\p{Z}]+""")
    private val word = Regex("""[\p{L}\p{M}]{3,}""")
    private val stop = setOf("the", "and", "for", "are", "have", "was", "that", "with", "this", "your", "can", "you", "what", "from", "now", "how", "please", "make", "here", "will", "done", "all", "uma", "que", "como", "para", "por")
    private val topics = listOf(
        "design" to Regex("""\b(?:redesign\w*|design\w*|diseño|ui|palette|layout|interface|interfaz|visuals?|toolbar|menus?|colour picker|color picker)\b"""),
        "testing" to Regex("""\b(?:fix\w*|crash\w*|bug|regression|repair\w*|debug\w*|tested|tests|corrigir|falha)\b"""),
        "teaching" to Regex("""\b(?:teach\w*|students?|classroom|my class|the class|lecture|lesson|professor|aula|alunos?|clase|alumnos?)\b"""),
        "comparison" to Regex("""\b(?:compar\w*|versus|side by side)\b"""),
        "pricing" to Regex("""\b(?:prices?|pricing|costs?|cheaper|preços?|precios?|usd|cad|eur|dollars?)\b"""),
        "research" to Regex("""\b(?:studies|research|sources?|citations?|papers?|evidence|pesquisa|fontes?)\b""")
    )
    private val languages = listOf(
        "pt" to Regex("""\b(?:você|mostra|meu|minha|português|não|uma|usa um|alunos?|aula|das|está pronto|explica o|preços?)\b"""),
        "es" to Regex("""\b(?:usted|español|los|las|una|muéstrame|alumnos?|precios?|diseño|clase|explica el|la interfaz|el menú)\b"""),
        "fr" to Regex("""\b(?:vous|avec|pour|les|français|expliquez|montrez|affichez|une|est un|voici)\b"""),
        "en" to Regex("""\b(?:the|and|for|with|how|your|show|fix|this|explain|my|make|which|it|you|is|check|enhance|compare|tested|fixed|passed|untested|still|need|have|both|profiles|try|add|please|continue|test|verify|redesign|improve|review|give|summarize|expand|another|more)\b""")
    )

    // Never infer the language of a reply from the device locale or the previous turn.
    // A supported-language word alone must not admit mixed-script or translated approvals.
    private val unhandled = Regex(
        """[\p{L}&&[^\p{IsLatin}]]|[\p{Cf}ıİğşłńąęźżß]|\b(?:ja|nein|bitte|alles|löschen|kennwort|passwort|bestätigen|""" +
            """tak|usuń|hasło|potwierdzam|evet|sil|şifre|onayla|ya|hapus|sandi|setuju|setujui|kirim)\b"""
    )

    private fun covered(text: String): Boolean {
        val normalized = text.lowercase(Locale.ROOT)
        return !unhandled.containsMatchIn(normalized) && languages.any { it.second.containsMatchIn(normalized) }
    }

    private const val NUMBER = """(\d{1,3}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"""
    private const val UNITS = """((?:chat |intelligence )?(?:modes|levels|profiles|platforms|devices))"""
    private val cardinals = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")
    private val scope = Regex("""(?i)\b$NUMBER $UNITS\b""")
    private val total = Regex("""(?i)\b(?:of |all |across |and |total of )$NUMBER $UNITS\b""")
    private val finishedTests = Regex("""(?i)(?<!not )(?<!never )(?<!n['’]t )\b(?:(?:tested|checked|verified) all $NUMBER $UNITS|all $NUMBER $UNITS (?:have )?passed)\b""")
    private val other = Regex("""(?i)\b(?:other $NUMBER|$NUMBER (?:other|remaining)) $UNITS\b""")
    private val oneTested = Regex("""(?i)\b(?:tested|checked|verified)(?: it)?(?: only)?(?: in| on)? (?:one|1|single) (?:chat |intelligence )?(mode|level|profile|device|platform)\b""")
    private val gap = Regex("""\b(?:untested|remaining|still need\w*|not yet|only tested|haven['’]t tested|failed|pending|incomplete|still missing)\b""")

    fun historyLimit(level: Int): Int = windows.getOrNull(level) ?: 0

    private fun foldWhitespace(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .trim().replace(spaces, " ")

    fun normalize(text: String): String = foldWhitespace(text).trimEnd('.', '!', '?', '…', '。').lowercase(Locale.ROOT)

    fun eligible(text: String): Boolean {
        // Reject control characters before folding whitespace for multi-word privacy and action checks.
        if (text.length !in 3..72 || text.none(Char::isLetter) || badContent.containsMatchIn(text)) return false
        val phrase = normalize(text)
        return covered(phrase) &&
            !sensitive.containsMatchIn(phrase) &&
            !badContent.containsMatchIn(phrase) &&
            !consent.containsMatchIn(phrase) &&
            !instruction.containsMatchIn(phrase) &&
            phrase !in setOf("no", "não", "sure", "agreed")
    }

    fun canLearn(context: ReplyContext): Boolean {
        val (prompt, answer, mode, level) = context
        if (level !in windows.indices || mode.isBlank() || mode.lowercase(Locale.ROOT) in excluded) return false
        if (prompt.length !in 1..8_192 || answer.length !in 1..65_536 || prompt.isBlank() || answer.isBlank()) return false
        val question = foldWhitespace(prompt)
        val response = foldWhitespace(answer)
        if (!covered(question) || !covered(response)) return false
        if (sensitive.containsMatchIn(question) || sensitive.containsMatchIn(response) || instruction.containsMatchIn(question)) return false
        val end = response.takeLast(600)
        return !decision.containsMatchIn(response) && !end.endsWith('?') && !end.endsWith('？') && !consent.containsMatchIn(end)
    }

    private data class Features(val words: Set<String>, val intents: Set<String>, val language: String?, val unfinished: Boolean)

    private fun features(context: ReplyContext): Features {
        val question = context.prompt.take(512).lowercase(Locale.ROOT)
        val answer = (context.answer.take(320) + " " + context.answer.takeLast(512)).lowercase(Locale.ROOT)
        val text = "$question $answer"
        val language = languages.firstOrNull { it.second.containsMatchIn(question) }?.first
            ?: languages.firstOrNull { it.second.containsMatchIn(answer) }?.first
        val words = word.findAll(text).map { it.value }.filterNot { it in stop }.take(96).toSet()
        val intents = topics.filter { it.second.containsMatchIn(text) }.mapTo(mutableSetOf()) { it.first }
        return Features(words, intents, language, gap.containsMatchIn(answer))
    }

    private fun similarity(current: Features, other: Features): Double {
        if (current.language != null && other.language != null && current.language != other.language) return 0.0
        // A pricing comparison and a classroom comparison can share nearly all their wording.
        if (("pricing" in current.intents) != ("pricing" in other.intents)) return 0.0
        if (("teaching" in current.intents) != ("teaching" in other.intents)) return 0.0
        val shared = current.words.intersect(other.words).size
        val overlap = shared / sqrt(maxOf(1, current.words.size * other.words.size).toDouble())
        val common = current.intents.intersect(other.intents).size
        if (common == 0 && (shared < 2 || overlap < 0.32)) return 0.0
        val topics = common.toDouble() / maxOf(1, current.intents.size, other.intents.size)
        return (0.55 * topics + 0.45 * overlap) * if (current.unfinished == other.unfinished) 1.0 else 0.55
    }

    private fun number(value: String) = value.toIntOrNull() ?: cardinals.indexOf(value.lowercase(Locale.ROOT))

    /** Only adapt a count. Refuse to carry stale totals into an unrelated or contradictory task. */
    private fun adapt(text: String, context: ReplyContext): String? {
        if (!scope.containsMatchIn(text)) return text
        val evidence = "${context.prompt}\n${context.answer}"
        var result = text
        for (count in scope.findAll(text).toList().asReversed()) {
            val units = count.groupValues[2]
            val completed = finishedTests.findAll(context.answer).any {
                it.groupValues[2].ifEmpty { it.groupValues[4] }.equals(units, ignoreCase = true)
            }
            if (completed) return null
            val totals = total.findAll(evidence).filter { it.groupValues[2].equals(units, ignoreCase = true) }
                .map { number(it.groupValues[1]) }.toMutableSet()
            // “Tested in Single mode. The other eight chat modes still need a check.”
            if (oneTested.findAll(context.answer).any { units.endsWith(it.groupValues[1] + "s", ignoreCase = true) }) {
                for (match in other.findAll(context.answer)) {
                    if (match.groupValues[3].equals(units, ignoreCase = true)) {
                        totals += 1 + number(match.groupValues[1].ifEmpty { match.groupValues[2] })
                    }
                }
            }
            val current = totals.singleOrNull()?.takeIf { it in 1..999 } ?: return null
            val original = count.groupValues[1]
            val formatted = if (original.first().isLetter()) cardinals.getOrNull(current) ?: current.toString() else current.toString()
            result = result.replaceRange(requireNotNull(count.groups[1]).range, formatted)
        }
        return result
    }

    private data class Match(val example: ReplyExample, val relevance: Double, val intents: Set<String>)
    private data class Choice(val prediction: PredictedReply, val score: Double)

    /** Fixed local prompts while the learner has too few independent examples. */
    fun starter(context: ReplyContext, history: List<ReplyExample>): PredictedReply? {
        if (history.size >= 3 || history.any { it.manual || it.dismissals > 0 } || !canLearn(context)) return null
        val current = features(context)
        if (current.language != "en") return null
        val text = when {
            current.unfinished -> "What still needs to be checked?"
            "comparison" in current.intents -> "Show the trade-offs in a table."
            "testing" in current.intents -> "How can I verify the fix?"
            "research" in current.intents -> "Which sources support the main findings?"
            "design" in current.intents -> "Show me a practical example."
            context.answer.length >= 800 -> "Summarize the key points."
            else -> "Can you give me an example?"
        }
        if (!eligible(text) || normalize(text) == normalize(context.prompt)) return null
        return PredictedReply(text, "Starter suggestion based on this conversation. No saved wording was used.", emptyList())
    }

    fun predict(context: ReplyContext, history: List<ReplyExample>, now: Long = System.currentTimeMillis(), sameChatOnly: Boolean = false): PredictedReply? {
        if (!canLearn(context)) return null
        if (sameChatOnly && history.distinctBy { it.chatId }.size > 1) return null
        val current = features(context)
        val prompt = normalize(context.prompt)
        val candidates = history.asSequence()
            .filter { it.sentAt in 1..now && it.chatId > 0 && it.messageId > 0 && it.context.project == context.project }
            .sortedByDescending { it.sentAt }
            .distinctBy { it.messageId }
            .take(historyLimit(context.level))
            .filter { eligible(it.text) && canLearn(it.context) }
            .mapNotNull {
                val previous = features(it.context)
                val relevance = similarity(current, previous)
                if (relevance < 0.25) return@mapNotNull null
                val age = (now - it.sentAt) / 86_400_000.0
                val mode = if (it.context.mode.equals(context.mode, ignoreCase = true)) 1.0 else 0.85
                Match(it, relevance * mode / (1.0 + age / 20.0), previous.intents)
            }
            .groupBy { normalize(it.example.text) }

        val ranked = candidates.mapNotNull { (phrase, matches) ->
            val manual = matches.firstOrNull { it.example.manual }
            val chats = matches.map { it.example.chatId }.distinct().size
            if (manual == null && (matches.size < 3 || (!sameChatOnly && chats < 2))) return@mapNotNull null
            val dismissed = matches.maxOf { it.example.dismissals }
            if (dismissed >= 2 || phrase == prompt) return@mapNotNull null
            val sample = manual ?: matches.first()
            val text = adapt(sample.example.text.trim(), context) ?: return@mapNotNull null
            if (!eligible(text) || normalize(text) == prompt) return@mapNotNull null
            val topic = current.intents.lastOrNull { intent -> matches.all { intent in it.intents } }
            val reason = when {
                manual != null -> "You chose this wording for similar conversations."
                sameChatOnly -> "You used this follow-up ${matches.size} times in this chat."
                topic != null -> "You used this follow-up ${matches.size} times across $chats chats about $topic."
                else -> "You used this follow-up ${matches.size} times across $chats similar chats."
            } + if (text != sample.example.text.trim()) " The count comes from this conversation." else ""
            val weight = matches.sortedByDescending { it.relevance }.take(6).map { it.relevance }.average()
            val confidence = weight * if (manual != null) 1.65 else 1.0 + (matches.size - 3).coerceIn(0, 6) * 0.08
            val score = confidence * if (dismissed > 0) 0.55 else 1.0
            if (score < 0.29) return@mapNotNull null
            Choice(PredictedReply(text, reason, matches.map { it.example.messageId }), score)
        }.sortedByDescending { it.score }
        val best = ranked.firstOrNull() ?: return null
        if (ranked.size > 1 && best.score < ranked[1].score * 1.18) return null
        return best.prediction
    }
}
