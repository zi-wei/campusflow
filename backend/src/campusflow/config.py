from functools import lru_cache

from pydantic import Field, SecretStr
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", env_prefix="CAMPUSFLOW_", extra="ignore")

    database_url: str = "postgresql+asyncpg://campusflow:campusflow@localhost:5432/campusflow"
    jwt_signing_key: SecretStr = SecretStr("development-only-change-me-at-least-32-bytes")
    bootstrap_token: SecretStr = SecretStr("development-bootstrap-token")
    idempotency_response_key: SecretStr = SecretStr(
        "MDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDA="
    )
    openai_api_key: SecretStr | None = Field(default=None, validation_alias="OPENAI_API_KEY")
    llm_model: str = "gpt-5-mini"
    environment: str = "development"

    def model_post_init(self, __context: object, /) -> None:
        if (
            self.environment == "production"
            and self.jwt_signing_key.get_secret_value()
            == "development-only-change-me-at-least-32-bytes"
        ):
            raise ValueError("production JWT key must be configured")
        if (
            self.environment == "production"
            and self.idempotency_response_key.get_secret_value().startswith("MDAw")
        ):
            raise ValueError("production idempotency response key must be configured")


@lru_cache
def get_settings() -> Settings:
    return Settings()
