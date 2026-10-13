#!/usr/bin/env python3
"""Empacota uma cópia local das fontes e execuções, incluindo as que falharam."""

import argparse
import hashlib
import json
import re
import shutil
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile

ROOT = Path(__file__).resolve().parents[1]
DIRECTORIES = ("backend", "docs", "evidence", "frontend", "infra", "scripts")
ROOT_FILES = (".gitignore", "README.md", "compose.yaml")
EXCLUDED = {
    ".DS_Store",
    ".git",
    ".local",
    ".idea",
    ".vscode",
    ".impeccable",
    "__pycache__",
    "node_modules",
    "target",
    "dist",
    "playwright-report",
    "test-results",
}
JWT = re.compile(rb"eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+")
TEXT_SUFFIXES = {".json", ".txt", ".xml", ".log", ".csv", ".md", ".network", ".trace"}


def verify_no_secret(data, path, secrets):
    if any(secret in data for secret in secrets):
        raise SystemExit(f"Credencial local detectada em {path}.")


def sanitize_trace(source, target, secrets):
    count = 0
    with ZipFile(source) as original, ZipFile(target, "w", ZIP_DEFLATED) as sanitized:
        for entry in original.infolist():
            data = original.read(entry)
            if not data.startswith((b"\x89PNG", b"\xff\xd8")):
                data, replacements = JWT.subn(b"[TOKEN_REMOVIDO]", data)
                count += replacements
            verify_no_secret(data, source.relative_to(ROOT), secrets)
            sanitized.writestr(entry.filename, data)
    return count


def include(path):
    if (
        path.is_symlink()
        or not path.is_file()
        or any(part in EXCLUDED for part in path.relative_to(ROOT).parts)
    ):
        return False
    return (
        path.name != "manifest.sha256"
        and not path.name.startswith(".env")
        and path.suffix not in {".key", ".pem", ".p12", ".pyc", ".log"}
    )


def manifest(folder, name):
    entries = []
    output = folder / name
    for file in sorted(folder.rglob("*")):
        if file.is_file() and file != output:
            entries.append(
                f"{hashlib.sha256(file.read_bytes()).hexdigest()}  {file.relative_to(folder).as_posix()}"
            )
    output.write_text("\n".join(entries) + "\n", encoding="utf-8")
    return len(entries)


def index_runs(copy):
    index = []
    for folder in sorted((copy / "evidence").iterdir()):
        if not folder.is_dir():
            continue
        status = (
            "ABORTED_OR_INCOMPLETE"
            if re.match(r"^20\d\d", folder.name)
            else "MATERIAL_AUXILIAR"
        )
        for name in ("result.json", "summary.json"):
            result = folder / name
            if not result.exists():
                continue
            data = json.loads(result.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                status = data.get("status", "REGISTRADO")
            elif isinstance(data, list):
                status = (
                    "PASSED"
                    if data and all(row.get("status") == "PASSED" for row in data)
                    else "FAILED_OR_INCOMPLETE"
                )
            break
        index.append(
            {
                "directory": folder.relative_to(copy).as_posix(),
                "status": status,
                "files": manifest(folder, "manifest.sha256"),
            }
        )
    return index


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--destination", type=Path, default=Path.home() / "Downloads/MVP_B2B_Entreposto"
    )
    dest = parser.parse_args().destination.expanduser().resolve()
    archive = dest.with_suffix(".zip")
    checksum = archive.with_suffix(".zip.sha256")
    if dest == archive:
        parser.error("Informe o nome da pasta sem a extensão .zip.")
    if any(path == ROOT or ROOT in path.parents for path in (dest, archive, checksum)):
        parser.error("A entrega precisa ficar fora do repositório.")
    if any(path.exists() for path in (dest, archive, checksum)):
        parser.error("Escolha um destino novo para preservar entregas anteriores.")

    env = ROOT / ".local/config.env"
    secrets = (
        [
            line.split("=", 1)[1].encode()
            for line in env.read_text().splitlines()
            if "=" in line and line.split("=", 1)[1]
        ]
        if env.exists()
        else []
    )
    sources = [ROOT / name for name in ROOT_FILES]
    sources.extend(
        path for folder in DIRECTORIES for path in (ROOT / folder).rglob("*")
    )
    redactions = []
    dest.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=dest.parent) as temp:
        copy = Path(temp) / dest.name
        (copy / "evidence").mkdir(parents=True)
        for source in filter(include, sources):
            relative = source.relative_to(ROOT)
            target = copy / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            if relative.parts[0] == "evidence" and source.name == "trace.zip":
                count = sanitize_trace(source, target, secrets)
                redactions.append(
                    {"trace": relative.as_posix(), "tokens_removed_this_export": count}
                )
            elif relative.parts[0] == "evidence" and source.suffix in TEXT_SUFFIXES:
                data = JWT.sub(b"[TOKEN_REMOVIDO]", source.read_bytes())
                verify_no_secret(data, relative, secrets)
                target.write_bytes(data)
            else:
                verify_no_secret(source.read_bytes(), relative, secrets)
                shutil.copy2(source, target)

        index = index_runs(copy)
        docs = copy / "docs"
        docs.mkdir(exist_ok=True)
        (docs / "redacao-de-tokens.json").write_text(
            json.dumps(redactions, ensure_ascii=False, indent=2) + "\n",
            encoding="utf-8",
        )
        (docs / "Indice_das_evidencias.json").write_text(
            json.dumps(index, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )
        table = "\n".join(
            f"| {row['directory']} | {row['status']} | {row['files']} |"
            for row in index
        )
        (docs / "Indice_das_evidencias.md").write_text(
            "# Índice das evidências\n\n| Diretório | Situação | Arquivos |\n|---|---|---|\n"
            + table
            + "\n",
            encoding="utf-8",
        )
        count = manifest(copy, "MANIFEST.sha256")
        zipped = Path(temp) / archive.name
        with ZipFile(zipped, "w", ZIP_DEFLATED) as package:
            for file in sorted(copy.rglob("*")):
                if file.is_file():
                    package.write(file, file.relative_to(copy.parent))
        with ZipFile(zipped) as package:
            invalid = package.testzip()
            if invalid:
                raise SystemExit(f"Falha ao verificar o arquivo {invalid} no ZIP.")
        digest = hashlib.sha256(zipped.read_bytes()).hexdigest()
        copy.rename(dest)
        zipped.rename(archive)
        checksum.write_text(f"{digest}  {archive.name}\n", encoding="utf-8")
    print(
        json.dumps(
            {
                "directory": str(dest),
                "zip": str(archive),
                "files": count,
                "sha256": digest,
            }
        )
    )


if __name__ == "__main__":
    main()
