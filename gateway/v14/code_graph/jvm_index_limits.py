"""Transfer and decoded limits for versioned JVM call-index artifacts."""
ARCHIVE_LIMIT = 32 * 1024 * 1024
JSON_LIMIT = 128 * 1024 * 1024
# Combined tracked and generated files. Each generator still has its own
# 16,000 output cap, independent of this aggregate and the byte budgets.
MAX_SOURCE_FILES = 24_000
