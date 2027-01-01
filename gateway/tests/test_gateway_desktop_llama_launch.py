"""Exercise the desktop command boundary without starting models on CI hosts."""
from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop import entry
from v14.llama_launch import server_arguments


HELP = b"""--host HOST
--port PORT
-m,    --model FNAME
--models-dir PATH
--models-preset PATH
--models-max N
--models-autoload, --no-models-autoload
--sleep-idle-seconds SECONDS
-rea,  --reasoning [on|off|auto]
--reasoning-effort LEVEL
--reasoning-budget N
--reasoning-budget-message MESSAGE
--reasoning-preserve, --no-reasoning-preserve
--kv-unified-per-slot N
-ngl,  --gpu-layers, --n-gpu-layers N   number of layers to offload,
                                        'auto' or 'all'
-fit,  --fit [on|off]
-fitt, --fit-target MiB0,MiB1,...
-np,   --parallel N
"""


class LlamaLaunchTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory(prefix='Gateway test ')
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.backend = 'http://127.0.0.1:8181'
        (self.root / 'settings.json').write_text(json.dumps(dict(backend=self.backend)), encoding='utf-8')
        self.profile = self.root / 'data/llama-server.json'
        self.profile.parent.mkdir()
        executable = self.root / ('llama-server.exe' if os.name == 'nt' else 'llama-server')
        model = self.root / 'test model.gguf'
        executable.touch()
        model.touch()
        self.settings = dict(executable=str(executable), model=str(model))

    def command(self, command, *responses):
        self.profile.write_text(json.dumps(self.settings), encoding='utf-8-sig')
        with patch.object(sys, 'argv', ['Gateway.exe', command, '--root', str(self.root)]), \
                patch.object(subprocess, 'run', side_effect=responses) as run, \
                redirect_stdout(io.StringIO()) as output:
            status = entry.main()
        return status, output.getvalue(), run.call_args_list

    def test_server_probes_first_then_runs_all_controls_as_argv_and_returns_child_exit_status(self):
        message = 'Finish "now" & answer | directly'
        self.settings.update(reasoning='on', reasoning_effort='high', reasoning_budget=512,
                             reasoning_budget_message=message, reasoning_preserve=False, kv_unified_per_slot=4096,
                             gpu_layers='auto', fit_target=[1024, 512], parallel=2)
        with patch.dict(os.environ, {'GATEWAY_MANAGEMENT_TOKEN': 'private', 'LLAMA_ARG_HOST': '0.0.0.0'}):
            status, _, calls = self.command('llama-server', subprocess.CompletedProcess([], 0, HELP),
                                            subprocess.CompletedProcess([], 7))
        self.assertEqual(7, status)
        probe, run = calls
        self.assertEqual([self.settings['executable'], '--help'], probe.args[0])
        self.assertEqual(15, probe.kwargs['timeout'])
        for call in calls:
            self.assertFalse(call.kwargs['shell'])
            self.assertNotIn('LLAMA_ARG_HOST', call.kwargs['env'])
            self.assertNotIn('GATEWAY_MANAGEMENT_TOKEN', call.kwargs['env'])
        self.assertEqual([self.settings['executable'], '--host', '127.0.0.1', '--port', '8181', '--model',
                          self.settings['model'], '--reasoning', 'on', '--reasoning-effort', 'high',
                          '--no-reasoning-preserve', '--reasoning-budget', '512', '--kv-unified-per-slot',
                          '4096', '--parallel', '2', '--sleep-idle-seconds', '300', '--reasoning-budget-message', message, '--gpu-layers',
                          'auto', '--fit', 'on', '--fit-target', '1024,512'], run.args[0])

    def test_check_does_not_start_server_or_disclose_command(self):
        self.settings.update(reasoning='auto', reasoning_budget_message='Private text', reasoning_preserve=True)
        status, output, calls = self.command('llama-check', subprocess.CompletedProcess([], 0, HELP))
        self.assertEqual(0, status)
        self.assertEqual(1, len(calls))
        self.assertEqual('--help', calls[0].args[0][-1])
        self.assertNotIn('Private text', output)
        self.assertNotIn(str(self.root), output)

    def test_router_preserves_single_argument_paths_and_does_not_invent_defaults(self):
        del self.settings['model']
        preset = self.root / 'models optimized.ini'
        preset.touch()
        self.settings.update(models_dir=str(self.root), models_preset=str(preset), models_max=1,
                             models_autoload=True, sleep_idle_seconds=300, parallel=-1,
                             kv_unified_per_slot=8192, reasoning='off', reasoning_budget=0)
        _, _, calls = self.command('llama-server', subprocess.CompletedProcess([], 0, HELP),
                                    subprocess.CompletedProcess([], 0))
        self.assertEqual(['--models-dir', str(self.root), '--models-preset', str(preset), '--reasoning', 'off',
                          '--models-autoload', '--reasoning-budget', '0', '--kv-unified-per-slot', '8192',
                          '--parallel', '-1', '--models-max', '1', '--sleep-idle-seconds', '300'], calls[1].args[0][5:])

    def test_missing_cli_options_and_legacy_numeric_only_gpu_layers_prevent_start(self):
        self.settings.update(reasoning='auto', reasoning_preserve=False, gpu_layers='auto')
        for absent, replacement in [(b'--reasoning ', b'--reasoning-format '),
                                    (b'--no-reasoning-preserve', b'--no-preserve'),
                                    (b"'auto' or 'all'", b'number of layers')]:
            with self.subTest(absent=absent), self.assertRaisesRegex(ValueError, 'does not advertise'):
                self.command('llama-server', subprocess.CompletedProcess([], 0, HELP.replace(absent, replacement)))
        with self.assertRaisesRegex(ValueError, '--help'):
            self.command('llama-server', subprocess.CompletedProcess([], 1, b'failed'))

    def test_invalid_or_ambiguous_values_are_rejected_before_probe(self):
        for invalid in (dict(parallel=0), dict(parallel=True), dict(parallel=-2), dict(parallel=65),
                        dict(kv_unified_per_slot=True), dict(kv_unified_per_slot=0),
                        dict(kv_unified_per_slot=2**30, parallel=2),
                        dict(kv_unified_per_slot=8192, parallel=2, ctx_size=8192), dict(reasoning=True),
                        dict(reasoning_effort='extreme'), dict(reasoning_budget=-2), dict(reasoning_budget=2.5),
                        dict(reasoning_preserve='false'), dict(reasoning_budget_message='line\nbreak'),
                        dict(reasoning_budget_message='--host'), dict(reasoning_budget_message='a' * 513),
                        dict(gpu_layers=-1), dict(fit_target=[1024, -1]), dict(fit_target=False),
                        dict(fit_target=[]), dict(args=['--host', '0.0.0.0']), dict(models_dir=str(self.root)),
                        dict(models_max=1), dict(model='relative.gguf'), dict(executable=sys.executable)):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                server_arguments(dict(self.settings, **invalid), self.backend)
        with self.assertRaisesRegex(ValueError, 'loopback'):
            server_arguments(self.settings, 'https://example.com:8080')

    def test_duplicate_profile_fields_and_regular_startup_cannot_launch_a_model(self):
        self.profile.write_text('{"parallel":1,"parallel":64}', encoding='utf-8')
        with patch.object(subprocess, 'run') as run, patch.object(entry, 'supervise', return_value=0):
            with patch.object(sys, 'argv', ['Gateway.exe', 'llama-server', '--root', str(self.root)]), \
                    self.assertRaisesRegex(ValueError, 'Duplicate'):
                entry.main()
            with patch.object(sys, 'argv', ['Gateway.exe', 'supervise', '--root', str(self.root)]):
                self.assertEqual(0, entry.main())
            run.assert_not_called()


if __name__ == '__main__':
    unittest.main()
