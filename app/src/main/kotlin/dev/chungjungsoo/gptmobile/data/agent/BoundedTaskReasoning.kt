package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.FiniteReasoning
import java.math.BigDecimal
import java.math.BigInteger
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Pure checks of a small, explicit language of accepted premises. Every parser consumes
 * the whole question. Unsupported text, extra conditions and inconsistent premises are
 * never discarded to obtain an answer. A supported result establishes only the requested
 * consequence of those premises; it does not establish that an external fact is true.
 */
internal object BoundedTaskReasoning {
    enum class Status { SUPPORTED, UNSUPPORTED, AMBIGUOUS }

    data class Result(
        val status: Status,
        val answer: JsonPrimitive? = null,
        val operation: String? = null,
        val premises: List<String> = emptyList(),
        val reason: String,
        val sourceDigest: String
    )

    private data class Answer(val value: JsonPrimitive, val operation: String)
    private data class OutputContract(val problem: String, val kind: String, val choices: Set<String> = emptySet())
    private class Declined(val status: Status, val reason: String) : RuntimeException()

    private const val IDENTIFIER = "[A-Za-z][A-Za-z0-9_-]{0,31}"
    private const val NUMBER = "(?:[+-]?[0-9]{1,12}(?:\\.[0-9]{1,6})?|zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty)"
    private val words = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty")
    private val whitespace = Regex("\\s+")

    fun solve(question: String): Result {
        val digest = MessageDigest.getInstance("SHA-256").digest(question.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        if (question.length !in 1..4_096 || question.any { it.code < 32 && it !in "\n\r\t" }) {
            return Result(Status.UNSUPPORTED, reason = "QUESTION_OUTSIDE_BOUNDS", sourceDigest = digest)
        }
        val normalized = question.trim().replace(whitespace, " ")
        return try {
            val format = outputContract(normalized)
            val text = format?.problem ?: normalized
            val answer = arithmetic(text)
                ?: cost(text)
                ?: rate(text)
                ?: percentage(text)
                ?: linear(text)
                ?: possession(text)
                ?: ordering(text)
                ?: schedule(text)
                ?: parallelSchedule(text)
                ?: tokenActions(text)
                ?: labels(text)
            if (answer == null) {
                Result(Status.UNSUPPORTED, reason = "WHOLE_QUESTION_GRAMMAR_UNSUPPORTED", sourceDigest = digest)
            } else {
                when (format?.kind) {
                    "number" -> if (answer.value.isString) ambiguous("ANSWER_TYPE_CONFLICTS_WITH_REQUESTED_NUMBER")
                    "integer" -> if (answer.value.isString || answer.value.content.toBigDecimal().stripTrailingZeros().scale() > 0) ambiguous("ANSWER_TYPE_CONFLICTS_WITH_REQUESTED_INTEGER")
                    "name", "text" -> if (!answer.value.isString) ambiguous("ANSWER_TYPE_CONFLICTS_WITH_REQUESTED_TEXT")
                    "uppercase_letter" -> if (!answer.value.isString || !Regex("[A-Z]").matches(answer.value.content) || answer.value.content !in format.choices) ambiguous("ANSWER_CONFLICTS_WITH_DECLARED_LETTER_CHOICES")
                }
                Result(Status.SUPPORTED, answer.value, answer.operation, listOf(question), "EXACT_CONSEQUENCE_OF_ALL_ACCEPTED_PREMISES", digest)
            }
        } catch (declined: Declined) {
            Result(declined.status, reason = declined.reason, sourceDigest = digest)
        }
    }

    private fun ambiguous(reason: String): Nothing = throw Declined(Status.AMBIGUOUS, reason)
    private fun unsupported(reason: String): Nothing = throw Declined(Status.UNSUPPORTED, reason)
    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    /**
     * Consume one explicit, final output sentence, retaining it in the bound source.
     * This only constrains a separately solved answer; it cannot supply the answer or
     * discard another premise. Unknown qualifiers and repeated contracts remain in
     * the problem and therefore fail the whole-question grammar.
     */
    private fun outputContract(text: String): OutputContract? {
        val simple = regex("(.+[?.!])\\s+(?:return|answer|respond|reply)(?: with)? only (?:with )?(?:the |a )?(number|integer|name)[.!]?").matchEntire(text)
        if (simple != null) return OutputContract(simple.groupValues[1], simple.groupValues[2].lowercase())
        val whole = regex("(.+[?.!])\\s+(?:return|give|answer with|reply with) (?:a |the )?whole number in digits(?:,? without (?:a |any )?units? or other text)?[.!]?").matchEntire(text)
        if (whole != null) return OutputContract(whole.groupValues[1], "integer")
        val requestedText = regex("(.+[?.!])\\s+(?:return|output|reply with) only (?:the )?requested text[.!]?").matchEntire(text)
        if (requestedText != null) return OutputContract(requestedText.groupValues[1], "text")
        val letter = regex("(.+[?.!])\\s+(?:return|output|reply with) exactly one uppercase letter:\\s*([A-Z,\\s]+(?:or\\s+[A-Z])?)[.!]?").matchEntire(text) ?: return null
        val choices = letter.groupValues[2].replace(regex(",\\s*or\\s+|\\s+or\\s+"), ",").split(',').map(String::trim)
        if (choices.size !in 1..16 || choices.any { !Regex("[A-Z]").matches(it) } || choices.distinct().size != choices.size) unsupported("LETTER_OUTPUT_CONTRACT_UNRESOLVED")
        return OutputContract(letter.groupValues[1], "uppercase_letter", choices.toSet())
    }

    private fun number(text: String): BigDecimal {
        val word = words.indexOf(text.lowercase())
        return if (word >= 0) word.toBigDecimal() else text.toBigDecimal()
    }

    private fun integer(text: String, range: LongRange): Long {
        val value = try {
            number(text).longValueExact()
        } catch (_: ArithmeticException) {
            ambiguous("INTEGER_PREMISE_REQUIRED")
        }
        if (value !in range) ambiguous("PREMISE_OUTSIDE_SUPPORTED_DOMAIN")
        return value
    }

    private fun integer(text: String, range: IntRange): Long = integer(text, range.first.toLong()..range.last.toLong())

    private fun root(word: String): String = word.lowercase().let { if (it.length > 3) it.removeSuffix("s") else it }
    private fun names(raw: String): List<String>? {
        val parts = raw.replace(regex("\\s+and\\s+"), ",").split(',').map(String::trim)
        return parts.takeIf { it.isNotEmpty() && it.all { part -> Regex(IDENTIFIER).matches(part) } }
    }

    private fun unique(values: List<String>) {
        if (values.map(String::lowercase).distinct().size != values.size) ambiguous("DUPLICATE_IDENTIFIERS")
    }

    private class Rational private constructor(val numerator: BigInteger, val denominator: BigInteger) {
        operator fun plus(other: Rational) = of(numerator * other.denominator + other.numerator * denominator, denominator * other.denominator)
        operator fun minus(other: Rational) = of(numerator * other.denominator - other.numerator * denominator, denominator * other.denominator)
        operator fun times(other: Rational) = of(numerator * other.numerator, denominator * other.denominator)
        operator fun div(other: Rational) = of(numerator * other.denominator, denominator * other.numerator)
        operator fun unaryMinus() = of(-numerator, denominator)

        fun json(): JsonPrimitive {
            val decimal = try {
                numerator.toBigDecimal().divide(denominator.toBigDecimal()).stripTrailingZeros()
            } catch (_: ArithmeticException) {
                unsupported("NON_TERMINATING_DECIMAL_REQUIRES_AN_OUTPUT_RULE")
            }
            if (decimal.toPlainString().length > 512) unsupported("RESULT_OUTSIDE_BOUNDS")
            return Json.parseToJsonElement(decimal.toPlainString()) as JsonPrimitive
        }

        companion object {
            fun of(number: BigDecimal): Rational = if (number.scale() >= 0) {
                of(number.unscaledValue(), BigInteger.TEN.pow(number.scale()))
            } else {
                of(number.unscaledValue() * BigInteger.TEN.pow(-number.scale()), BigInteger.ONE)
            }

            fun of(numerator: BigInteger, denominator: BigInteger): Rational {
                if (denominator.signum() == 0) ambiguous("DIVISION_BY_ZERO")
                if (numerator.bitLength() > 4_096 || denominator.bitLength() > 4_096) unsupported("ARITHMETIC_OUTSIDE_BOUNDS")
                val sign = denominator.signum().toBigInteger()
                val divisor = numerator.gcd(denominator)
                return Rational(numerator / divisor * sign, denominator / divisor * sign)
            }
        }
    }

    private fun numeric(value: BigDecimal, operation: String) = Answer(Rational.of(value).json(), operation)
    private fun numeric(value: Rational, operation: String) = Answer(value.json(), operation)

    private fun arithmetic(text: String): Answer? {
        val body = regex("(?:(?:what is|calculate|compute|evaluate)\\s+)?([0-9+*/×÷−().\\s-]+)[?]?").matchEntire(text)?.groupValues?.get(1) ?: return null
        val expression = body.trim().removeSuffix(".").trim()
        class Parser {
            var index = 0
            var tokens = 0

            fun spaces() {
                while (expression.getOrNull(index)?.isWhitespace() == true) index++
            }

            fun read(character: Char): Boolean {
                spaces()
                if (expression.getOrNull(index) != character) return false
                index++
                return true
            }

            fun atom(depth: Int): Rational {
                if (depth > 16 || ++tokens > 128) unsupported("ARITHMETIC_OUTSIDE_BOUNDS")
                if (read('+')) return atom(depth + 1)
                if (read('-') || read('−')) return -atom(depth + 1)
                if (read('(')) {
                    val value = sum(depth + 1)
                    if (!read(')')) unsupported("ARITHMETIC_SYNTAX_UNSUPPORTED")
                    return value
                }
                spaces()
                val token = Regex("[0-9]{1,12}(?:\\.[0-9]{1,6})?").matchAt(expression, index) ?: unsupported("ARITHMETIC_SYNTAX_UNSUPPORTED")
                index = token.range.last + 1
                return Rational.of(token.value.toBigDecimal())
            }

            fun product(depth: Int): Rational {
                var value = atom(depth)
                while (true) {
                    value = when {
                        read('*') || read('×') -> value * atom(depth)
                        read('/') || read('÷') -> value / atom(depth)
                        else -> return value
                    }
                }
            }

            fun sum(depth: Int): Rational {
                var value = product(depth)
                while (true) {
                    value = when {
                        read('+') -> value + product(depth)
                        read('-') || read('−') -> value - product(depth)
                        else -> return value
                    }
                }
            }
        }
        val parser = Parser()
        val value = parser.sum(0)
        parser.spaces()
        if (parser.index != expression.length) unsupported("ARITHMETIC_SYNTAX_UNSUPPORTED")
        return numeric(value, "EXACT_ARITHMETIC")
    }

    private fun cost(text: String): Answer? {
        val match = regex("($NUMBER) ($IDENTIFIER) costs? ($NUMBER) ($IDENTIFIER) each\\. (.+)\\. What is the (?:final|total) cost\\?").matchEntire(text) ?: return null
        val parts = match.groupValues
        val quantity = number(parts[1])
        if (quantity < BigDecimal.ZERO) ambiguous("NEGATIVE_ITEM_COUNT")
        val currency = root(parts[4])
        val adjustments = parts[5].split(regex("\\s+and\\s+|\\.\\s+"))
        if (adjustments.size !in 1..8) unsupported("ADJUSTMENT_COUNT_OUTSIDE_BOUNDS")
        var total = quantity * number(parts[3])
        for (adjustment in adjustments) {
            val add = regex("Add ($NUMBER) ($IDENTIFIER)(?: (?:shipping|tax|fees?))?").matchEntire(adjustment)
            val coupon = regex("subtract (?:a |an )?($NUMBER)-($IDENTIFIER) coupon").matchEntire(adjustment)
            val subtract = regex("subtract ($NUMBER) ($IDENTIFIER)(?: (?:coupon|discount))?").matchEntire(adjustment)
            val parsed = add ?: coupon ?: subtract ?: return null
            if (root(parsed.groupValues[2]) != currency) ambiguous("MIXED_CURRENCY_PREMISES")
            val amount = number(parsed.groupValues[1])
            total = if (add != null) total + amount else total - amount
        }
        return numeric(total, "UNIT_COST_WITH_ADJUSTMENTS")
    }

    private fun rate(text: String): Answer? {
        val pattern = "($NUMBER) ($IDENTIFIER) (packs?|produces?|makes?|prints?|process(?:es)?|fills?) ($NUMBER) ($IDENTIFIER) in ($NUMBER) (hours?|minutes?|seconds?)\\. At the same constant per-($IDENTIFIER) rate, how many ($IDENTIFIER) do ($NUMBER) ($IDENTIFIER) (pack|produce|make|print|process|fill) in ($NUMBER) (hours?|minutes?|seconds?)\\?"
        val parts = regex(pattern).matchEntire(text)?.groupValues ?: return null
        fun verb(raw: String) = when (raw.lowercase()) {
            "process", "processes" -> "process"
            else -> raw.lowercase().removeSuffix("s")
        }
        if (root(parts[2]) != root(parts[8]) || root(parts[2]) != root(parts[11]) || root(parts[5]) != root(parts[9]) || verb(parts[3]) != verb(parts[12])) {
            ambiguous("RATE_PREMISE_IDENTITIES_DO_NOT_MATCH")
        }
        val workers = integer(parts[1], 1..1_000_000)
        val newWorkers = integer(parts[10], 0..1_000_000)
        val amount = number(parts[4])
        val time = number(parts[6])
        val newTime = number(parts[13])
        if (amount < BigDecimal.ZERO || time <= BigDecimal.ZERO || newTime < BigDecimal.ZERO) ambiguous("INVALID_RATE_DOMAIN")
        fun seconds(unit: String) = when (root(unit)) {
            "hour" -> 3_600.toBigDecimal()
            "minute" -> 60.toBigDecimal()
            else -> BigDecimal.ONE
        }
        val produced = Rational.of(amount) / Rational.of(workers.toBigDecimal() * time * seconds(parts[7])) *
            Rational.of(newWorkers.toBigDecimal() * newTime * seconds(parts[14]))
        return numeric(produced, "CONSTANT_PER_AGENT_RATE")
    }

    private fun percentage(text: String): Answer? {
        val parts = regex("(?:A|The) value starts at ($NUMBER), (.+)\\. What is the final value\\?").matchEntire(text)?.groupValues ?: return null
        val changes = parts[2].split(regex(",\\s*(?:then\\s+)?"))
        if (changes.size !in 1..8) unsupported("PERCENTAGE_COUNT_OUTSIDE_BOUNDS")
        var value = number(parts[1])
        for (change in changes) {
            val step = regex("(increases|decreases) by ($NUMBER) (?:percent|%)").matchEntire(change)?.groupValues ?: return null
            val percent = number(step[2])
            if (percent < BigDecimal.ZERO) ambiguous("NEGATIVE_CHANGE_MAGNITUDE")
            if (value < BigDecimal.ZERO) ambiguous("NEGATIVE_BASE_PERCENTAGE_SEMANTICS_UNSPECIFIED")
            val factor = percent.movePointLeft(2)
            value *= if (step[1].equals("increases", true)) BigDecimal.ONE + factor else BigDecimal.ONE - factor
        }
        return numeric(value, "SEQUENTIAL_PERCENTAGE_CHANGES")
    }

    private fun linear(text: String): Answer? {
        val projection = LinearAnswerVerification.project(text.removeSuffix(".")) ?: return null
        return numeric(Rational.of(projection.numerator, projection.denominator), "UNIQUE_LINEAR_PROJECTION")
    }

    private fun possession(text: String): Answer? {
        val target = regex("(.+)\\. Who (?:last held the ($IDENTIFIER) before it entered the ($IDENTIFIER)|(?:holds|has) the ($IDENTIFIER)(?: now)?)\\?").matchEntire(text)?.groupValues ?: return null
        val clauses = target[1].split(". ")
        if (clauses.size !in 1..16) unsupported("EVENT_COUNT_OUTSIDE_BOUNDS")
        val objectName = (target[2].ifEmpty { target[4] }).lowercase()
        var holder: String? = null
        var location: String? = null
        var initialized = false
        val entries = mutableListOf<Pair<String, String>>()
        fun reference(raw: String): Boolean {
            if (raw.equals("it", true)) return initialized
            val parts = regex("(a|an|the|that) ($IDENTIFIER)").matchEntire(raw)?.groupValues ?: return false
            if (initialized && parts[1].lowercase() in setOf("a", "an")) return false
            return parts[2].equals(objectName, true)
        }
        fun transfer(from: String, to: String) {
            if (initialized && (location != null || !holder.equals(from, true))) ambiguous("CONTRADICTORY_POSSESSION_EVENTS")
            initialized = true
            holder = to
            location = null
        }
        fun put(person: String, place: String) {
            if (initialized && (location != null || !holder.equals(person, true))) ambiguous("CONTRADICTORY_POSSESSION_EVENTS")
            initialized = true
            entries += place.lowercase() to person
            holder = null
            location = place
        }
        for (clause in clauses) {
            val transferred = regex("($IDENTIFIER) (?:lent|gave|handed) ((?:a|an|the|that) $IDENTIFIER) to ($IDENTIFIER)(?:, who (?:put|placed) (it|(?:the|that) $IDENTIFIER) in (?:a|an|the) ($IDENTIFIER))?").matchEntire(clause)
            if (transferred != null) {
                val parts = transferred.groupValues
                if (!reference(parts[2])) ambiguous("MULTIPLE_OBJECTS_UNRESOLVED")
                transfer(parts[1], parts[3])
                if (parts[4].isNotBlank() && !reference(parts[4])) ambiguous("MULTIPLE_OBJECTS_UNRESOLVED")
                if (parts[5].isNotBlank()) put(parts[3], parts[5])
                continue
            }
            val stored = regex("($IDENTIFIER) (?:put|placed) (it|(?:a|an|the|that) $IDENTIFIER) in (?:a|an|the) ($IDENTIFIER)").matchEntire(clause)
            if (stored != null) {
                if (!reference(stored.groupValues[2])) ambiguous("MULTIPLE_OBJECTS_UNRESOLVED")
                put(stored.groupValues[1], stored.groupValues[3])
                continue
            }
            val retrieved = regex("($IDENTIFIER) (?:took|retrieved|removed) (it|(?:the|that) $IDENTIFIER) from (?:a|an|the) ($IDENTIFIER)").matchEntire(clause)
            if (retrieved != null) {
                val parts = retrieved.groupValues
                if (!reference(parts[2]) || !initialized || !location.equals(parts[3], true)) ambiguous("CONTRADICTORY_POSSESSION_EVENTS")
                holder = parts[1]
                location = null
                continue
            }
            val initial = regex("($IDENTIFIER) (?:holds|held|has|had) ((?:a|an|the) $IDENTIFIER)").matchEntire(clause)
            if (initial != null) {
                if (initialized || !reference(initial.groupValues[2])) ambiguous("CONTRADICTORY_POSSESSION_EVENTS")
                holder = initial.groupValues[1]
                initialized = true
                continue
            }
            return null
        }
        val answer = if (target[3].isNotEmpty()) {
            val candidates = entries.filter { it.first.equals(target[3], true) }
            if (candidates.size != 1) ambiguous("STORAGE_EVENT_NOT_UNIQUE")
            candidates.single().second
        } else {
            holder ?: ambiguous("NO_PERSON_CURRENTLY_HOLDS_THE_OBJECT")
        }
        return Answer(JsonPrimitive(answer), "FINITE_POSSESSION_EVENTS")
    }

    private fun ordering(text: String): Answer? {
        val target = regex("(.+)\\. Who arrived (first|second|third|fourth|fifth|sixth|seventh|eighth|last|1st|2nd|3rd|[4-8]th)\\?").matchEntire(text)?.groupValues ?: return null
        val statements = target[1].split(". ")
        if (statements.size !in 1..16) unsupported("ORDER_CONSTRAINT_COUNT_OUTSIDE_BOUNDS")
        val spellings = linkedMapOf<String, String>()
        val edges = mutableSetOf<Pair<String, String>>()
        fun order(subject: String, relation: String, other: String) {
            val first = subject.lowercase()
            val second = other.lowercase()
            spellings.putIfAbsent(first, subject)
            spellings.putIfAbsent(second, other)
            edges += if (relation.equals("before", true)) first to second else second to first
        }
        for (statement in statements) {
            val parts = regex("($IDENTIFIER) arrived (before|after) ($IDENTIFIER)(?: but (before|after) ($IDENTIFIER))?").matchEntire(statement)?.groupValues ?: return null
            order(parts[1], parts[2], parts[3])
            if (parts[4].isNotEmpty()) order(parts[1], parts[4], parts[5])
        }
        if (spellings.size !in 2..8) unsupported("ORDER_ENTITY_COUNT_OUTSIDE_BOUNDS")
        val people = spellings.keys.toList()
        val prerequisite = IntArray(people.size)
        for ((before, after) in edges) prerequisite[people.indexOf(after)] = prerequisite[people.indexOf(after)] or (1 shl people.indexOf(before))
        val ordinal = when (target[2].lowercase()) {
            "last" -> people.size
            "1st" -> 1
            "2nd" -> 2
            "3rd" -> 3
            else -> listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth").indexOf(target[2].lowercase()).let { if (it >= 0) it + 1 else target[2].take(1).toInt() }
        }
        if (ordinal > people.size) ambiguous("REQUESTED_POSITION_OUTSIDE_DECLARED_PEOPLE")
        val reachable = BooleanArray(1 shl people.size)
        reachable[0] = true
        val candidates = mutableSetOf<Int>()
        for (state in reachable.indices) {
            if (!reachable[state]) continue
            for (person in people.indices) {
                val bit = 1 shl person
                if (state and bit != 0 || prerequisite[person] and state != prerequisite[person]) continue
                reachable[state or bit] = true
                if (Integer.bitCount(state) == ordinal - 1) candidates += person
            }
        }
        if (!reachable.last()) ambiguous("INCONSISTENT_ORDER_CONSTRAINTS")
        if (candidates.size != 1) ambiguous("REQUESTED_ORDER_POSITION_NOT_UNIQUE")
        return Answer(JsonPrimitive(spellings.getValue(people[candidates.single()])), "FINITE_PARTIAL_ORDER")
    }

    private fun schedule(text: String): Answer? {
        val match = regex("Jobs (.+) take (.+) (minutes|hours|seconds)\\. (.+)\\. ($NUMBER) workers? each do one job at a time( without preemption)?\\. What is the earliest time all jobs finish\\?").matchEntire(text)?.groupValues ?: return null
        val taskNames = names(match[1]) ?: return null
        if (taskNames.size !in 1..8) unsupported("SCHEDULE_TASK_COUNT_OUTSIDE_BOUNDS")
        unique(taskNames)
        val durationText = match[2].replace(regex("\\s+and\\s+"), ",").split(',').map(String::trim)
        if (durationText.size != taskNames.size || durationText.any { !regex(NUMBER).matches(it) }) return null
        val durations = durationText.map { integer(it, 1..1_000_000).toInt() }
        val workers = integer(match[5], 1..8).toInt()
        val indices = taskNames.map(String::lowercase).withIndex().associate { it.value to it.index }
        val dependencies = taskNames.associate { it.lowercase() to linkedSetOf<String>() }
        val independent = mutableSetOf<String>()
        for (statement in match[4].split(regex(";\\s*|\\.\\s+"))) {
            val needs = regex("($IDENTIFIER) needs (.+) finished").matchEntire(statement)
            val alone = regex("($IDENTIFIER) is independent").matchEntire(statement)
            if (needs != null) {
                val name = needs.groupValues[1].lowercase()
                val after = names(needs.groupValues[2])?.map(String::lowercase) ?: return null
                if (name !in indices || after.any { it !in indices }) ambiguous("UNDECLARED_SCHEDULE_TASK")
                dependencies.getValue(name).addAll(after)
            } else if (alone != null) {
                val name = alone.groupValues[1].lowercase()
                if (name !in indices) ambiguous("UNDECLARED_SCHEDULE_TASK")
                independent += name
            } else {
                return null
            }
        }
        if (independent.any { dependencies.getValue(it).isNotEmpty() }) ambiguous("CONTRADICTORY_SCHEDULE_PREMISES")
        val reach = Array(taskNames.size) { BooleanArray(taskNames.size) }
        dependencies.forEach { (task, after) -> after.forEach { reach[indices.getValue(it)][indices.getValue(task)] = true } }
        for (middle in taskNames.indices) for (from in taskNames.indices) for (to in taskNames.indices) reach[from][to] = reach[from][to] || (reach[from][middle] && reach[middle][to])
        if (taskNames.indices.any { reach[it][it] }) ambiguous("CYCLIC_SCHEDULE")
        if (match[6].isEmpty() && workers > 1) {
            // Without an explicit uninterrupted-job premise, accept only graphs whose
            // width fits the workers. Then a critical-path schedule needs no preemption.
            val width = (1 until (1 shl taskNames.size)).maxOf { mask ->
                val included = taskNames.indices.filter { mask and (1 shl it) != 0 }
                if (included.all { a -> included.all { b -> a == b || (!reach[a][b] && !reach[b][a]) } }) included.size else 0
            }
            if (width > workers) ambiguous("PREEMPTION_POLICY_NOT_SPECIFIED")
        }
        val premises = buildJsonObject {
            put("workers", workers)
            put(
                "tasks",
                JsonArray(
                    taskNames.mapIndexed { index, name ->
                        buildJsonObject {
                            put("id", name.lowercase())
                            put("duration", durations[index])
                            put("after", JsonArray(dependencies.getValue(name.lowercase()).map(::JsonPrimitive)))
                        }
                    }
                )
            )
        }
        val result = FiniteReasoning.schedule(premises)
        return Answer(result.getValue("minimum_duration") as JsonPrimitive, "FINITE_DEPENDENCY_SCHEDULE")
    }

    private fun parallelSchedule(text: String): Answer? {
        val pattern = "Tasks ($IDENTIFIER) and ($IDENTIFIER) take ($NUMBER) and ($NUMBER) (minutes|hours|seconds) and can run in parallel\\. ($IDENTIFIER) takes ($NUMBER) (minutes|hours|seconds) and needs both finished\\. Starting at (minute|hour|second) ($NUMBER), what is the earliest finish time for ($IDENTIFIER)\\?"
        val parts = regex(pattern).matchEntire(text)?.groupValues ?: return null
        unique(listOf(parts[1], parts[2], parts[6]))
        if (root(parts[5]) != root(parts[8]) || root(parts[5]) != root(parts[9]) || !parts[6].equals(parts[11], true)) ambiguous("SCHEDULE_TARGET_OR_UNITS_DO_NOT_MATCH")
        val durations = listOf(parts[3], parts[4], parts[7]).map { integer(it, 1..1_000_000).toInt() }
        val start = number(parts[10])
        val taskNames = listOf(parts[1], parts[2], parts[6])
        val premises = buildJsonObject {
            put("workers", 2)
            put(
                "tasks",
                JsonArray(
                    taskNames.mapIndexed { index, name ->
                        buildJsonObject {
                            put("id", name)
                            put("duration", durations[index])
                            put("after", JsonArray(if (index == 2) taskNames.take(2).map(::JsonPrimitive) else emptyList()))
                        }
                    }
                )
            )
        }
        val duration = (FiniteReasoning.schedule(premises).getValue("minimum_duration") as JsonPrimitive).content.toBigDecimal()
        return numeric(start + duration, "FINITE_PARALLEL_DEPENDENCY_SCHEDULE")
    }

    private fun tokenActions(text: String): Answer? {
        val pattern = "You start with ($NUMBER) tokens?\\. Action ($IDENTIFIER) costs ($NUMBER) tokens? and adds ($NUMBER) tokens?(?:, net ($NUMBER))?; action ($IDENTIFIER) costs ($NUMBER) tokens? and ends the task\\. What is the fewest actions needed to end the task\\?"
        val parts = regex(pattern).matchEntire(text)?.groupValues ?: return null
        unique(listOf(parts[2], parts[6]))
        val initial = integer(parts[1], 0..999_999_999_999)
        val cost = integer(parts[3], 0..999_999_999_999)
        val adds = integer(parts[4], 0..999_999_999_999)
        val terminal = integer(parts[7], 0..999_999_999_999)
        val gain = adds - cost
        if (parts[5].isNotEmpty() && integer(parts[5], -999_999_999_999..999_999_999_999) != gain) ambiguous("CONTRADICTORY_ACTION_NET")
        if (initial >= terminal) return Answer(JsonPrimitive(1), "FINITE_TERMINAL_ACTION_COUNT")
        if (initial < cost || gain <= 0) ambiguous("TERMINAL_ACTION_UNREACHABLE")
        val difference = terminal - initial
        val repeats = difference / gain + if (difference % gain == 0L) 0 else 1
        return Answer(JsonPrimitive(repeats + 1), "FINITE_TERMINAL_ACTION_COUNT")
    }

    private fun labels(text: String): Answer? {
        val pattern = "Exactly one of ($NUMBER) (boxes|envelopes|containers) contains (?:a|an|the) ($IDENTIFIER)\\. (.+)\\. Exactly ($NUMBER) labels? (?:is|are) true\\. Which (box|envelope|container) contains the ($IDENTIFIER)\\?"
        val parts = regex(pattern).matchEntire(text)?.groupValues ?: return null
        val count = integer(parts[1], 2..16).toInt()
        val trueCount = integer(parts[5], 0..16).toInt()
        val singular = when (parts[2].lowercase()) {
            "boxes" -> "box"
            else -> parts[2].lowercase().removeSuffix("s")
        }
        if (singular != parts[6].lowercase() || !parts[3].equals(parts[7], true)) ambiguous("LOGIC_TARGET_DOES_NOT_MATCH")
        val statements = parts[4].split(regex(";\\s*")).map { statement ->
            regex("label ($IDENTIFIER) says (the $IDENTIFIER|it) is (not )?in ($IDENTIFIER)").matchEntire(statement)?.groupValues ?: return null
        }
        if (statements.size != count || trueCount > count) ambiguous("LOGIC_STATEMENT_COUNT_MISMATCH")
        val candidates = statements.map { it[1] }
        unique(candidates)
        val declared = candidates.map(String::lowercase)
        val truth = statements.map { statement ->
            if (!statement[2].equals("it", true) && !statement[2].equals("the " + parts[3], true)) ambiguous("LOGIC_OBJECT_DOES_NOT_MATCH")
            val referenced = statement[4].lowercase()
            if (referenced !in declared) ambiguous("UNDECLARED_LOGIC_CANDIDATE")
            candidates.filter { candidate -> (candidate.equals(referenced, true)) == statement[3].isEmpty() }
        }
        val premises = buildJsonObject {
            put("candidates", JsonArray(candidates.map(::JsonPrimitive)))
            put("true_for", JsonArray(truth.map { JsonArray(it.map(::JsonPrimitive)) }))
            put("true_count", trueCount)
        }
        val result = FiniteReasoning.logic(premises)
        val expected = (result["consistent_candidates"] as? JsonArray)?.singleOrNull() as? JsonPrimitive
        if (expected == null) ambiguous(if ((result["status"] as? JsonPrimitive)?.contentOrNull == "INCONSISTENT") "INCONSISTENT_LOGIC_PREMISES" else "LOGIC_TARGET_NOT_UNIQUE")
        return Answer(expected, "FINITE_EXACT_TRUE_COUNT")
    }
}
