import unittest

from v14.engineering_defaults import review_requirement_index


class ReviewRequirementIndexTest(unittest.TestCase):
    def test_retains_every_requirement_identity_and_phase(self):
        requirements = [
            {"id": "A", "type": "SOURCE_CHANGE", "phase": "PRE_MERGE", "checks": ["unit"]},
            {"id": "B", "type": "ARTIFACT", "phase": "POST_MERGE", "checks": ["release"]},
            {"id": "C", "checks": ["legacy"]},
        ]
        self.assertEqual(review_requirement_index(requirements), [
            {"id": "A", "type": "SOURCE_CHANGE", "phase": "PRE_MERGE"},
            {"id": "B", "type": "ARTIFACT", "phase": "POST_MERGE"},
            {"id": "C", "type": "LEGACY", "phase": "PRE_MERGE"},
        ])
        self.assertIn("checks", requirements[0])

    def test_index_is_bounded(self):
        self.assertEqual(len(review_requirement_index([{"id": str(i)} for i in range(300)])), 256)
