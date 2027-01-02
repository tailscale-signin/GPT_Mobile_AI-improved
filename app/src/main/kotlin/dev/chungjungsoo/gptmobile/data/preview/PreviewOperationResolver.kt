package dev.chungjungsoo.gptmobile.data.preview

import dev.chungjungsoo.gptmobile.data.github.GitHubActionIdentity
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressPresentation
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressPresentation.PreviewKind
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Names the purpose of a step. The order is fixed: the recorded tool and action, the registered
 * tool family, the parent task, the meaning of the public text, single keywords, then a generic use.
 */
internal object PreviewOperationResolver {
    fun tool(name: String, arguments: JsonObject? = null, parent: PreviewOperation? = null): PreviewOperation {
        val family = name.githubOperationFamily().lowercase(Locale.ROOT)
        val canonical = GitHubActionIdentity.canonicalArguments(name, arguments ?: JsonObject(emptyMap()))
        val action = (canonical["action"] as? JsonPrimitive)?.contentOrNull.orEmpty().lowercase(Locale.ROOT)
        github(family, action, canonical)?.let { return it }
        exactTools[family]?.let { return it }
        val leaf = (name.substringAfterLast("__").takeIf { "__" in name && !it.matches(connectionSuffix) } ?: name.substringBefore("__"))
            .replace(camelBoundary, "$1_$2").lowercase(Locale.ROOT)
        exactTools[leaf]?.let { return it }
        val words = leaf.split(separators).filter(String::isNotBlank).toSet()
        toolFamilies.firstOrNull { (needed, _) -> needed.all { choices -> choices.any(words::contains) } }?.let { return it.second }
        return parent?.takeUnless { it.supporting } ?: text(leaf.replace('_', ' ')).takeUnless { it == PreviewOperation.THINKING } ?: PreviewOperation.TOOL_USE
    }

    /** Classify public text by what is done to which subject, not by any single word. */
    fun text(value: String, parent: PreviewOperation? = null): PreviewOperation {
        val line = value.take(MAX_TEXT).lineSequence().firstOrNull(String::isNotBlank).orEmpty()
        phrases.firstOrNull { (pattern, _) -> pattern.containsMatchIn(line) }?.let { return it.second }
        val verb = verbs.firstOrNull { (_, pattern) -> pattern.containsMatchIn(line) }?.first
        val subject = subjects.firstOrNull { (_, pattern) -> pattern.containsMatchIn(line) }?.first
        if (subject != null) frames[verb to subject]?.let { return it } ?: frames[null to subject]?.let { return it }
        if (verb != null) verbOnly[verb]?.let { return it }
        parent?.takeUnless { it.supporting }?.let { return it }
        return when (GitHubProgressPresentation.previewKind(line)) {
            PreviewKind.WEB -> PreviewOperation.WEB_BROWSING
            PreviewKind.INSPECT -> PreviewOperation.SOURCE_INSPECTION
            PreviewKind.EDIT -> PreviewOperation.EDITING
            PreviewKind.CHECKS -> PreviewOperation.CI_CHECKS
            PreviewKind.BRANCH -> PreviewOperation.BRANCH_INSPECTION
            PreviewKind.WAIT -> PreviewOperation.PROVIDER_WAIT
            PreviewKind.ATTENTION -> PreviewOperation.ERROR_RECOVERY
            PreviewKind.REVIEW -> PreviewOperation.EVALUATING
            PreviewKind.ACTIVITY -> PreviewOperation.THINKING
        }
    }

    private fun github(family: String, action: String, arguments: JsonObject): PreviewOperation? {
        fun any(vararg words: String) = words.any { it in action }
        val changes = action.split('_').any { it in mutations } && !any("status", "detail")
        return when (family) {
            "github_read" -> PreviewOperation.CODE_READING
            "github_search" -> if (any("issue")) PreviewOperation.ISSUE_INVENTORY else PreviewOperation.CODE_SEARCH
            "github_stage_patch" -> PreviewOperation.CODE_EDITING
            "github_write" -> PreviewOperation.CODE_EDITING
            "github_commit" -> when {
                any("delete") -> PreviewOperation.CONFIGURATION_CHANGE
                any("branch") -> PreviewOperation.BRANCH_CREATION
                else -> PreviewOperation.COMMIT_CREATION
            }
            "github_decide" -> PreviewOperation.USER_DECISION
            "github_repository" -> when {
                any("clone") -> PreviewOperation.REPOSITORY_CLONING
                changes || any("fork", "import") -> PreviewOperation.CONFIGURATION_CHANGE
                else -> PreviewOperation.REPOSITORY_INSPECTION
            }
            "github_context" -> when {
                any("check") -> PreviewOperation.CI_CHECKS
                any("change", "compare", "diff") -> PreviewOperation.CHANGE_COMPARISON
                any("commit") -> PreviewOperation.COMMIT_INSPECTION
                any("branch", "resolve") -> PreviewOperation.BRANCH_INSPECTION
                any("index") -> PreviewOperation.CODE_GRAPH
                any("capabilit") -> PreviewOperation.ACCESS_CHECK
                any("recover", "efficiency") -> PreviewOperation.CACHE_RETRIEVAL
                else -> PreviewOperation.REPOSITORY_INSPECTION
            }
            "github_ci", "github_watch_checks" -> when {
                any("dispatch", "rerun", "cancel") -> PreviewOperation.CI_DISPATCH
                any("log") -> PreviewOperation.CI_LOGS
                any("artifact") -> PreviewOperation.PACKAGING
                any("definition", "workflows") -> PreviewOperation.CI_DEFINITIONS
                any("job") -> PreviewOperation.CI_JOBS
                any("run") -> PreviewOperation.CI_RUNS
                else -> PreviewOperation.CI_CHECKS
            }
            "github_pr" -> when {
                any("copilot") -> PreviewOperation.CODING_AGENT
                changes || action in setOf("review", "reply", "ready", "draft") -> PreviewOperation.PULL_REQUEST_CREATION
                any("review", "comment", "thread") -> PreviewOperation.PULL_REQUEST_REVIEWS
                else -> PreviewOperation.PULL_REQUEST_INSPECTION
            }
            "github_issue" -> when {
                changes -> PreviewOperation.ISSUE_MANAGEMENT
                any("list", "headers") || action.isEmpty() && "issue_number" !in arguments -> PreviewOperation.ISSUE_INVENTORY
                else -> PreviewOperation.ISSUE_INSPECTION
            }
            "github_release" -> if (changes) PreviewOperation.RELEASE_CREATION else PreviewOperation.RELEASE_INSPECTION
            "repository_graph" -> PreviewOperation.CODE_GRAPH
            "repository_workspace" -> when {
                any("clone") -> PreviewOperation.REPOSITORY_CLONING
                any("test") -> PreviewOperation.UNIT_TESTING
                any("build") -> PreviewOperation.BUILD_EXECUTION
                any("run", "exec", "command") -> PreviewOperation.TERMINAL_EXECUTION
                any("diff") -> PreviewOperation.CHANGE_COMPARISON
                any("write", "edit", "patch") -> PreviewOperation.CODE_EDITING
                any("read", "file") -> PreviewOperation.CODE_READING
                else -> PreviewOperation.REPOSITORY_WORKSPACE
            }
            else -> null
        }
    }

    private const val MAX_TEXT = 400
    private val separators = Regex("[_./:\\-\\s]+")
    private val camelBoundary = Regex("([a-z0-9])([A-Z])")
    private val connectionSuffix = Regex("(?i)[0-9a-f]{6,}|[a-z]?\\d+")
    private val mutations = setOf("create", "update", "merge", "close", "reopen", "comment", "label", "assign", "delete", "edit", "submit", "request", "publish", "upload", "lock", "enable", "disable")

    private val exactTools: Map<String, PreviewOperation> = mapOf(
        "web_search" to PreviewOperation.WEB_SEARCH,
        "multi_search" to PreviewOperation.WEB_SEARCH,
        "news" to PreviewOperation.NEWS_SEARCH,
        "read_url" to PreviewOperation.WEB_READING,
        "fetch_webpage" to PreviewOperation.WEB_READING,
        "read_webpage" to PreviewOperation.WEB_READING,
        "crawler" to PreviewOperation.WEB_READING,
        "jina_crawler_fetch" to PreviewOperation.WEB_READING,
        "read_paper" to PreviewOperation.ACADEMIC_RESEARCH,
        "research_examine_article" to PreviewOperation.ARTICLE_READING,
        "airbnb" to PreviewOperation.LODGING_SEARCH,
        "show_photos" to PreviewOperation.PHOTO_SEARCH,
        "amazon" to PreviewOperation.PRODUCT_SEARCH,
        "current_date" to PreviewOperation.TIME_CHECK,
        "device_location" to PreviewOperation.LOCATION_LOOKUP,
        "delegate_to_model" to PreviewOperation.MODEL_CONSULTATION,
        "local_assist_plan" to PreviewOperation.PLANNING,
        "discover_available_tools" to PreviewOperation.TOOL_DISCOVERY,
        "read_recovery_context" to PreviewOperation.CACHE_RETRIEVAL,
        "read_saved_result" to PreviewOperation.CACHE_RETRIEVAL,
        "memory" to PreviewOperation.MEMORY_RECALL,
        "memory_recall" to PreviewOperation.MEMORY_RECALL,
        "memory_search" to PreviewOperation.MEMORY_RECALL,
        "memory_capture" to PreviewOperation.MEMORY_CAPTURE,
        "memory_save" to PreviewOperation.MEMORY_CAPTURE,
        "memory_add" to PreviewOperation.MEMORY_CAPTURE,
        "memory_upsert" to PreviewOperation.MEMORY_CAPTURE,
        "list_directory" to PreviewOperation.FOLDER_LISTING,
        "query_database" to PreviewOperation.DATABASE_RETRIEVAL,
        "http_request" to PreviewOperation.NETWORK_REQUEST,
        "execute_code" to PreviewOperation.CODE_EXECUTION,
        "translate_text" to PreviewOperation.TRANSLATING,
        "document_block_read" to PreviewOperation.DOCUMENT_ANALYSIS
    )

    /** Ordered from specific to general. Every inner set needs at least one matching word. */
    private val toolFamilies: List<Pair<List<Set<String>>, PreviewOperation>> = listOf(
        listOf(setOf("delegate", "delegation", "subagent")) to PreviewOperation.MODEL_CONSULTATION,
        listOf(setOf("memory", "memories", "recall"), setOf("add", "save", "create", "write", "store", "remember")) to PreviewOperation.MEMORY_CAPTURE,
        listOf(setOf("memory", "memories", "recall", "observations", "entities", "nodes")) to PreviewOperation.MEMORY_RECALL,
        listOf(setOf("weather", "forecast")) to PreviewOperation.WEATHER_CHECK,
        listOf(setOf("route", "routes", "directions", "isochrone")) to PreviewOperation.ROUTE_PLANNING,
        listOf(setOf("nearby", "places", "poi", "restrooms", "restaurants")) to PreviewOperation.PLACE_SEARCH,
        listOf(setOf("location", "geocode", "gps", "map", "maps")) to PreviewOperation.LOCATION_LOOKUP,
        listOf(setOf("calendar", "event", "events", "agenda")) to PreviewOperation.CALENDAR_ACCESS,
        listOf(setOf("contact", "contacts")) to PreviewOperation.CONTACT_LOOKUP,
        listOf(setOf("sms", "email", "mail", "message", "messages", "inbox", "gmail")) to PreviewOperation.MESSAGE_ACCESS,
        listOf(setOf("airbnb", "hotel", "hotels", "lodging")) to PreviewOperation.LODGING_SEARCH,
        listOf(setOf("product", "products", "shopping", "amazon", "ebay", "price")) to PreviewOperation.PRODUCT_SEARCH,
        listOf(setOf("translate", "translation")) to PreviewOperation.TRANSLATING,
        listOf(setOf("calculate", "calculator", "math", "arithmetic")) to PreviewOperation.CALCULATION,
        listOf(setOf("paper", "papers", "arxiv", "scholar", "pubmed", "academic")) to PreviewOperation.ACADEMIC_RESEARCH,
        listOf(setOf("news", "headlines")) to PreviewOperation.NEWS_SEARCH,
        listOf(setOf("image", "picture", "photo"), setOf("generate", "create", "draw", "render")) to PreviewOperation.IMAGE_GENERATION,
        listOf(setOf("image", "images", "picture", "photo", "screenshot")) to PreviewOperation.IMAGE_INSPECTION,
        listOf(setOf("chart", "plot", "graph"), setOf("create", "generate", "render", "draw")) to PreviewOperation.CHART_GENERATION,
        listOf(setOf("audio", "speech", "tts", "voice"), setOf("generate", "create", "synthesize")) to PreviewOperation.AUDIO_GENERATION,
        listOf(setOf("audio", "speech", "voice", "transcribe", "transcription")) to PreviewOperation.SPEECH_PROCESSING,
        listOf(setOf("spreadsheet", "xlsx", "sheet", "sheets"), setOf("create", "generate", "write")) to PreviewOperation.SPREADSHEET_GENERATION,
        listOf(setOf("presentation", "slides", "pptx"), setOf("create", "generate", "write")) to PreviewOperation.PRESENTATION_GENERATION,
        listOf(setOf("document", "docx", "report"), setOf("create", "generate", "write")) to PreviewOperation.DOCUMENT_GENERATION,
        listOf(setOf("pdf")) to PreviewOperation.PDF_INSPECTION,
        listOf(setOf("clone")) to PreviewOperation.REPOSITORY_CLONING,
        listOf(setOf("test", "tests", "pytest", "junit"), setOf("integration")) to PreviewOperation.INTEGRATION_TESTING,
        listOf(setOf("test", "tests", "pytest", "junit"), setOf("run", "execute")) to PreviewOperation.UNIT_TESTING,
        listOf(setOf("benchmark", "benchmarks")) to PreviewOperation.BENCHMARKING,
        listOf(setOf("build", "compile", "gradle"), setOf("run", "execute", "start", "build")) to PreviewOperation.BUILD_EXECUTION,
        listOf(setOf("install"), setOf("package", "packages", "dependency", "dependencies")) to PreviewOperation.DEPENDENCY_INSTALLATION,
        listOf(setOf("dependency", "dependencies")) to PreviewOperation.DEPENDENCY_INSPECTION,
        listOf(setOf("deploy", "deployment")) to PreviewOperation.DEPLOYMENT,
        listOf(setOf("pull"), setOf("create", "update", "merge", "close")) to PreviewOperation.PULL_REQUEST_CREATION,
        listOf(setOf("pull"), setOf("request", "requests")) to PreviewOperation.PULL_REQUEST_INSPECTION,
        listOf(setOf("issue", "issues"), setOf("create", "update", "close", "comment", "add")) to PreviewOperation.ISSUE_MANAGEMENT,
        listOf(setOf("issue"), setOf("get", "read", "fetch")) to PreviewOperation.ISSUE_INSPECTION,
        listOf(setOf("issue", "issues")) to PreviewOperation.ISSUE_INVENTORY,
        listOf(setOf("commit", "push"), setOf("create", "push")) to PreviewOperation.COMMIT_CREATION,
        listOf(setOf("commit", "commits")) to PreviewOperation.COMMIT_INSPECTION,
        listOf(setOf("branch"), setOf("create")) to PreviewOperation.BRANCH_CREATION,
        listOf(setOf("branch", "branches")) to PreviewOperation.BRANCH_INSPECTION,
        listOf(setOf("release", "releases", "tag", "tags")) to PreviewOperation.RELEASE_INSPECTION,
        listOf(setOf("logs", "log"), setOf("job", "workflow", "build")) to PreviewOperation.CI_LOGS,
        listOf(setOf("workflow", "workflows", "actions")) to PreviewOperation.CI_RUNS,
        listOf(setOf("code"), setOf("search", "find")) to PreviewOperation.CODE_SEARCH,
        listOf(setOf("repository", "repositories", "repo")) to PreviewOperation.REPOSITORY_INSPECTION,
        listOf(setOf("shell", "terminal", "command", "bash", "powershell")) to PreviewOperation.TERMINAL_EXECUTION,
        listOf(setOf("sql", "database", "db", "query"), setOf("sql", "database", "db", "table", "tables")) to PreviewOperation.DATABASE_RETRIEVAL,
        listOf(setOf("file", "files"), setOf("delete", "remove")) to PreviewOperation.FILE_REMOVAL,
        listOf(setOf("file", "files"), setOf("write", "save", "create", "edit", "move", "copy")) to PreviewOperation.STORAGE_OPERATION,
        listOf(setOf("file", "files"), setOf("search", "find")) to PreviewOperation.FILE_SEARCH,
        listOf(setOf("directory", "folder", "directories", "folders")) to PreviewOperation.FOLDER_LISTING,
        listOf(setOf("file", "files")) to PreviewOperation.FILE_RETRIEVAL,
        listOf(setOf("document", "documents", "docs", "doc"), setOf("search", "library", "resolve")) to PreviewOperation.DOCUMENTATION_READING,
        listOf(setOf("document", "documents", "doc")) to PreviewOperation.DOCUMENT_ANALYSIS,
        listOf(setOf("browse", "browser", "navigate", "website")) to PreviewOperation.WEB_BROWSING,
        listOf(setOf("url", "webpage", "crawl", "scrape", "extract", "page")) to PreviewOperation.WEB_READING,
        listOf(setOf("search", "brave", "tavily", "exa", "duckduckgo", "searxng", "serper")) to PreviewOperation.WEB_SEARCH,
        listOf(setOf("date", "time", "datetime", "timezone")) to PreviewOperation.TIME_CHECK,
        listOf(setOf("http", "request", "api")) to PreviewOperation.NETWORK_REQUEST,
        listOf(setOf("diagnostic", "diagnostics", "health")) to PreviewOperation.DIAGNOSTICS
    )

    private enum class Verb { SEARCH, READ, COMPARE, EDIT, WRITE, RUN, CONNECT, WAIT, RETRY, ANALYZE, SUMMARIZE, VERIFY, PLAN, THINK }

    private enum class Subject {
        REVIEW,
        PULL_REQUEST,
        ISSUE,
        LOG,
        JOB,
        WORKFLOW,
        CHECK,
        ARTIFACT,
        RELEASE,
        COMMIT,
        BRANCH,
        DEPENDENCY,
        SECURITY,
        TEST,
        BUILD,
        BENCHMARK,
        SOURCE,
        REPOSITORY,
        GATEWAY,
        PROVIDER,
        MODEL,
        CONNECTION,
        QUEUE,
        MEMORY,
        SAVED,
        TOOL,
        WEB,
        CITATION,
        PDF,
        IMAGE,
        SPREADSHEET,
        SLIDES,
        CHART,
        TABLE,
        DATABASE,
        DOCUMENT,
        FILE,
        AUDIO,
        EVIDENCE,
        ANSWER
    }

    private fun word(pattern: String) = Regex("\\b(?:$pattern)\\b", RegexOption.IGNORE_CASE)

    private val phrases: List<Pair<Regex, PreviewOperation>> = listOf(
        word("waiting for your (?:choice|decision|answer|approval)") to PreviewOperation.USER_DECISION,
        word("waiting for (?:available )?memory") to PreviewOperation.MEMORY_MANAGEMENT,
        word("waiting for (?:the )?tool results?") to PreviewOperation.TOOL_WAIT,
        word("waiting for (?:the )?remote job") to PreviewOperation.BACKGROUND_EXECUTION,
        word("waiting for (?:the )?provider|provider limited|provider retry") to PreviewOperation.PROVIDER_WAIT,
        word("reconnecting|connection to recover|restoring the connection") to PreviewOperation.CONNECTION_RESTORATION,
        word("restored \\d+ saved results?|saved work|saved results?") to PreviewOperation.CACHE_RETRIEVAL,
        word("recovering|recovered") to PreviewOperation.ERROR_RECOVERY,
        word("retrying|trying again") to PreviewOperation.RETRYING,
        word("queued") to PreviewOperation.QUEUE_MANAGEMENT,
        word("final answer|response together") to PreviewOperation.FINAL_ANSWER,
        word("copilot task") to PreviewOperation.CODING_AGENT
    )

    private val verbs: List<Pair<Verb, Regex>> = listOf(
        Verb.WAIT to word("waiting|awaiting|paused"),
        Verb.SEARCH to word("search(?:ing)?|locat(?:e|ing)|find(?:ing)?|look(?:ing)? (?:up|for)|refining|discover(?:ing)?"),
        Verb.COMPARE to word("compar(?:e|ing)|diff(?:ing)?|contrast(?:ing)?"),
        Verb.EDIT to word("edit(?:ing)?|updat(?:e|ing)|patch(?:ing)?|apply(?:ing)?|chang(?:e|ing)|fix(?:ing)?|merg(?:e|ing)|clos(?:e|ing)"),
        Verb.WRITE to word("writ(?:e|ing)|draft(?:ing)?|creat(?:e|ing)|generat(?:e|ing)|prepar(?:e|ing)|produc(?:e|ing)"),
        Verb.RUN to word("run(?:ning)?|execut(?:e|ing)|build(?:ing)?|test(?:ing)?|install(?:ing)?|launch(?:ing)?"),
        Verb.CONNECT to word("connect(?:ing)?|contact(?:ing)?|synchroni[sz](?:e|ing)|load(?:ing)?"),
        Verb.VERIFY to word("verif(?:y|ying)|validat(?:e|ing)|confirm(?:ing)?|recheck(?:ing)?|reconcil(?:e|ing)"),
        Verb.SUMMARIZE to word("summari[sz](?:e|ing)|organi[sz](?:e|ing)|combin(?:e|ing)|synthesi[sz](?:e|ing)|condens(?:e|ing)"),
        Verb.ANALYZE to word("analy[sz](?:e|ing)|identif(?:y|ying)|investigat(?:e|ing)|trac(?:e|ing)|diagnos(?:e|ing)|debug(?:ging)?|evaluat(?:e|ing)"),
        Verb.PLAN to word("plan(?:ning)?|choos(?:e|ing)|decid(?:e|ing)|schedul(?:e|ing)"),
        Verb.READ to word("read(?:ing)?|examin(?:e|ing)|inspect(?:ing)?|open(?:ing)?|check(?:ing)?|review(?:ing)?|retriev(?:e|ing)|fetch(?:ing)?|collect(?:ing)?|gather(?:ing)?|list(?:ing)?|mapping|browsing"),
        Verb.THINK to word("think(?:ing)?|reason(?:ing)?|consider(?:ing)?|understand(?:ing)?")
    )

    private val subjects: List<Pair<Subject, Regex>> = listOf(
        Subject.REVIEW to word("review feedback|review comments?|review decisions?|pull[- ]request (?:feedback|discussion|reviews?)|pr reviews?"),
        Subject.PULL_REQUEST to word("pull[- ]requests?|prs?"),
        Subject.ISSUE to word("issues?|bug reports?|diagnostic reports?"),
        Subject.LOG to word("logs?"),
        Subject.JOB to word("jobs?"),
        Subject.WORKFLOW to word("workflows?|pipelines?"),
        Subject.CHECK to word("checks?|ci"),
        Subject.ARTIFACT to word("artifacts?|packages?|apks?"),
        Subject.RELEASE to word("releases?|tags?"),
        Subject.COMMIT to word("commits?|commit-history|history"),
        Subject.BRANCH to word("branch(?:es)?|revisions?"),
        Subject.DEPENDENCY to word("dependenc(?:y|ies)"),
        Subject.SECURITY to word("security|vulnerabilit(?:y|ies)|credentials?"),
        Subject.TEST to word("tests?"),
        Subject.BUILD to word("builds?|compilation"),
        Subject.BENCHMARK to word("benchmarks?"),
        Subject.SOURCE to word("source(?: code| files?)?|code|implementation"),
        Subject.REPOSITORY to word("repositor(?:y|ies)|github|codebase"),
        Subject.GATEWAY to word("gateway"),
        Subject.PROVIDER to word("providers?"),
        Subject.MODEL to word("models?|profiles?"),
        Subject.CONNECTION to word("connections?|network|server"),
        Subject.QUEUE to word("queue"),
        Subject.MEMORY to word("memor(?:y|ies)|preferences|facts"),
        Subject.SAVED to word("saved"),
        Subject.TOOL to word("tools?"),
        Subject.CITATION to word("citations?|references?"),
        Subject.WEB to word("web|websites?|webpages?|internet|online|articles?|news|sources"),
        Subject.PDF to word("pdfs?"),
        Subject.IMAGE to word("images?|photos?|pictures?|screenshots?"),
        Subject.SPREADSHEET to word("spreadsheets?|workbooks?"),
        Subject.SLIDES to word("slides?|presentations?"),
        Subject.CHART to word("charts?|graphs?|plots?"),
        Subject.TABLE to word("tables?"),
        Subject.DATABASE to word("databases?|sql"),
        Subject.DOCUMENT to word("documents?|documentation|manuals?"),
        Subject.FILE to word("files?|folders?"),
        Subject.AUDIO to word("audio|speech|voice"),
        Subject.EVIDENCE to word("evidence|findings?|results?"),
        Subject.ANSWER to word("answer|response|reply")
    )

    /** What each verb means for each subject. A null verb is the usual reading of that subject. */
    private val frames: Map<Pair<Verb?, Subject>, PreviewOperation> = buildMap {
        fun add(subject: Subject, usual: PreviewOperation, vararg specific: Pair<Verb, PreviewOperation>) {
            put(null to subject, usual)
            specific.forEach { (verb, operation) -> put(verb to subject, operation) }
        }
        add(Subject.REVIEW, PreviewOperation.PULL_REQUEST_REVIEWS)
        add(Subject.PULL_REQUEST, PreviewOperation.PULL_REQUEST_INSPECTION, Verb.WRITE to PreviewOperation.PULL_REQUEST_CREATION, Verb.EDIT to PreviewOperation.PULL_REQUEST_CREATION)
        add(Subject.ISSUE, PreviewOperation.ISSUE_INSPECTION, Verb.SEARCH to PreviewOperation.ISSUE_INVENTORY, Verb.EDIT to PreviewOperation.ISSUE_MANAGEMENT, Verb.WRITE to PreviewOperation.ISSUE_MANAGEMENT)
        add(Subject.LOG, PreviewOperation.CI_LOGS)
        add(Subject.JOB, PreviewOperation.CI_JOBS, Verb.PLAN to PreviewOperation.JOB_SCHEDULING)
        add(Subject.WORKFLOW, PreviewOperation.CI_RUNS, Verb.RUN to PreviewOperation.CI_DISPATCH)
        add(Subject.CHECK, PreviewOperation.CI_CHECKS)
        add(Subject.ARTIFACT, PreviewOperation.PACKAGING)
        add(Subject.RELEASE, PreviewOperation.RELEASE_INSPECTION, Verb.WRITE to PreviewOperation.RELEASE_CREATION)
        add(Subject.COMMIT, PreviewOperation.COMMIT_INSPECTION, Verb.WRITE to PreviewOperation.COMMIT_CREATION)
        add(Subject.BRANCH, PreviewOperation.BRANCH_INSPECTION, Verb.WRITE to PreviewOperation.BRANCH_CREATION, Verb.COMPARE to PreviewOperation.CHANGE_COMPARISON)
        add(Subject.DEPENDENCY, PreviewOperation.DEPENDENCY_INSPECTION, Verb.ANALYZE to PreviewOperation.DEPENDENCY_ANALYSIS, Verb.RUN to PreviewOperation.DEPENDENCY_INSTALLATION)
        add(Subject.SECURITY, PreviewOperation.SECURITY_AUDIT)
        add(Subject.TEST, PreviewOperation.UNIT_TESTING)
        add(Subject.BUILD, PreviewOperation.CI_CHECKS, Verb.RUN to PreviewOperation.BUILD_EXECUTION)
        add(Subject.BENCHMARK, PreviewOperation.BENCHMARKING)
        add(Subject.SOURCE, PreviewOperation.CODE_READING, Verb.SEARCH to PreviewOperation.CODE_SEARCH, Verb.EDIT to PreviewOperation.CODE_EDITING, Verb.WRITE to PreviewOperation.CODE_GENERATION, Verb.ANALYZE to PreviewOperation.DEBUGGING, Verb.COMPARE to PreviewOperation.CHANGE_COMPARISON)
        add(Subject.REPOSITORY, PreviewOperation.REPOSITORY_INSPECTION, Verb.SEARCH to PreviewOperation.CODE_SEARCH, Verb.CONNECT to PreviewOperation.GITHUB_OPERATION)
        add(Subject.GATEWAY, PreviewOperation.GATEWAY_CONNECTION)
        add(Subject.PROVIDER, PreviewOperation.PROVIDER_WAIT, Verb.PLAN to PreviewOperation.CLOUD_MODEL_SELECTION)
        add(Subject.MODEL, PreviewOperation.MODEL_CONSULTATION, Verb.CONNECT to PreviewOperation.LOCAL_MODEL_LOADING, Verb.PLAN to PreviewOperation.CLOUD_MODEL_SELECTION)
        add(Subject.CONNECTION, PreviewOperation.SERVER_COMMUNICATION, Verb.WAIT to PreviewOperation.CONNECTION_RESTORATION)
        add(Subject.QUEUE, PreviewOperation.QUEUE_MANAGEMENT)
        add(Subject.MEMORY, PreviewOperation.MEMORY_RECALL, Verb.WRITE to PreviewOperation.MEMORY_CAPTURE)
        add(Subject.SAVED, PreviewOperation.CACHE_RETRIEVAL)
        add(Subject.TOOL, PreviewOperation.TOOL_DISCOVERY)
        add(Subject.CITATION, PreviewOperation.CITATION_COLLECTION)
        add(Subject.WEB, PreviewOperation.WEB_READING, Verb.SEARCH to PreviewOperation.WEB_SEARCH, Verb.VERIFY to PreviewOperation.SOURCE_VERIFICATION, Verb.COMPARE to PreviewOperation.DATA_COMPARISON)
        add(Subject.PDF, PreviewOperation.PDF_INSPECTION)
        add(Subject.IMAGE, PreviewOperation.IMAGE_INSPECTION, Verb.WRITE to PreviewOperation.IMAGE_GENERATION)
        add(Subject.SPREADSHEET, PreviewOperation.DOCUMENT_ANALYSIS, Verb.WRITE to PreviewOperation.SPREADSHEET_GENERATION)
        add(Subject.SLIDES, PreviewOperation.DOCUMENT_ANALYSIS, Verb.WRITE to PreviewOperation.PRESENTATION_GENERATION)
        add(Subject.CHART, PreviewOperation.DATA_VISUALIZATION, Verb.WRITE to PreviewOperation.CHART_GENERATION)
        add(Subject.TABLE, PreviewOperation.TABLE_GENERATION)
        add(Subject.DATABASE, PreviewOperation.DATABASE_RETRIEVAL)
        add(Subject.DOCUMENT, PreviewOperation.DOCUMENT_ANALYSIS, Verb.WRITE to PreviewOperation.DOCUMENT_GENERATION)
        add(Subject.FILE, PreviewOperation.FILE_RETRIEVAL, Verb.SEARCH to PreviewOperation.FILE_SEARCH, Verb.WRITE to PreviewOperation.STORAGE_OPERATION, Verb.EDIT to PreviewOperation.STORAGE_OPERATION)
        add(Subject.AUDIO, PreviewOperation.SPEECH_PROCESSING, Verb.WRITE to PreviewOperation.AUDIO_GENERATION)
        add(
            Subject.EVIDENCE,
            PreviewOperation.ORGANIZING,
            Verb.ANALYZE to PreviewOperation.ANALYZING,
            Verb.COMPARE to PreviewOperation.COMPARING,
            Verb.VERIFY to PreviewOperation.EVALUATING,
            Verb.READ to PreviewOperation.EVALUATING,
            Verb.SUMMARIZE to PreviewOperation.EVIDENCE_ORGANIZATION
        )
        add(Subject.ANSWER, PreviewOperation.FINAL_ANSWER, Verb.EDIT to PreviewOperation.EDITING)
    }

    private val verbOnly: Map<Verb, PreviewOperation> = mapOf(
        Verb.SEARCH to PreviewOperation.IDENTIFYING,
        Verb.COMPARE to PreviewOperation.COMPARING,
        Verb.EDIT to PreviewOperation.EDITING,
        Verb.WRITE to PreviewOperation.WRITING,
        Verb.RUN to PreviewOperation.TERMINAL_EXECUTION,
        Verb.CONNECT to PreviewOperation.SERVER_COMMUNICATION,
        Verb.WAIT to PreviewOperation.PROVIDER_WAIT,
        Verb.RETRY to PreviewOperation.RETRYING,
        Verb.ANALYZE to PreviewOperation.INVESTIGATING,
        Verb.SUMMARIZE to PreviewOperation.SUMMARIZING,
        Verb.VERIFY to PreviewOperation.EVALUATING,
        Verb.PLAN to PreviewOperation.PLANNING,
        Verb.THINK to PreviewOperation.THINKING
    )
}
