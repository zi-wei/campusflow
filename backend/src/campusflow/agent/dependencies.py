from __future__ import annotations

from typing import TYPE_CHECKING

from fastapi import Request

if TYPE_CHECKING:
    from campusflow.agent.model_gateway import ModelGateway


def model_gateway(request: Request) -> ModelGateway:
    return request.app.state.model_gateway
