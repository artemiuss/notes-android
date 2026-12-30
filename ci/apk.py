"""Reads what an APK really contains, with aapt2 and apksigner from the Android SDK."""

import os
import re
import subprocess
from dataclasses import dataclass, field
from pathlib import Path

NAMESPACE = "http://schemas.android.com/apk/res/android:"


@dataclass
class Element:
    name: str
    attributes: dict = field(default_factory=dict)
    children: list = field(default_factory=list)

    def get(self, attribute, default=None):
        return self.attributes.get(attribute, default)

    def all(self, name):
        """This element's descendants with that name."""
        for child in self.children:
            if child.name == name:
                yield child
            yield from child.all(name)


def parse_xmltree(dump):
    """Turns the output of `aapt2 dump xmltree` into elements. The value of a string is the string, everything else stays as
    aapt2 writes it: `true`, `26` or `@0x7f110023`."""
    root = Element("")
    open_elements = [(-1, root)]
    for line in dump.splitlines():
        indent = len(line) - len(line.lstrip())
        if match := re.match(r"\s*E: ([\w.:-]+)", line):
            while open_elements[-1][0] >= indent:
                open_elements.pop()
            element = Element(match[1])
            open_elements[-1][1].children.append(element)
            open_elements.append((indent, element))
        elif match := re.match(r"\s*A: (\S+?)(?:\(0x[0-9a-f]+\))?=(.*)", line):
            value = match[2]
            if text := re.match(r'"(.*)" \(Raw: ', value):
                value = text[1]
            open_elements[-1][1].attributes[match[1].removeprefix(NAMESPACE)] = value
    return root.children[0]


def build_tool(name):
    """The tool from the newest build-tools."""
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or str(Path.home() / "Android/Sdk")
    versions = [path for path in Path(sdk, "build-tools").glob("*") if (path / name).exists()]
    if not versions:
        raise SystemExit(f"{name} not found. ANDROID_HOME must be the Android SDK with its build-tools.")
    return str(max(versions, key=lambda path: [int(part) for part in re.findall(r"\d+", path.name)]) / name)


def run(*command):
    done = subprocess.run(command, capture_output=True, text=True)
    if done.returncode:
        raise SystemExit(f"{' '.join(map(str, command))}\n{done.stdout}{done.stderr}")
    return done.stdout


class Apk:
    def __init__(self, path):
        self.path = Path(path)
        self.manifest = self.xml("AndroidManifest.xml")
        self.application = next(self.manifest.all("application"))

    def xml(self, file):
        return parse_xmltree(run(build_tool("aapt2"), "dump", "xmltree", "--file", file, self.path))

    def resource_file(self, reference):
        """The file behind `@0x7f140002`. In a release build, the files have short names without a meaning."""
        resources = run(build_tool("aapt2"), "dump", "resources", self.path)
        match = re.search(rf"resource {reference.removeprefix('@')} \S+\n\s+\(\) \(file\) (\S+)", resources)
        if not match:
            raise SystemExit(f"No file for the resource {reference}")
        return match[1]

    @property
    def app_id(self):
        return self.manifest.get("package")

    @property
    def version_name(self):
        return self.manifest.get("versionName")

    @property
    def version_code(self):
        return int(self.manifest.get("versionCode"))

    def certificate_digests(self):
        """SHA-256 of every signing certificate. Fails if the signature is not valid."""
        output = run(build_tool("apksigner"), "verify", "--print-certs", self.path)
        return sorted(set(re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", output)))
