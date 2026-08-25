import json
from pathlib import Path


def test_exported_contract_includes_task_operations() -> None:
    from campusflow.export_openapi import main

    main()

    target = Path(__file__).parents[2] / "contracts" / "openapi" / "campusflow-v1.json"
    contract = json.loads(target.read_text(encoding="utf-8"))
    assert set(contract["paths"]["/v1/tasks"]) >= {"get"}
    assert set(contract["paths"]["/v1/tasks/{task_id}"]) >= {"get", "delete"}
    assert set(contract["paths"]["/v1/tasks/{task_id}/review"]) >= {"post"}
    confirmation = contract["components"]["schemas"]["RecoveryCodesConfirmRequest"]
    assert confirmation["properties"]["confirmed"] == {
        "description": "Must be true",
        "title": "Confirmed",
        "type": "boolean",
    }
