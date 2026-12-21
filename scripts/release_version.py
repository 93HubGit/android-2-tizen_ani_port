"""Validate release identity before any GitHub, signing or update publication operation."""
from __future__ import annotations

import re
import sys


TAG = re.compile(r"v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?")


def validate_release_tag(value: str) -> str:
    if not isinstance(value, str) or not 1 <= len(value) <= 128:
        raise ValueError("Invalid release tag")
    match = TAG.fullmatch(value)
    if match is None:
        raise ValueError("Invalid release tag")
    prerelease = match.group(4)
    if prerelease and any(part.isdigit() and len(part) > 1 and part.startswith("0") for part in prerelease.split(".")):
        raise ValueError("Invalid release tag")
    return value


if __name__ == "__main__":
    try:
        if len(sys.argv) != 2:
            raise ValueError("Expected one release tag")
        validate_release_tag(sys.argv[1])
    except ValueError as error:
        raise SystemExit(str(error)) from None
