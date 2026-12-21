"""Verify the unsigned release notices and package the corresponding build sources."""

import argparse
from hashlib import sha256
import json
from pathlib import Path
import re
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo


ROOT = Path(__file__).resolve().parents[1]
SOURCE_FILES = (
    ".editorconfig", ".gitattributes", ".gitignore", "AGENTS.md", "build-release.sh",
    "CONTRIBUTING.md", "LICENSE", "README.md", "THIRD_PARTY_NOTICES.md",
    "build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat",
    "app/ARCHITECTURE.md", "app/AUDIO_ENGINE.md",
    "app/PLAYBACK_RULES_AND_WIDGETS.md", "app/TAG_EDITING.md", "third-party/RELEASE_DEPENDENCIES.md",
    "app/build.gradle.kts", "app/proguard-rules.pro", "app/instrumentation-keep-rules.pro",
    "app/test-proguard-rules.pro", "gradle/wrapper/gradle-wrapper.jar",
    "gradle/wrapper/gradle-wrapper.properties",
)
JAUDIOTAGGER_SOURCE = ROOT / "third-party/jaudiotagger-3.0.1-sources.jar"
JAUDIOTAGGER_SHA256 = "d9c79a145944e6bc37579403843c9da84cd81459e42c9877351802ee284f5858"
# Keep credentials, build output and local tooling outside the source archive.
SOURCE_EXTENSIONS = {
    ".github": {".md", ".yml", ".yaml", ".sh", ".sha256", ".png", ".jpg", ".webp", ".svg"},
    "app/src": {".kt", ".java", ".xml", ".txt", ".flac", ".m4a", ".mp3", ".ogg"},
    "tools": {".sh", ".py"},
}


def release_artifact(metadata_path):
    metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
    elements = metadata["elements"]
    expected_file = "app-release-unsigned.apk"
    if (metadata["applicationId"] != "com.lunaplayer.app" or metadata["variantName"] != "release"
            or metadata["artifactType"]["type"] != "APK" or len(elements) != 1):
        raise ValueError("Packaging requires a single Luna Player release APK.")
    artifact = elements[0]
    if artifact["type"] != "SINGLE" or artifact["outputFile"] != expected_file or artifact["filters"] != []:
        raise ValueError(f"Expected the release build to produce {expected_file}.")
    if type(artifact["versionCode"]) is not int or artifact["versionCode"] <= 0:
        raise ValueError("Version code must be a positive integer.")
    if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+(?:[-+][0-9A-Za-z.+-]+)?", artifact["versionName"]):
        raise ValueError("Version name must be suitable for use in a release filename.")
    apk = metadata_path.parent / expected_file
    if not apk.is_file():
        raise FileNotFoundError(apk)
    return artifact["versionName"], apk


def verify_packaged_notices(apk):
    assets = ROOT / "app/src/main/assets"
    report = apk.parents[2] / "sdk-dependencies/release/sdkDependencies.txt"
    coordinates = re.findall(
        r'groupId: "([^"]+)"\s+artifactId: "([^"]+)"\s+version: "([^"]+)"',
        report.read_text(encoding="utf-8"),
    )
    resolved = {":".join(fields) for fields in coordinates}
    notices = (assets / "third-party-notices.txt").read_text(encoding="utf-8")
    listed = set(re.findall(r"^[\w.-]+:[\w.-]+:[\w.+-]+$", notices, re.MULTILINE))
    if not resolved or listed != resolved:
        raise ValueError(f"Review the dependency notices. Missing {sorted(resolved - listed)}, stale {sorted(listed - resolved)}")
    app_license = assets / "luna-license.txt"
    if not app_license.read_bytes().endswith((ROOT / "LICENSE").read_bytes()):
        raise ValueError("The app and repository GPLv3 license texts differ.")
    with ZipFile(apk) as archive:
        for notice in [app_license, assets / "third-party-notices.txt", *sorted((assets / "licenses").glob("*.txt"))]:
            entry = f"assets/{notice.relative_to(assets).as_posix()}"
            if entry not in archive.namelist() or archive.read(entry) != notice.read_bytes():
                raise ValueError(f"The release APK is missing the current {notice.name} text.")


def add_source_entry(archive, name, content, executable=False):
    # Use stable ZIP metadata while preserving the ability to run extracted shell scripts.
    entry = ZipInfo(name)
    entry.create_system = 3
    entry.compress_type = ZIP_DEFLATED
    entry.external_attr = (0o100755 if executable else 0o100644) << 16
    archive.writestr(entry, content)


def package_sources(destination):
    paths = [ROOT / name for name in SOURCE_FILES]
    paths.append(JAUDIOTAGGER_SOURCE)
    for directory, extensions in SOURCE_EXTENSIONS.items():
        paths.extend(
            path for path in (ROOT / directory).rglob("*")
            if path.is_file() and path.suffix in extensions
            and all(not part.startswith(".") for part in path.relative_to(ROOT / directory).parts)
        )
    with ZipFile(destination, "w", ZIP_DEFLATED) as archive:
        for path in sorted(set(paths)):
            relative = path.relative_to(ROOT)
            if path.resolve() != path or not path.is_file():
                raise ValueError(f"Missing or linked release source file: {relative}")
            content = path.read_bytes()
            if path == JAUDIOTAGGER_SOURCE and sha256(content).hexdigest() != JAUDIOTAGGER_SHA256:
                raise ValueError("The Jaudiotagger source archive checksum differs from the reviewed release.")
            add_source_entry(archive, relative.as_posix(), content, path.stat().st_mode & 0o100 != 0)
        add_source_entry(
            archive,
            "REBUILDING.txt",
            "See README.md for the Android build and THIRD_PARTY_NOTICES.md for library rebuilds.\n"
            "The Jaudiotagger source JAR is in third-party/. You can use a rebuilt Jaudiotagger\n"
            "library by replacing its dependency in app/build.gradle.kts with the rebuilt JAR.\n"
            "Sign your rebuilt app before installing it. Back up app-private imported audio\n"
            "before uninstalling a build signed with a different certificate.\n",
        )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("metadata", type=Path, help="Gradle's release output-metadata.json")
    parser.add_argument("output", type=Path, help="Directory for packaged files")
    args = parser.parse_args()

    version, apk = release_artifact(args.metadata)
    verify_packaged_notices(apk)
    args.output.mkdir(parents=True, exist_ok=True)
    source_archive = args.output / f"LunaPlayer-{version}-source.zip"
    package_sources(source_archive)
    print(f"Build sources: {source_archive}")


if __name__ == "__main__":
    main()
