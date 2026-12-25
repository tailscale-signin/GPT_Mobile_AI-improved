"""Source-path roles shared by lexical and compiler indexes without I/O imports."""
import re


def is_test(path):
    return bool(re.search(r'(^|/)(tests?|androidTest|testHost)/|(^|/)(test_|Test)|(?:Test|Tests|Spec)\.|\.(?:test|spec)\.|_test\.(?:c|cc|cpp|cxx)$', path))
