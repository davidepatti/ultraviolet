"""Common run inputs and reproducible simulator source archives."""
import hashlib
import io
import json
import subprocess
import zipfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), allow_nan=False).encode()


def sha(value):
    return hashlib.sha256(value).hexdigest()


def read(path):
    return json.loads(Path(path).read_text())


def create_json(path, value):
    with Path(path).open("xb") as stream:
        stream.write(canonical(value) + b"\n")


def source_snapshot(repo=REPO):
    paths = sorted((set(repo.glob("src/**/*.java")) | set(repo.glob("tools/experiments/java/**/*.java"))) | {repo / "src/aliases.txt", repo / "uv_configs/template.properties",
                      repo / "uv_configs/four-roles.properties", repo / "uv_configs/structural.properties"}
                   | set(repo.glob("tools/experiments/recipes/*.json")) | set(repo.glob("tools/experiments/*.py")))
    require(all(p.is_file() and not p.is_symlink() for p in paths), "Source symlinks/missing files are unsupported")
    sources = {p.relative_to(repo).as_posix(): p.read_bytes() for p in paths}
    manifest = {name: sha(value) for name, value in sources.items()}
    commit = subprocess.check_output(["git", "-C", str(repo), "rev-parse", "HEAD"], text=True).strip()
    dirty = bool(subprocess.check_output(["git", "-C", str(repo), "status", "--porcelain", "--untracked-files=all"], text=True).strip())
    archive = io.BytesIO()
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as stream:
        for name, value in sources.items():
            entry = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            entry.compress_type = zipfile.ZIP_DEFLATED
            stream.writestr(entry, value)
    return sources, archive.getvalue(), {"schema": "uv-source-archive-v2", "base_commit": commit,
                                        "dirty": dirty, "files_sha256": manifest,
                                        "source_tree_sha256": sha(canonical(manifest))}
