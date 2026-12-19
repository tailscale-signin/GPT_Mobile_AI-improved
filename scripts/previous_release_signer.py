"""Read the single verified signing fingerprint of the previous release APK."""
import os
from pathlib import Path
import sys

from release_evidence import observed_apk_signer
from release_identity import release_build_tools_version


if __name__ == '__main__':
    version = release_build_tools_version(Path('app/build.gradle.kts').read_text())
    tool = Path(os.environ['ANDROID_HOME']) / 'build-tools' / version / 'apksigner'
    print(observed_apk_signer(tool, sys.argv[1]))
