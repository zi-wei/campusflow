from fastapi import FastAPI

from campusflow.auth.device_routes import router as device_router
from campusflow.auth.routes import router as auth_router
from campusflow.ingestion.routes import router as ingestion_router
from campusflow.profile.routes import router as profile_router
from campusflow.sources.routes import router as sources_router
from campusflow.tasks.routes import router as tasks_router


def create_app() -> FastAPI:
    app = FastAPI(title="CampusFlow API", version="0.1.0")
    app.state.model_gateway = None
    app.include_router(auth_router)
    app.include_router(device_router)
    app.include_router(profile_router)
    app.include_router(ingestion_router)
    app.include_router(sources_router)
    app.include_router(tasks_router)

    @app.get("/health/ready")
    async def ready() -> dict[str, str]:
        return {"status": "ready"}

    return app


app = create_app()
