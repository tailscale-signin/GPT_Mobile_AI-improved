from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.activity import cpu_temperature_snapshot
from v14.inference_device_memory import nvidia_memory


class ThermalObserverTests(unittest.TestCase):
    def test_only_cpu_zones_and_valid_temperatures(self):
        with tempfile.TemporaryDirectory() as root:
            for index, (kind, value) in enumerate([
                    ('x86_pkg_temp', '61000'), ('cpu-thermal', '72000'),
                    ('acpitz', '99000'), ('cpu_thermal', '999999'), ('cpu_thermal', 'bad')]):
                zone = Path(root) / f'thermal_zone{index}'
                zone.mkdir()
                (zone / 'type').write_text(kind)
                (zone / 'temp').write_text(value)
            self.assertEqual({'source': 'LINUX_CPU_THERMAL', 'celsius': 72.0}, cpu_temperature_snapshot(root))
            self.assertIsNone(cpu_temperature_snapshot(Path(root) / 'missing'))

    def test_gpu_temperature_is_optional_and_validated(self):
        device = 'GPU-12345678-1234-1234-1234-123456789abc'
        for temperature, expected in [('67', 67), ('N/A', None), ('999', None)]:
            raw = f'{device}, 100, 50, 42, {temperature}'.encode()
            with patch('v14.inference_device_memory.shutil.which', return_value='/opt/nvidia-smi'), \
                    patch('desktop.repository_validation.run', return_value=raw) as command:
                result = nvidia_memory(device, include_utilization=True, include_temperature=True)
                self.assertEqual(expected, result.get('temperature_celsius'))
                self.assertIn('temperature.gpu', command.call_args.args[0][2])
