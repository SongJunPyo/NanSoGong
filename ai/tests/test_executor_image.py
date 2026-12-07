"""실행기 이미지(ai/Dockerfile.executor)에 실행기가 쓰는 app 파일이 모두 들어가는지 (#462, PR #555 리뷰).

Dockerfile 은 app/ 에서 실행기가 쓰는 파일만 골라 복사한다. executor/ (또는 그 app 파일)가 목록 밖의 app 모듈을
import 하면 이미지에서만 ModuleNotFoundError 가 난다. 테스트는 전체 코드로 돌아서 잡지 못하므로 여기서 본다.
이미지를 만들지 않고 Dockerfile 의 COPY 목록과 코드의 import 를 비교한다 (브라우저 · Docker 없이 돈다).
"""

import ast
import re
from pathlib import Path

AI = Path(__file__).resolve().parents[1]
DOCKERFILE = AI / "Dockerfile.executor"


def copied_app_files() -> set[Path]:
    """Dockerfile 의 `COPY app/… <대상>` 줄에서 복사하는 app 파일 (마지막 칸은 대상 폴더)."""
    files = set()
    for line in DOCKERFILE.read_text(encoding="utf-8").splitlines():
        parts = line.split()
        if len(parts) > 2 and parts[0] == "COPY" and parts[1].startswith("app/"):
            files.update(AI / source for source in parts[1:-1])
    return files


def module_name(path: Path) -> str:
    parts = path.relative_to(AI).with_suffix("").parts
    return ".".join(parts[:-1] if parts[-1] == "__init__" else parts)


def app_imports(path: Path) -> set[str]:
    """이 파일이 가져오는 app 모듈 이름. `from app.models import executor` 처럼 패키지에서 모듈을 가져오면 그 모듈도 넣는다."""
    found = set()
    for node in ast.walk(ast.parse(path.read_text(encoding="utf-8"))):
        if isinstance(node, ast.Import):
            found.update(alias.name for alias in node.names if alias.name.split(".")[0] == "app")
        elif isinstance(node, ast.ImportFrom) and node.module and node.module.split(".")[0] == "app":
            found.add(node.module)
            package = AI.joinpath(*node.module.split("."))
            found.update(f"{node.module}.{alias.name}" for alias in node.names
                         if (package / f"{alias.name}.py").exists() or (package / alias.name).is_dir())
    return found


def test_dockerfile_copies_the_executor_and_existing_app_files():
    assert re.search(r"^COPY executor ", DOCKERFILE.read_text(encoding="utf-8"), re.MULTILINE)
    files = copied_app_files()
    assert files and all(path.is_file() for path in files)


def test_executor_imports_only_app_modules_copied_into_the_image():
    copied = copied_app_files()
    allowed = {module_name(path) for path in copied}
    sources = [*sorted((AI / "executor").glob("*.py")), *sorted(copied)]   # 복사한 app 파일이 다시 가져오는 것도 본다

    missing = {f"{path.relative_to(AI)} → {name}" for path in sources for name in app_imports(path) - allowed}

    assert not missing, f"Dockerfile.executor 의 COPY 에 없는 app 모듈을 가져온다: {sorted(missing)}"


def test_check_catches_a_module_outside_the_image(tmp_path):
    # 검사가 실제로 걸러 내는지: 목록 밖 모듈(app.config)을 가져오는 파일
    source = tmp_path / "x.py"
    source.write_text("from app.config import Settings\nfrom app.models import executor\n", encoding="utf-8")

    imports = app_imports(source)

    assert {"app.config", "app.models.executor"} <= imports
    assert "app.config" not in {module_name(path) for path in copied_app_files()}
