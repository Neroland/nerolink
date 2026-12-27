#!/usr/bin/env python3
"""Start this mod's dev client or server, building the Neroland mods it needs first.

    python tools/launch.py neoforge 26.4.1              # run the client
    python tools/launch.py fabric 26.4.1 --server       # run the server
    python tools/launch.py forge 26.4.1 --debug         # client suspended on :5005 for a debugger
    python tools/launch.py neoforge 26.4.1 --dry-run    # only say what would be built and run

Gradle builds this mod by itself, but the Neroland mods it pins in gradle.properties (`nerolandcore_version`,
`nerospace_version`, ...) and the neroland-gradle build plugins must already be in the local Maven repository (~/.m2).
This script puts them there, each at exactly the version this mod pins:

1. A checkout next to this one at the pinned version is published whenever its sources changed since the last time,
   uncommitted changes included.
2. Otherwise the copy already in ~/.m2 is used.
3. Otherwise the jar of that release is downloaded from GitHub.
4. Otherwise the release tag is cloned to a temporary folder (from the checkout next to this one if it has the tag,
   else from GitHub) and published from there.

Only the loader and Minecraft version being launched are built. Your checkouts are only read, never switched or
changed. The file is the same in every Neroland mod: change it in all of them together.
"""

from __future__ import annotations

import argparse
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SIBLINGS = ROOT.parent
LOADERS = ("neoforge", "forge", "fabric")
# A Minecraft version has a NeoForge or Forge cell only when gradle.properties pins that loader for it.
LOADER_PINS = {"neoforge": "neo_version", "forge": "forge_version"}
M2 = Path.home() / ".m2" / "repository" / "za" / "co" / "neroland"
GITHUB = "https://github.com/Neroland"
PLUGIN = "neroland-gradle"
# Folders and files that never end up in a jar, so a change there needs no rebuild.
NOT_SOURCE = [f":(exclude){p}" for p in (".github", ".vscode", "art", "docs", "tools", "wiki", "*.md", "*.code-workspace")]

Cell = tuple[str, str]  # (loader, Minecraft version)


class LaunchError(Exception):
    pass


def say(text: str) -> None:
    print(f"[launch] {text}", flush=True)


def read_properties(path: Path) -> dict[str, str]:
    props: dict[str, str] = {}
    if path.is_file():
        for line in path.read_text(encoding="utf-8").splitlines():
            key, sep, value = line.partition("=")
            if sep and not key.lstrip().startswith(("#", "!")):
                props[key.strip()] = value.strip()
    return props


def read_text(path: Path) -> str:
    return path.read_text(encoding="utf-8") if path.is_file() else ""


def git(folder: Path, *args: str) -> bytes | None:
    """The output of a read-only git command, or None when it fails."""
    try:
        done = subprocess.run(["git", *args], cwd=folder, capture_output=True, check=False)
    except OSError:
        return None
    return done.stdout if done.returncode == 0 else None


class Repo:
    """One Neroland checkout: this mod, a sibling next to it or a temporary clone of a release."""

    def __init__(self, folder: Path) -> None:
        self.folder = folder
        self.props = read_properties(folder / "gradle.properties")
        self.mod_id = self.props.get("mod_id", "")

    @property
    def version(self) -> str:
        return self.props.get("mod_version") or self.props.get("version", "")

    def vcs_line(self) -> str | None:
        """The Minecraft version the sources are checked out in; Stonecutter always needs that cell."""
        match = re.search(r'stonecutter\s+active\s+"([^"]+)"', read_text(self.folder / "stonecutter.gradle.kts"))
        return match.group(1) if match else None

    def lines(self, wanted: set[str]) -> list[str]:
        keep = wanted | {self.vcs_line()}
        return [mc for mc in (v.strip() for v in self.props.get("mc_versions", "").split(",")) if mc in keep]

    def plugin_version(self) -> str | None:
        match = re.search(r'id\("za\.co\.neroland\.settings"\)\s*version\s*"([^"]+)"',
                          read_text(self.folder / "settings.gradle.kts"))
        return match.group(1) if match else None

    def pins(self) -> dict[str, str]:
        """The Neroland mods this one builds or runs with, as mod id -> version."""
        found = {}
        for key, value in self.props.items():
            match = re.fullmatch(r"(nero[a-z]+)_version", key)
            if match and value and match.group(1) != self.mod_id:
                found[match.group(1)] = value
        return found

    def uses(self, dep: str, cell: Cell) -> bool:
        loader, mc = cell
        keys = (f"{dep}_compat", f"{dep}_compat_{loader}", f"{dep}_compat_{mc}", f"{dep}_compat_{loader}_{mc}")
        return all(self.props.get(key, "true").lower() != "false" for key in keys)

    def sibling_cells(self, dep: str, cell: Cell) -> set[Cell]:
        """The cells of `dep` this cell resolves: the same rule as neroland-gradle's `siblingMc`."""
        loader, mc = cell
        if dep == "nerolandcore":
            return {cell}
        keys = (f"{dep}_mc_{loader}_{mc}", f"{dep}_mc_{mc}", f"siblings_mc_{loader}_{mc}", f"siblings_mc_{mc}")
        line = next((self.props[key] for key in keys if self.props.get(key)), None)
        cells = {(loader, line or ("1.21.1" if mc in ("1.20.5", "1.20.6") else mc))}
        # Some builds also name a sibling on their own line, whatever siblings_mc says.
        if re.search(rf":{dep}-{loader}-\$(\{{node\.mc\}}|mc\b)", read_text(self.folder / loader / "build.gradle.kts")):
            cells.add(cell)
        return cells

    def source_key(self) -> str | None:
        """A hash of the sources as they are on disk, or None outside git."""
        parts = [git(self.folder, "ls-files", "-s", "--", ".", *NOT_SOURCE),
                 git(self.folder, "diff", "--binary", "--", ".", *NOT_SOURCE),
                 git(self.folder, "ls-files", "--others", "--exclude-standard", "-z", "--", ".", *NOT_SOURCE)]
        if any(part is None for part in parts):
            return None
        digest = hashlib.sha256()
        for part in parts:
            digest.update(part + b"\0")
        for name in filter(None, parts[2].split(b"\0")):
            try:
                digest.update((self.folder / os.fsdecode(name)).read_bytes())
            except OSError:
                digest.update(b"?")
        return digest.hexdigest()

    def is_release(self) -> bool:
        """True when the sources are exactly what the tag of this version holds."""
        return (git(self.folder, "diff", "--quiet", f"v{self.version}", "--", ".", *NOT_SOURCE) is not None
                and git(self.folder, "ls-files", "--others", "--exclude-standard", "--", ".", *NOT_SOURCE) == b"")

    def gradle(self, *args: str) -> int:
        if os.name == "nt":
            wrapper = ["cmd", "/c", str(self.folder / "gradlew.bat")]
        else:
            wrapper = ["sh", str(self.folder / "gradlew")]
        return subprocess.run([*wrapper, *args, "--console=plain"], cwd=self.folder, check=False).returncode

    def cell_args(self, cells: set[Cell]) -> list[str]:
        """Gradle arguments that leave out every other Minecraft version and the loaders that are not needed."""
        lines = self.lines({mc for _, mc in cells})
        args = ["-Pmc_versions=" + ",".join(lines)]
        used = {loader for loader, _ in cells}
        for loader, pin in LOADER_PINS.items():
            if loader not in used:
                args += [f"-P{pin}_{mc}=" for mc in lines]
        return args


def repo_name(mod_id: str) -> str:
    return "neroland-core" if mod_id == "nerolandcore" else mod_id


def download_release(name: str, folder: Path, loader: str, mc: str) -> bool:
    """Put a release jar in ~/.m2 the way publishToMavenLocal does. False when it has to be built instead."""
    if loader == "forge" and mc.startswith("1.20"):
        return False  # Forge 1.20.x dev runs use the unmapped dev jar, which is not part of a release.
    version, artifact = folder.name, folder.parent.name
    suffix = "-all" if loader == "forge" else ""
    url = f"{GITHUB}/{name}/releases/download/v{version}/{artifact}-{version}{suffix}.jar"
    folder.mkdir(parents=True, exist_ok=True)
    jar = folder / f"{artifact}-{version}.jar"
    part = folder / "download.part"
    try:
        with urllib.request.urlopen(url, timeout=60) as response, part.open("wb") as out:
            shutil.copyfileobj(response, out)
        if loader == "forge":
            # The Maven jar is the release jar without its bundled libraries.
            with zipfile.ZipFile(part) as source, zipfile.ZipFile(jar, "w", zipfile.ZIP_DEFLATED) as out:
                for entry in source.infolist():
                    if not entry.filename.startswith("META-INF/jarjar/"):
                        out.writestr(entry, source.read(entry))
        else:
            part.replace(jar)
    except (OSError, zipfile.BadZipFile):
        return False
    finally:
        part.unlink(missing_ok=True)
    group = folder.parent.parent.name
    (folder / f"{artifact}-{version}.pom").write_text(
        '<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>'
        f"<groupId>za.co.neroland.{group}</groupId><artifactId>{artifact}</artifactId><version>{version}</version>"
        "</project>\n", encoding="utf-8")
    return True


def same_as_published(repo: Repo, folders: list[Path], key: str | None) -> bool:
    """True when ~/.m2 already holds what these sources build."""
    if key is None:
        return False
    stamps = [read_text(folder / ".launch-key") for folder in folders]
    return all(stamp == key for stamp in stamps) or (not any(stamps) and repo.is_release())


class Launcher:
    def __init__(self, dry_run: bool) -> None:
        self.dry_run = dry_run
        self.done: set[tuple] = set()

    def prepare(self, repo: Repo, cells: set[Cell]) -> None:
        """Make sure Gradle can resolve everything Neroland that these cells of a mod use."""
        plugin = repo.plugin_version()
        if plugin:
            marker = M2 / "settings" / "za.co.neroland.settings.gradle.plugin" / plugin
            self.provide(PLUGIN, plugin, {marker: "publishToMavenLocal"}, set())
        for dep, version in sorted(repo.pins().items(), key=lambda pin: (pin[0] != "nerolandcore", pin[0])):
            needed = {c for cell in cells if repo.uses(dep, cell) for c in repo.sibling_cells(dep, cell)}
            if needed:
                tasks = {M2 / dep / f"{dep}-{loader}-{mc}" / version: f":{loader}:{mc}:publishToMavenLocal"
                         for loader, mc in needed}
                self.provide(repo_name(dep), version, tasks, needed)

    def provide(self, name: str, version: str, tasks: dict[Path, str], cells: set[Cell]) -> None:
        """Put one Neroland project in ~/.m2. `tasks` maps each folder there to the Gradle task that fills it."""
        job = (name, version, frozenset(cells))
        if job in self.done:
            return
        self.done.add(job)
        what = f"{name} {version}" + "".join(f" {loader}-{mc}" for loader, mc in sorted(cells))
        missing = [folder for folder in tasks if not any(folder.glob("*.pom"))]
        local = Repo(SIBLINGS / name)
        if local.version == version:
            key = local.source_key()
            if not missing and same_as_published(local, list(tasks), key):
                say(f"{what}: up to date")
                return
            self.publish(local, what, f"../{name}", tasks, cells, key)
        elif not missing:
            say(f"{what}: from ~/.m2")
        elif cells and self.download(name, what, missing):
            return
        else:
            self.publish_release(name, version, what, tasks, cells)

    def download(self, name: str, what: str, missing: list[Path]) -> bool:
        say(f"{what}: {'would download' if self.dry_run else 'downloading'} the release")
        if self.dry_run:
            return True
        for folder in missing:
            loader, mc = folder.parent.name.split("-")[1:]
            if not download_release(name, folder, loader, mc):
                return False
        return True

    def publish(self, repo: Repo, what: str, source: str, tasks: dict[Path, str], cells: set[Cell],
                key: str | None) -> None:
        if cells:
            self.prepare(repo, cells)
        say(f"{what}: {'would build' if self.dry_run else 'building'} from {source}")
        if self.dry_run:
            return
        args = [*sorted(set(tasks.values())), *(repo.cell_args(cells) if cells else [])]
        if repo.gradle(*args) != 0:
            raise LaunchError(f"{what} did not build, see the errors above")
        for folder in tasks:
            if not any(folder.glob("*.pom")):
                raise LaunchError(f"{what} built but is not in {folder}")
            if key:
                (folder / ".launch-key").write_text(key, encoding="utf-8")

    def publish_release(self, name: str, version: str, what: str, tasks: dict[Path, str], cells: set[Cell]) -> None:
        tag = f"v{version}"
        sibling = SIBLINGS / name
        has_tag = git(sibling, "rev-parse", "--verify", "--quiet", f"refs/tags/{tag}") if sibling.is_dir() else None
        source = sibling.as_uri() if has_tag else f"{GITHUB}/{name}.git"
        temp = Path(tempfile.mkdtemp(prefix="neroland-"))
        try:
            say(f"{what}: getting release {tag}")
            clone = subprocess.run(["git", "-c", "advice.detachedHead=false", "clone", "--quiet", "--depth", "1",
                                    "--branch", tag, source, str(temp / name)], check=False)
            if clone.returncode != 0:
                raise LaunchError(f"{what} is not in ~/.m2 and {tag} could not be cloned. Check out {name} at "
                                  f"{version} next to this folder, or publish it with `./gradlew publishToMavenLocal`")
            self.publish(Repo(temp / name), what, f"release {tag}", tasks, cells, None)
        finally:
            shutil.rmtree(temp, ignore_errors=True)


def main() -> int:
    parser = argparse.ArgumentParser(description="Build what this mod needs, then start its dev client or server.")
    parser.add_argument("loader", choices=LOADERS)
    parser.add_argument("mc", help="Minecraft version, as in mc_versions")
    parser.add_argument("--server", action="store_true", help="run the dedicated server instead of the client")
    parser.add_argument("--debug", action="store_true", help="start suspended on port 5005 for a debugger")
    parser.add_argument("--dry-run", action="store_true", help="say what would be built and run, change nothing")
    args = parser.parse_args()

    repo = Repo(ROOT)
    if args.mc not in repo.lines({args.mc}):
        parser.error(f"{repo.mod_id} has no Minecraft {args.mc}; see mc_versions in gradle.properties")
    pin = LOADER_PINS.get(args.loader)
    if pin and not repo.props.get(f"{pin}_{args.mc}"):
        parser.error(f"{repo.mod_id} has no {args.loader} build for Minecraft {args.mc}")
    cell = (args.loader, args.mc)
    task = f":{args.loader}:{args.mc}:{'runServer' if args.server else 'runClient'}"
    run = [task, *repo.cell_args({cell})]
    if args.debug:
        # Loom honours --debug-jvm; the NeoForge and Forge builds add the debug agent for -P<modId>Debug.
        run.append("--debug-jvm" if args.loader == "fabric" else f"-P{repo.mod_id}Debug")
    try:
        Launcher(args.dry_run).prepare(repo, {cell})
    except LaunchError as error:
        say(f"stopped: {error}")
        return 1
    say(f"{'would run' if args.dry_run else 'running'} {' '.join(run)}")
    return 0 if args.dry_run else repo.gradle(*run)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(130)
