import copy
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from benchmark_generation_ownership import generation_ownership_consistent, generation_route_coverage_consistent


class BenchmarkGenerationOwnershipTest(unittest.TestCase):
    @staticmethod
    def receipt(owner, generation=None, response=None):
        return dict(physicalAttemptIdHash=owner[0], invocationIdHash=owner[1],
                    generationIdHash=generation,
                    servingRoute=None if response is None else dict(responseIdHash=response))

    def test_generation_alias_has_one_owner_across_rounds(self):
        for owner in (("p1", "i1"), ("p1", "i2"), ("p2", "i1"), ("p2", "i2")):
            for first_alias in ("generation", "response", "both"):
                for second_alias in ("generation", "response", "both"):
                    for separate in (False, True):
                        def frame(pair, alias):
                            return self.receipt(pair, "g" if alias != "response" else None,
                                                "g" if alias != "generation" else None)
                        first = frame(("p1", "i1"), first_alias)
                        second = frame(owner, second_alias)
                        rounds = [dict(providerTimingObservations=[first, second])]
                        if separate:
                            rounds = [dict(providerTimingObservations=[first]),
                                      dict(providerTimingObservations=[second])]
                        with self.subTest(owner=owner, first=first_alias, second=second_alias, separate=separate):
                            original = copy.deepcopy(rounds)
                            self.assertEqual(owner == ("p1", "i1"), generation_ownership_consistent(rounds))
                            self.assertEqual(original, rounds)

    def test_distinct_generations_and_unidentified_frames_are_not_collisions(self):
        first = self.receipt(("p1", "i1"), "g1", "g1")
        second = self.receipt(("p2", "i2"), "g2", "g2")
        header = self.receipt(("p2", "i2"))
        self.assertTrue(generation_ownership_consistent([
            dict(providerTimingObservations=[first, first, header]),
            dict(providerTimingObservations=[second]),
        ]))
        self.assertTrue(generation_ownership_consistent([{}]))
        self.assertFalse(generation_ownership_consistent([
            dict(providerTimingObservations=[self.receipt((None, "i1"), "g")])]))
        self.assertFalse(generation_ownership_consistent([
            dict(providerTimingObservations=[self.receipt(("p1", "i1"), [])])]))

    def test_physical_attempt_has_one_invocation_owner_across_rounds(self):
        for physical in ("p1", "p2"):
            for invocation in ("i1", "i2"):
                for separate in (False, True):
                    for identified in (False, True):
                        first = self.receipt(("p1", "i1"), "g1", "g1")
                        second = self.receipt((physical, invocation), "g2" if identified else None)
                        rounds = [dict(providerTimingObservations=[first, first, second])]
                        if separate:
                            rounds = [dict(providerTimingObservations=[first, first]),
                                      dict(providerTimingObservations=[second])]
                        with self.subTest(physical=physical, invocation=invocation, separate=separate, identified=identified):
                            self.assertEqual(physical != "p1" or invocation == "i1",
                                             generation_ownership_consistent(rounds))

    def test_generation_coverage_is_independent_of_shared_request_id(self):
        first = self.receipt(("p1", "i1"), "g1", "g1")
        first.update(requestIdHash="r", httpStatus=200)
        first["servingRoute"]["status"] = "OBSERVED"
        for generation in (None, "g1", "g2"):
            for response in (None, "g1", "g2"):
                for status in ("UNKNOWN", "OBSERVED"):
                    for http in (None, 200, 429):
                        pending = self.receipt(("p1", "i1"), generation, response)
                        pending.update(requestIdHash="r", httpStatus=http)
                        if pending["servingRoute"] is not None:
                            pending["servingRoute"]["status"] = status
                        expected = {g for g in (generation, response) if g is not None}
                        covered = {"g1"}
                        if status == "OBSERVED" and http == 200 and response is not None:
                            covered.add(response)
                        with self.subTest(generation=generation, response=response, status=status, http=http):
                            self.assertEqual(expected <= covered,
                                             generation_route_coverage_consistent([first, pending]))


if __name__ == "__main__":
    unittest.main()
