package dev.chungjungsoo.gptmobile.data.catalog

/**
 * Provider-hosted public catalogues checked in docs/marketplace-free-mcp.md.
 * A preset only prefills connection setup. Capabilities are searchable descriptions,
 * never tool grants or entries in the shared web-search engine list.
 */
private fun publicMcp(
    id: String,
    name: String,
    author: String,
    category: McpCategory,
    icon: String,
    endpoint: String,
    docs: String,
    description: String,
    capabilities: List<String>,
    notice: String
) = McpPreset(
    id = id,
    name = name,
    author = author,
    category = category,
    iconName = icon,
    commandOrUrl = endpoint,
    websiteUrl = docs,
    description = description,
    toolCapabilities = capabilities,
    suggestedAuthType = "NONE",
    pricing = McpPricingType.FREE,
    verifiedRemote = true,
    setupInstructions = "No account or key required. Tool requests go to $author. $notice"
)

internal val freeMcpPresets: List<McpPreset> = listOf(
    publicMcp(
        "artnap", "Artnap", "Artnap", McpCategory.DATABASE, "art",
        "https://artnap.com/mcp", "https://artnap.com/developers",
        "Find museum art by artist, era, colour or format and check its source.",
        listOf("Search public domain artwork", "Look up museums and licences"),
        "Check the museum record and licence for each image. Free downloads have a size limit."
    ),
    publicMcp(
        "onlyfonts", "OnlyFonts", "OnlyFonts", McpCategory.PRODUCTIVITY, "art",
        "https://mcp.onlyfonts.ai/mcp", "https://onlyfonts.ai/docs/mcp",
        "Find typefaces by style, language or use and get CSS for a selected family.",
        listOf("Search fonts and icons", "Find font details and stylesheet links"),
        "Review each font’s licence before embedding it. Loading a stylesheet contacts the font host."
    ),
    publicMcp(
        "colorbox", "Colorbox", "Colorbox", McpCategory.PRODUCTIVITY, "palette",
        "https://colorbox.io/mcp", "https://colorbox.io/docs/mcp",
        "Build a colour palette, measure contrast and adjust text colours for readability.",
        listOf("Generate palettes", "Check and repair text contrast"),
        "Usage is limited per IP address. Anyone with a palette review link can see the colours."
    ),
    publicMcp(
        "colors-to", "Colors.to", "Colors.to", McpCategory.DEVELOPMENT, "palette",
        "https://colors.to/mcp", "https://colors.to/developers",
        "Inspect CSS colour tokens, mix colours and build Tailwind scales for an interface.",
        listOf("Audit CSS tokens", "Compare WCAG and APCA contrast", "Generate UI themes"),
        "Send only the colour values or public design tokens you want to check."
    ),
    publicMcp(
        "synonymx", "SynonymX", "SynonymX", McpCategory.PRODUCTIVITY, "book",
        "https://www.synonymx.com/mcp", "https://www.synonymx.com/mcp-guide",
        "Find a word from a description, look up synonyms or translate a single word.",
        listOf("Reverse dictionary", "Search words", "Check supported languages"),
        "Coverage varies by language. Use short, public phrases."
    ),
    publicMcp(
        "world-holidays", "World Holidays", "Omikuji", McpCategory.PRODUCTIVITY, "schedule",
        "https://holiday.omikuji.dev/mcp", "https://holiday.omikuji.dev/en/ai/",
        "Compare public holidays, long weekends and working days across regions.",
        listOf("Check holiday dates", "Count business days", "Find long weekends"),
        "Company closures can differ from the public calendar."
    ),
    publicMcp(
        "clockcrest", "ClockCrest", "ClockCrest", McpCategory.PRODUCTIVITY, "schedule",
        "https://clockcrest.com/mcp", "https://clockcrest.com/developers/mcp/",
        "Compare time zones, convert dates between calendars and find sunrise or moon phases.",
        listOf("Convert time zones", "Compare calendars", "Calculate daylight and lunar phases"),
        "Prefer city names to precise locations. The weather tool forwards rounded coordinates to MET Norway."
    ),
    publicMcp(
        "meteostat", "Meteostat", "Meteostat", McpCategory.DATABASE, "weather",
        "https://api.meteostat.net/mcp", "https://meteostat.net/docs/mcp",
        "Explore historical weather observations and compare long-term climate averages.",
        listOf("Find weather stations", "Get historical temperatures and rainfall", "Compare climate normals"),
        "Rate limits apply. Credit Meteostat and its data providers when publishing results."
    ),
    publicMcp(
        "eddy3d-climate", "Eddy3D Climate", "Eddy3D", McpCategory.DATABASE, "climate",
        "https://climate.eddy3d.com/mcp", "https://dev.docs.eddy3d.com/mcp/",
        "Find climate zones, design temperatures and weather files for architectural simulation.",
        listOf("Find stations by city", "Inspect climate charts", "Find weather file links"),
        "City searches work without sharing your device coordinates. Check the source for each file."
    ),
    publicMcp(
        "scope-shows", "What the Scope Shows", "What the Scope Shows", McpCategory.PRODUCTIVITY, "travel",
        "https://whatthescopeshows.com/mcp", "https://whatthescopeshows.com/tools/mcp-server/",
        "Plan a night of stargazing and compare views through different telescope eyepieces.",
        listOf("Find astronomy targets", "Compare magnification", "Plan moon viewing"),
        "Viewing estimates vary with local conditions and equipment."
    ),
    publicMcp(
        "life-of-research", "Life of Research", "Life of Research", McpCategory.DATABASE, "book",
        "https://lifeofresearch.com/mcp", "https://lifeofresearch.com/developers",
        "Find papers in this repository and retrieve publication details and formatted citations.",
        listOf("Search research records", "Find recent publications", "Format citations"),
        "Link to the original record or DOI. Each attached file can have its own licence."
    ),
    publicMcp(
        "i6eal", "i6eal AI Data", "Syka Ventures", McpCategory.DATABASE, "data",
        "https://i6eal.de/mcp", "https://interoperable-europe.ec.europa.eu/collection/ai-tools/news/i6eal-open-ai-data-catalogue-mcp-server",
        "Explore German and EU public-sector AI procurement, budgets and digital policy data.",
        listOf("Search public datasets", "Inspect methods and sources", "Compare dataset changes"),
        "This independent catalogue links to public records. Check the original publication and coverage dates."
    ),
    publicMcp(
        "federal-digest", "US Federal Digest", "FAPD", McpCategory.DATABASE, "news",
        "https://fapd.info/mcp", "https://www.fapd.info/agents.html",
        "Browse daily US federal publications, bills, votes and agency announcements.",
        listOf("Read daily digests", "Find agency listings", "Check source coverage"),
        "Credit FAPD under CC BY 4.0 when reusing summaries. Today’s list is provisional."
    ),
    publicMcp(
        "agi-picks", "AGIPicks", "AGIPicks", McpCategory.DATABASE, "search",
        "https://agipicks.com/mcp", "https://agipicks.com/mcp/",
        "Find AI tools, compare free plans and see when listed prices were checked.",
        listOf("Find AI software", "Compare pricing history", "Check alternatives and availability"),
        "The catalogue is free. Listed products can cost money. Confirm prices with the vendor."
    ),
    publicMcp(
        "openai-docs", "OpenAI Docs", "OpenAI", McpCategory.DEVELOPMENT, "code",
        "https://developers.openai.com/mcp", "https://developers.openai.com/learn/docs-mcp",
        "Search OpenAI developer guides, API references and endpoint specifications.",
        listOf("Search developer docs", "Read reference pages", "Look up OpenAPI specifications"),
        "Use public API names and examples. Keep credentials and private code out of queries."
    ),
    publicMcp(
        "aws-knowledge", "AWS Knowledge", "Amazon Web Services", McpCategory.DEVELOPMENT, "code",
        "https://knowledge-mcp.global.api.aws", "https://awslabs.github.io/mcp/servers/aws-knowledge-mcp-server",
        "Read AWS documentation and check which cloud services are available in a region.",
        listOf("Search AWS documentation", "Find supported regions", "Check service availability"),
        "Public documentation only. No AWS account access is needed. Keep cloud credentials private."
    )
)
