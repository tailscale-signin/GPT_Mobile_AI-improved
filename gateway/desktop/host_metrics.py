"""Measurements collected by the desktop observer. Missing collectors yield absent values."""
from collections import deque
import ctypes
import math
import os
import shutil
import subprocess
import time


def gpu_rows(output):
    """One missing sensor must not hide the remaining measured values."""
    for line in output.splitlines()[:16]:
        columns = line.rsplit(',', 5)
        if len(columns) != 6:
            continue
        result = {'name': columns[0].strip()[:128]}
        for raw, (key, maximum) in zip(columns[1:], (
                ('gpuPercent', 100), ('vramMiB', 1_000_000), ('vramTotalMiB', 1_000_000),
                ('temperatureC', 150), ('powerW', 10_000))):
            try:
                value = float(raw)
                if math.isfinite(value) and 0 <= value <= maximum:
                    result[key] = value
            except ValueError:
                pass
        if len(result) > 1:
            yield result


class HostMetrics:
    def __init__(self):
        self.history = deque(maxlen=240)
        self.previous = None
        self.last_sample = None
        self.gpu = shutil.which('nvidia-smi') if os.name == 'nt' else None

    def observe(self, snapshot):
        now = time.time()
        interval = 5 if snapshot.get('service', {}).get('activeWorkers') else 15
        if self.last_sample is None or now - self.last_sample >= interval:
            self.last_sample = now
            point = {'at': now, 'workers': snapshot.get('service', {}).get('activeWorkers'),
                     'queued': snapshot.get('service', {}).get('queuedWorkers'), 'requests': snapshot.get('requests'),
                     'openJobs': snapshot.get('openJobs'), 'errors': snapshot.get('errors'),
                     'tokensPerSecond': snapshot.get('usage', {}).get('tokensPerSecond')}
            if os.name == 'nt':
                self.windows(point)
            self.history.append(point)
        return list(self.history)

    def windows(self, point):
        from ctypes import wintypes
        stamps = [wintypes.FILETIME() for _ in range(3)]
        if ctypes.windll.kernel32.GetSystemTimes(*(ctypes.byref(t) for t in stamps)):
            idle, kernel, user = [(t.dwHighDateTime << 32) | t.dwLowDateTime for t in stamps]
            if self.previous:
                total = kernel + user - self.previous[1]
                if total > 0:
                    point['cpuPercent'] = round(100 * (1 - (idle - self.previous[0]) / total), 1)
            self.previous = idle, kernel + user
        class Memory(ctypes.Structure):
            _fields_ = [('length', wintypes.DWORD), ('load', wintypes.DWORD)] + [
                (name, ctypes.c_ulonglong) for name in ('total', 'available', 'page', 'freePage', 'virtual', 'freeVirtual', 'extended')]
        memory = Memory()
        memory.length = ctypes.sizeof(memory)
        if ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(memory)):
            point['memoryGiB'] = round((memory.total - memory.available) / 2**30, 2)
        if self.gpu:
            try:
                env = {'PATH': os.defpath, 'LANG': 'C', 'LC_ALL': 'C', 'SystemRoot': os.environ.get('SystemRoot', r'C:\Windows')}
                output = subprocess.run([self.gpu, '--query-gpu=name,utilization.gpu,memory.used,memory.total,temperature.gpu,power.draw',
                    '--format=csv,noheader,nounits'], env=env,
                    stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=2, check=True,
                    creationflags=subprocess.CREATE_NO_WINDOW, text=True)
                point['adapters'] = list(gpu_rows(output.stdout))
            except (OSError, ValueError, subprocess.SubprocessError):
                pass
