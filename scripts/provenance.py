import hashlib
import json
import os
import platform
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
IMAGES = (
    "b2b-mvp-backend:0.1.0",
    "b2b-mvp-web:0.1.0",
    "postgres:18.6-alpine",
    "rabbitmq:4.2.6-management-alpine",
)
COMPONENTS = ("commercial", "catalog", "payment", "web")


def command(*args):
    try:
        result = subprocess.run(
            args, cwd=ROOT, capture_output=True, text=True, timeout=10
        )
    except (FileNotFoundError, subprocess.TimeoutExpired):
        return "unavailable"
    return result.stdout.strip() if result.returncode == 0 else "unavailable"


def snapshot():
    sources = {}
    excluded = {"node_modules", "target", "dist", "__pycache__", ".DS_Store"}
    for folder in ("backend", "frontend", "infra", "scripts"):
        for base, dirs, files in os.walk(ROOT / folder):
            dirs[:] = [name for name in dirs if name not in excluded]
            for name in files:
                if name in excluded or name.endswith((".log", ".pyc")):
                    continue
                file = Path(base) / name
                if not file.is_symlink():
                    sources[file.relative_to(ROOT).as_posix()] = hashlib.sha256(
                        file.read_bytes()
                    ).hexdigest()
    sources["compose.yaml"] = hashlib.sha256(
        (ROOT / "compose.yaml").read_bytes()
    ).hexdigest()
    if platform.system() == "Linux":
        memory = str(os.sysconf("SC_PAGE_SIZE") * os.sysconf("SC_PHYS_PAGES"))
    else:
        memory = command("sysctl", "-n", "hw.memsize")
    return {
        "source_sha256": hashlib.sha256(
            json.dumps(sources, sort_keys=True).encode()
        ).hexdigest(),
        "source_files": sources,
        "platform": platform.platform(),
        "cpu": platform.processor() or platform.machine(),
        "logical_cpus": os.cpu_count(),
        "memory_bytes": memory,
        "docker": command("docker", "version", "--format", "{{.Server.Version}}"),
        "containers": command(
            "docker",
            "ps",
            "--filter",
            "label=com.docker.compose.project=b2b-eval",
            "--format",
            "{{.Names}} {{.Image}}",
        ),
        "images": {
            image: command(
                "docker",
                "image",
                "inspect",
                image,
                "--format",
                "{{.Id}} {{json .RepoDigests}}",
            )
            for image in IMAGES
        },
        "running_image_ids": command(
            "docker",
            "inspect",
            *(
                f"{profile}-{component}-1"
                for profile in ("b2b-demo", "b2b-eval")
                for component in COMPONENTS
            ),
            "--format",
            "{{.Name}} {{.Image}}",
        ),
        "synthetic": True,
    }


if __name__ == "__main__":
    print(json.dumps(snapshot(), ensure_ascii=False, indent=2))
