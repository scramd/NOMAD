"""Check the two Nucleus feeds against the packages from this build (requires PyYAML)."""

import base64
import hashlib
import sys
from pathlib import Path

import yaml


def verify(root: Path, version: str, channel: str) -> None:
    numeric = version.split("-")[0]
    windows = f"nomad-{numeric}-win-x64"
    linux = f"nuclear-option-nomad-{version}-linux"
    packages = {
        "Windows": {f"{windows}.msi", f"{windows}-portable.exe", f"{windows}.zip"},
        "Linux": {
            f"{linux}-amd64.deb",
            f"nuclear-option-nomad-{numeric}-linux-x86_64.rpm",
            f"{linux}-x86_64.AppImage",
            f"{linux}-x86_64.flatpak",
            f"{linux}-x64.zip",
        },
    }
    for platform, expected in packages.items():
        suffix = "-linux" if platform == "Linux" else ""
        feed = root / "update-yml" / f"{channel}{suffix}.yml"
        data = yaml.safe_load(feed.read_text(encoding="utf-8"))
        folder = root / f"release-assets-{platform}-amd64"
        files = [p for p in folder.rglob("*") if p.is_file()]
        if sorted(p.name for p in files) != sorted(expected):
            raise ValueError(f"{platform}: expected {sorted(expected)}, found {files}")
        if data["version"] != version or sorted(f["url"] for f in data["files"]) != sorted(expected):
            raise ValueError(f"{feed}: wrong version or package list")
        entries = {item["url"]: item for item in data["files"]}
        if data["sha512"] != entries[data["path"]]["sha512"]:
            raise ValueError(f"{feed}: default download checksum mismatch")
        for file in files:
            entry = entries[file.name]
            size = file.stat().st_size
            with file.open("rb") as stream:
                digest = hashlib.file_digest(stream, "sha512").digest()
            if not size or size != entry["size"] or base64.b64encode(digest).decode() != entry["sha512"]:
                raise ValueError(f"{file}: invalid size or checksum in {feed}")
            print(f"{file.name}: {size} bytes, SHA-512 verified")


if __name__ == "__main__":
    verify(Path(sys.argv[1]), sys.argv[2], sys.argv[3])
