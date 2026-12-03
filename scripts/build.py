#!/usr/bin/env python3
"""Build clean application JARs and local Docker images."""

from __future__ import annotations

import os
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
