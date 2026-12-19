"""Run a local qualification child with kernel-enforced network denial.

The filter is inherited by descendants. Close inherited descriptors first so a
preopened network connection cannot survive the restriction. Failure to install
any required restriction aborts before executing the requested command.
"""
import ctypes
import errno
import os
import resource
import sys

if len(sys.argv) < 2:
    raise SystemExit("A local command is required")

library = ctypes.CDLL("libseccomp.so.2", use_errno=True)
library.seccomp_init.argtypes = [ctypes.c_uint32]
library.seccomp_init.restype = ctypes.c_void_p
library.seccomp_syscall_resolve_name.argtypes = [ctypes.c_char_p]
library.seccomp_syscall_resolve_name.restype = ctypes.c_int
library.seccomp_rule_add.argtypes = [ctypes.c_void_p, ctypes.c_uint32, ctypes.c_int, ctypes.c_uint]
library.seccomp_rule_add.restype = ctypes.c_int
library.seccomp_load.argtypes = [ctypes.c_void_p]
library.seccomp_load.restype = ctypes.c_int
library.seccomp_release.argtypes = [ctypes.c_void_p]

context = library.seccomp_init(0x7FFF0000)
if not context:
    raise SystemExit("Network-denial filter initialization failed")
try:
    denied = ("socket", "socketpair", "connect", "accept", "accept4", "bind", "listen",
              "sendto", "sendmsg", "sendmmsg", "recvfrom", "recvmsg", "recvmmsg",
              "io_uring_setup", "io_uring_register", "io_uring_enter")
    for name in denied:
        number = library.seccomp_syscall_resolve_name(name.encode())
        if number < 0 or library.seccomp_rule_add(context, 0x00050000 | errno.EPERM, number, 0):
            raise SystemExit("Network-denial filter rule installation failed")
    if library.seccomp_load(context):
        raise SystemExit("Network-denial filter could not be enforced")
finally:
    library.seccomp_release(context)

limit = resource.getrlimit(resource.RLIMIT_NOFILE)[0]
os.closerange(3, 1048576 if limit == resource.RLIM_INFINITY else limit)
os.execvp(sys.argv[1], sys.argv[1:])
