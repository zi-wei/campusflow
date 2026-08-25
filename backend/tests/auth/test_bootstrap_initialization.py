from datetime import UTC, datetime

from campusflow.auth.models import BootstrapState
from campusflow.auth.service import hasher, initialize_bootstrap_state


async def test_initialize_bootstrap_state_is_idempotent_and_never_reopens_registration(
    db_session,
) -> None:
    created = await initialize_bootstrap_state(db_session, "initial-token")
    await db_session.commit()

    state = await db_session.get(BootstrapState, 1)
    assert created is True
    assert state is not None
    assert state.token_hash is not None
    assert hasher.verify(state.token_hash, "initial-token")

    original_hash = state.token_hash
    assert await initialize_bootstrap_state(db_session, "replacement-token") is False
    assert state.token_hash == original_hash

    state.token_hash = None
    state.consumed_at = datetime.now(UTC)
    await db_session.flush()
    assert await initialize_bootstrap_state(db_session, "reopen-token") is False
    assert state.token_hash is None
