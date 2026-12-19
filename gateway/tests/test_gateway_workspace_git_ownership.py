"""The original native process ownership cases under the ordinary per-module deadline."""
from test_gateway_workspace_git import workspace_git_tests


def load_tests(_loader, _tests, _pattern):
    return workspace_git_tests('ownership')
