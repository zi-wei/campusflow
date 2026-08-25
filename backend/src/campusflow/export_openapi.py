import json
from pathlib import Path

from campusflow.main import create_app


def main() -> None:
    target = Path(__file__).parents[3] / "contracts" / "openapi" / "campusflow-v1.json"
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(
        json.dumps(create_app().openapi(), ensure_ascii=False, sort_keys=True, indent=2) + "\n",
        encoding="utf-8",
    )


if __name__ == "__main__":
    main()
