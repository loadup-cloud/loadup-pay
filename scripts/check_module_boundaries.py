"""Check reactor membership, dependency ownership and package layers without Maven."""
from graphlib import TopologicalSorter
from pathlib import Path
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
PREFIX = "loadup-pay-"
# These tests assemble both catalog and signing against the real JDBC implementations.
TEST_BRIDGES = {("merchantcenter-service", "productcenter-service")}
errors = []


def read_pom(path):
    project = ET.parse(path).getroot()
    for node in project.iter():
        node.tag = node.tag.split("}")[-1]
    return project


def name(node):
    return node.findtext("artifactId").removeprefix(PREFIX)


def collect(directory, modules):
    project = read_pom(directory / "pom.xml")
    key = name(project)
    if key in modules:
        raise ValueError(f"Duplicate module {key}")
    modules[key] = directory, project
    for child in project.findall("modules/module"):
        collect(directory / child.text, modules)


def check_dependency(source, target, scope):
    owner = source.split("-")[0]
    provider = target.split("-")[0]
    if scope == "test" and (source, target) in TEST_BRIDGES:
        return
    if target.endswith("-bootstrap"):
        errors.append(f"{source} depends on executable {target}")
    if provider == "contracts":
        return
    if owner == "contracts" or source.endswith("-client"):
        errors.append(f"{source} exposes dependency on {target}")
    elif owner != provider and (not target.endswith("-client") or source.endswith(("-app", "-domain"))):
        errors.append(f"{source} -> {target} violates service ownership ({scope})")
    elif source.endswith("-domain") and target.endswith(("-app", "-infrastructure", "-adapter")):
        errors.append(f"{source} -> {target} reverses the domain boundary")


def check_source(path, module, dependencies, owners):
    text = path.read_text(encoding="utf-8")
    package = re.search(r"^package ([\w.]+);", text, re.M)
    if not package:
        return
    if re.search(r"^public interface \w+Facade\b", text, re.M) and not re.search(
        r"^@ServiceDigest(?:\([^)]*\))?\s+public interface \w+Facade\b", text, re.M
    ):
        errors.append(f"{path.name}: missing @ServiceDigest on Facade interface")
    layers = package[1].split(".")[4:]
    for target in re.findall(r"^import (?:static )?io\.github\.loadup\.([\w.*]+);", text, re.M):
        provider, _, suffix = target.partition(".")
        if provider not in owners:
            continue
        owner = module.split("-")[0]
        parts = suffix.split(".")
        # Preserve the former JAR boundary between merchant profiles and contracts.
        if module == "merchantcenter-service" and provider == owner and parts[0] != "client":
            if (layers[:1] == ["contract"]) != (parts[0] == "contract"):
                errors.append(f"{path.name}: access merchant capabilities through the client facade: {target}")
        if provider != owner and provider != "contracts":
            if parts[0] != "client" or provider + "-client" not in dependencies:
                errors.append(f"{path.name}: undeclared or private dependency {target}")
            if module != "admin" and "infrastructure" not in layers:
                errors.append(f"{path.name}: remote client outside infrastructure {target}")
        if layers[:1] == ["client"] and provider == owner and parts[0] != "client":
            errors.append(f"{path.name}: public client imports {target}")
        if "domain" in layers and any(layer in parts for layer in ("app", "adapter", "infrastructure")):
            errors.append(f"{path.name}: domain imports {target}")
        if "app" in layers and any(layer in parts for layer in ("adapter", "infrastructure")):
            errors.append(f"{path.name}: application imports {target}")


def main():
    modules = {}
    collect(ROOT, modules)
    registered = {directory for directory, _ in modules.values()}
    for pom in ROOT.glob("loadup-pay-*/**/pom.xml"):
        if not {"target", "node_modules"} & set(pom.parts) and pom.parent not in registered:
            errors.append(f"Unregistered module {pom.relative_to(ROOT)}")
    owners = {key.split("-")[0] for key in modules}
    managed = {name(d) for d in modules["bom"][1].findall("dependencyManagement/dependencies/dependency")
               if d.findtext("artifactId").startswith(PREFIX)}
    graph = {}
    for key, (directory, project) in modules.items():
        graph[key] = set()
        if key not in ("loadup-pay", "bom"):
            parent = project.find("parent")
            if parent is None or name(parent) != "loadup-pay" or (
                directory / parent.findtext("relativePath", "../pom.xml")
            ).resolve() != ROOT / "pom.xml":
                errors.append(f"{key}: invalid Pay parent")
            if project.find("build/plugins/plugin[artifactId='maven-compiler-plugin']") is not None:
                errors.append(f"{key}: compiler configuration belongs in the parent")
        for edge in project.findall("dependencies/dependency"):
            if not edge.findtext("artifactId").startswith(PREFIX):
                continue
            target = name(edge)
            if target in graph[key] or target not in managed or target not in modules:
                errors.append(f"{key}: duplicate, unmanaged or missing dependency {target}")
            graph[key].add(target)
            check_dependency(key, target, edge.findtext("scope", "compile"))
        if key.endswith(("-client", "-service")) and project.find("build/plugins/plugin[artifactId='spring-boot-maven-plugin']") is not None:
            errors.append(f"{key} must be a plain JAR")
        production = {name(d) for d in project.findall("dependencies/dependency") if d.findtext("scope") != "test"}
        for path in (directory / "src/main/java").rglob("*.java"):
            check_source(path, key, production, owners)
    for stale in managed - modules.keys():
        errors.append(f"Stale BOM entry {stale}")
    list(TopologicalSorter(graph).static_order())
    if errors:
        raise SystemExit("\n".join(errors))
    print(f"Pay boundaries OK: {len(modules)} modules, {len(managed)} managed Pay artifacts")


if __name__ == "__main__":
    main()
