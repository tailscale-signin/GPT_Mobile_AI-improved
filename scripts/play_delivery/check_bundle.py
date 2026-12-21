"""Check the Play bundle contains the on-demand image native payload only once."""
import argparse
from zipfile import ZipFile


def check(path):
    with ZipFile(path) as bundle:
        names = bundle.namelist()
        if len(names) != len(set(names)):
            raise ValueError("Duplicate bundle entries")
        if "images/manifest/AndroidManifest.xml" not in names:
            raise ValueError("Missing images feature manifest")
        libraries = [name for name in names if name.endswith("/libgptmobile_diffusion.so")]
        if not libraries or any(not name.startswith("images/lib/") for name in libraries):
            raise ValueError("Image native library must exist only in the images module")
        if not any("/arm64-v8a/" in name for name in libraries):
            raise ValueError("Missing arm64 image library")
        return len(libraries)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle")
    print("Verified image libraries:", check(parser.parse_args().bundle))
