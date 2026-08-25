import argparse
import asyncio
import json

from sqlalchemy import text
from sqlalchemy.exc import SQLAlchemyError

from campusflow.auth.service import initialize_bootstrap_state
from campusflow.config import get_settings
from campusflow.db import SessionFactory


async def doctor() -> int:
    checks = {"config": "ok", "database": "error"}
    get_settings()
    try:
        async with SessionFactory() as session:
            await session.execute(text("select 1"))
        checks["database"] = "ok"
    except SQLAlchemyError as exc:
        print(
            json.dumps(
                {
                    "ok": False,
                    "checks": checks,
                    "error_code": "DATABASE_UNAVAILABLE",
                    "context": {"type": type(exc).__name__},
                }
            )
        )
        return 1
    print(json.dumps({"ok": True, "checks": checks}))
    return 0


async def init_bootstrap() -> int:
    settings = get_settings()
    try:
        async with SessionFactory() as session, session.begin():
            created = await initialize_bootstrap_state(
                session,
                settings.bootstrap_token.get_secret_value(),
            )
    except SQLAlchemyError as exc:
        print(
            json.dumps(
                {
                    "ok": False,
                    "error_code": "BOOTSTRAP_INITIALIZATION_FAILED",
                    "context": {"type": type(exc).__name__},
                }
            )
        )
        return 1
    print(json.dumps({"ok": True, "created": created}))
    return 0


def main() -> None:
    parser = argparse.ArgumentParser(prog="campusflow-admin")
    parser.add_argument("command", choices=["doctor", "init-bootstrap"])
    args = parser.parse_args()
    command = doctor if args.command == "doctor" else init_bootstrap
    raise SystemExit(asyncio.run(command()))


if __name__ == "__main__":
    main()
