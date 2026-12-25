"""Offline contract tests; these do not invoke LiteRT or require model assets."""
import json
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "validation"))
import probe_sopro_host_graphs as probe


class SoproHostGraphControls(unittest.TestCase):
    def test_all_pinned_graphs_are_covered(self):
        manifest = json.loads(probe.assets.MANIFEST.read_text(encoding="utf-8"))
        graph_paths = {row["file"] for row in manifest["files"] if row["file"].endswith(".tflite")}
        cases = probe.expected_cases()
        self.assertEqual(12, len(graph_paths))
        self.assertEqual(13, len(cases))
        self.assertEqual(len(cases), len(set(cases)))
        self.assertEqual(graph_paths, {path for path, _ in cases})

    def test_descriptor_uses_semantic_names_not_buffer_position(self):
        rows = [
            {"name": "args_1", "buffer_index": 0, "buffer_bytes": 8, "dtype": "float32"},
            {"name": "args_0", "buffer_index": 1, "buffer_bytes": 16, "dtype": "float32"},
        ]
        self.assertEqual({"args_1": 2, "args_0": 4}, probe.descriptor_slots(rows, "args_", (4, 2)))
        for field, bad in (("name", "args_0"), ("buffer_index", 1), ("buffer_bytes", 16), ("dtype", "int32")):
            with self.subTest(field=field), self.assertRaises(ValueError):
                probe.descriptor_slots([dict(rows[0], **{field: bad}), rows[1]], "args_", (4, 2))

    def test_acoustic_condition_uses_the_pinned_semantic_embedding_width(self):
        self.assertEqual((512 * 4375, 512, 2048 * 512), probe.acoustic_condition_input_sizes(512, 2048))
        self.assertEqual((1024 * 4375, 1024, 4096 * 1024), probe.acoustic_condition_input_sizes(1024, 4096))

    def test_missing_output_cannot_count_as_a_signature_pass(self):
        with self.assertRaises(ValueError):
            probe.descriptor_slots([], "output_", (1,))


if __name__ == "__main__":
    unittest.main()
