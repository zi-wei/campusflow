from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncSession


async def test_database_fixture_is_postgres(db_session: AsyncSession) -> None:
    dialect = await db_session.scalar(text("select current_setting('server_version_num')"))
    assert int(dialect) >= 160000
