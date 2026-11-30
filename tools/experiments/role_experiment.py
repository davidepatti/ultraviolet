#!/usr/bin/env python3
"""Create one named-role opening or run a seeded payment sequence from that opening."""
import argparse
import shutil
import subprocess
import tempfile
from pathlib import Path

from capture_files import create_json, read, require, sha, source_snapshot


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    boot = commands.add_parser("open", help="Bootstrap a fresh opening from one properties scenario")
    boot.add_argument("scenario", type=Path)
    replay = commands.add_parser("replay", help="Restore an opening and generate a private schedule")
    replay.add_argument("opening", type=Path)
    replay.add_argument("--seed", type=int, required=True)
    replay.add_argument("--checkpoint", action="append", required=True, metavar="NAME=BLOCKS",
                        help="Length of this segment in blocks; repeat in time order")
    for cmd in (boot, replay):
        cmd.add_argument("output", type=Path, help="New directory for this run")
        cmd.add_argument("--timeout", type=int, default=600, help="Maximum seconds per simulator process")
    args = parser.parse_args()
    require(args.timeout > 0, "Timeout must be positive")
    opening = args.command == "open"
    out = args.output.absolute()
    require(out == out.resolve() and not out.is_symlink(), "Output directory redirects through a symlink")
    sources, archive, manifest = source_snapshot()
    if opening:
        config = args.scenario.resolve(strict=True)
        topology = out.name
        mode = "bootstrap"
    else:
        common = args.opening.resolve(strict=True)
        config = common / "opening.properties"
        require(config.is_file(), "Named-role opening.properties missing")
        parent = read(common / "complete.json")
        topology = parent["topology_id"]
        require(manifest["source_tree_sha256"] == parent["provenance"]["source_tree_sha256"],
                "Use the same simulator source as the opening")
        require(args.seed > 0, "Schedule seed must be positive")
        mode = "branch"
    request = dict(schema=f"traffic-roles-{mode}-request-v1", role="development-capture-only",
                   topology_id=topology, drain_timeout_ms=args.timeout * 1000)
    out.mkdir(parents=True, exist_ok=False)
    runtime = out / "runtime"
    (runtime / "src").mkdir(parents=True)
    (runtime / "src/aliases.txt").write_bytes(sources["src/aliases.txt"])
    if opening:
        (runtime / "capture.properties").write_text(f"@include={config}\nlogfile=simulator.log\n")
        (out / "source.zip").write_bytes(archive)
    else:
        shutil.copyfile(config, runtime / "capture.properties")
    create_json(out / "source-manifest.json", manifest)
    with tempfile.TemporaryDirectory(prefix="uv-roles-") as temporary:
        build = Path(temporary)
        java_files = []
        for name, content in sources.items():
            if name.endswith(".java"):
                path = build / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(content)
                java_files.append(str(path))
        classes = build / "classes"
        classes.mkdir()
        subprocess.run(["javac", "--release", "24", "-d", str(classes), *java_files], check=True, timeout=args.timeout)
        java = ["java", "-cp", str(classes)]
        if not opening:
            schedule = out / "schedule.json"
            subprocess.run([*java, "RoleSchedule", str(common), str(schedule), str(args.seed), *args.checkpoint],
                           cwd=runtime, check=True, timeout=args.timeout)
            request.update(allocation="o", branch_id=out.name, common_path=str(common), schedule_path=str(schedule),
                           schedule_sha256=sha(schedule.read_bytes()))
        create_json(out / "request.json", request)
        subprocess.run([*java, "RoleTrafficRunner", mode, str(out)], cwd=runtime, check=True, timeout=args.timeout)
    if opening:
        require((out / "opening.properties").is_file(), "Expected a configuration with named roles")
    print(out / "complete.json")


if __name__ == "__main__":
    main()
