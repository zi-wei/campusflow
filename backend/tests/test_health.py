from fastapi.testclient import TestClient

from campusflow.main import create_app


def test_health_is_ready() -> None:
    with TestClient(create_app()) as client:
        response = client.get("/health/ready")

    assert response.status_code == 200
    assert response.json() == {"status": "ready"}
