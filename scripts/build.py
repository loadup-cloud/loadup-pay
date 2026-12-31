#!/usr/bin/env python3
"""Build clean application JARs and local Docker images."""

from __future__ import annotations

import json
import os
import re
from pathlib import Path
import subprocess
import sys
from zipfile import BadZipFile, ZipFile

import common


def image_exists(image: str) -> bool:
    result = subprocess.run(
        ["docker", "--context", common.docker_context(), "image", "inspect", image],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        check=False,
    )
    return result.returncode == 0


def executable_jar(path) -> bool:
    try:
        with ZipFile(path) as jar:
            return b"Spring-Boot-Classes: BOOT-INF/classes/" in jar.read("META-INF/MANIFEST.MF")
    except (BadZipFile, KeyError):
        return False


def cashier_ui_files(dist: Path) -> set[str]:
    pages = {"collect.html", "checkout.html"}
    assets = {path.relative_to(dist).as_posix() for path in (dist / "assets").rglob("*") if path.is_file()}
    for page in pages:
        source = dist / page
        if not source.is_file():
            common.fail(f"Cashier frontend is missing {page}.")
        html = source.read_text(encoding="utf-8")
        links = set(re.findall(r'(?:src|href)="/(assets/[^"]+)"', html))
        if not links <= assets or not all(
            any(re.fullmatch(r"assets/[^/]+-[A-Za-z0-9_-]{8,}[.]" + ext, link) for link in links)
            for ext in ("js", "css")
        ):
            common.fail(f"Cashier frontend has missing or unversioned assets in {page}.")
    return pages | assets


def build_cashier_ui() -> Path:
    frontend = Path(
        os.environ.get("CASHIER_FRONTEND_DIR", common.PAY_ROOT / "loadup-pay-cashier" / "loadup-pay-cashier-ui")
    ).resolve()
    if not (frontend / "pnpm-lock.yaml").is_file():
        common.fail(
            f"Cashier frontend checkout is missing: {frontend}. Set CASHIER_FRONTEND_DIR."
        )
    common.require_command("pnpm")
    common.run(["pnpm", "install", "--frozen-lockfile"], cwd=frontend)
    common.run(["pnpm", "run", "build"], cwd=frontend)
    dist = frontend / "dist"
    return dist


def build_admin_ui() -> Path:
    default_ui = common.PAY_ROOT / "loadup-pay-admin" / "loadup-pay-admin-ui"
    frontend = Path(os.environ.get("ADMIN_FRONTEND_DIR", default_ui)).resolve()
    if not (frontend / "pnpm-lock.yaml").is_file():
        common.fail(f"Admin frontend checkout is missing: {frontend}. Set ADMIN_FRONTEND_DIR.")
    manifest = json.loads((frontend / "package.json").read_text(encoding="utf-8"))
    if manifest.get("name") != "loadup-pay-admin-ui":
        common.fail(f"Expected loadup-pay-admin-ui at {frontend}.")
    common.require_command("pnpm")
    core = manifest["dependencies"]["@loadup-cloud/admin-core"]
    if core.startswith("link:"):
        workspace = (frontend / core.removeprefix("link:")).resolve().parents[1]
        if not (workspace / "pnpm-workspace.yaml").is_file():
            common.fail(f"Missing loadup-admin workspace at {workspace}.")
        common.run(["pnpm", "install", "--frozen-lockfile"], cwd=workspace)
    common.run(["pnpm", "install", "--frozen-lockfile"], cwd=frontend)
    common.run(["pnpm", "run", "build"], cwd=frontend)
    dist = frontend / "dist"
    if not (dist / "index.html").is_file():
        common.fail(f"Admin frontend build did not produce {dist / 'index.html'}.")
    return dist


def main(argv=None):
    args = list(sys.argv[1:] if argv is None else argv)
    if args and args[0] in {"--help", "-h"}:
        print("Usage: scripts/build.py [all|application] [extra mvnd arguments]")
        print("Builds clean Pay JARs and local Docker images. Maven resolves dependency artifacts.")
        return
    scope = args.pop(0) if args and not args[0].startswith("-") else "all"
    apps = common.select_apps(scope)
    common.prepare_java()
    common.prepare_image_tag()
    common.require_command("mvnd")
    common.require_command("docker")
    common.run(["docker", "--context", common.docker_context(), "info", "--format", "{{.OSType}}"], capture=True)
    for app in apps:
        image = f"{common.image_prefix()}/{app}:{os.environ['IMAGE_TAG']}"
        if image_exists(image):
            common.fail(f"Image tag already exists: {image}. Choose a new tag or deploy with SKIP_BUILD=1.")
    projects = ",".join(common.bootstrap_project(app) for app in apps)
    frontend_resources = []
    cashier_files = set()
    if "admin" in apps:
        frontend_resources.append(f"-Dadmin.ui.dist={build_admin_ui()}")
    if "cashier" in apps:
        cashier_dist = build_cashier_ui()
        cashier_files = cashier_ui_files(cashier_dist)
        frontend_resources.append(f"-Dcashier.ui.dist={cashier_dist}")
    common.run(
        [
            "mvnd",
            "--batch-mode",
            "clean",
            "package",
            "-pl",
            projects,
            "-am",
            "-Dmaven.test.skip=true",
            "-Dspotless.skip=true",
            "-Dspotbugs.skip=true",
            *frontend_resources,
            *args,
        ],
        cwd=common.PAY_ROOT,
    )
    for app in apps:
        module = common.PAY_ROOT / common.bootstrap_project(app)
        artifact = module.name
        target = module / "target"
        jars = [jar for jar in sorted(target.glob(f"{artifact}-*.jar")) if executable_jar(jar)]
        if len(jars) != 1:
            common.fail(f"Expected one executable JAR for {app}; found {len(jars)}.")
        if app == "admin":
            with ZipFile(jars[0]) as archive:
                if "BOOT-INF/classes/static/index.html" not in archive.namelist():
                    common.fail("Admin executable JAR is missing the frontend index.html.")
        if app == "cashier":
            expected = {
                f"BOOT-INF/classes/static/{name}" for name in cashier_files
            }
            with ZipFile(jars[0]) as archive:
                missing = sorted(expected - set(archive.namelist()))
                if missing:
                    common.fail(
                        "Cashier executable JAR is missing frontend assets: "
                        + ", ".join(missing)
                    )
        os.chmod(jars[0], 0o644)
        image = f"{common.image_prefix()}/{app}:{os.environ['IMAGE_TAG']}"
        common.run(
            [
                "docker",
                "--context",
                common.docker_context(),
                "build",
                "--build-arg",
                f"JAR_FILE={jars[0].relative_to(common.PAY_ROOT)}",
                "--tag",
                image,
                ".",
            ],
            cwd=common.PAY_ROOT,
        )
        print(f"Built {image}")
    print(f"Build complete: IMAGE_TAG={os.environ['IMAGE_TAG']}")


if __name__ == "__main__":
    main()
