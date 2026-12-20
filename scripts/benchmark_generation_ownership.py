"""Check that retained provider generation identities have a single execution owner."""


def generation_ownership_consistent(rounds):
    """Treat generation and serving-response IDs as aliases, not separate namespaces.

    Repeated frames for one physical-attempt/invocation pair are legitimate.
    A generation shared by distinct pairs is contradictory even if each pair
    separately has a positive route observation and a different request ID.
    Each physical attempt must also belong to only one invocation; multiple
    physical attempts for the same invocation remain legal (e.g. retries).
    The caller validates receipt shapes, hashes and positive route coverage.
    """
    owners = {}
    physical_owners = {}
    for row in rounds:
        for receipt in row.get("providerTimingObservations") or []:
            route = receipt.get("servingRoute")
            response = route.get("responseIdHash") if isinstance(route, dict) else None
            owner = (receipt.get("physicalAttemptIdHash"), receipt.get("invocationIdHash"))
            if all(isinstance(value, str) for value in owner):
                if physical_owners.setdefault(owner[0], owner[1]) != owner[1]:
                    return False
            for identity in (receipt.get("generationIdHash"), response):
                if identity is None:
                    continue
                if not isinstance(identity, str) or not all(isinstance(value, str) for value in owner):
                    return False
                if owners.setdefault(identity, owner) != owner:
                    return False
    return True
