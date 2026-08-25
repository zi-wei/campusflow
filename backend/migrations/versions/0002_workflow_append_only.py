"""Make workflow history append-only."""

from collections.abc import Sequence

from alembic import op

revision: str = "0002_workflow_append_only"
down_revision: str = "0001"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.execute(
        """
        CREATE FUNCTION reject_workflow_event_mutation() RETURNS trigger AS $$
        BEGIN
          RAISE EXCEPTION 'workflow_events are append-only';
        END;
        $$ LANGUAGE plpgsql
        """
    )
    op.execute(
        """
        CREATE TRIGGER workflow_events_no_update
          BEFORE UPDATE OR DELETE ON workflow_events
          FOR EACH ROW EXECUTE FUNCTION reject_workflow_event_mutation()
        """
    )


def downgrade() -> None:
    op.execute("DROP TRIGGER workflow_events_no_update ON workflow_events")
    op.execute("DROP FUNCTION reject_workflow_event_mutation()")
