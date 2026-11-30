"""FastAPI entry point.

Run:  uvicorn app.main:app --host 0.0.0.0 --port 8000
(``--host 0.0.0.0`` is required so the Android device on the LAN can connect.)
"""
from __future__ import annotations

import logging
from contextlib import asynccontextmanager
from typing import Callable

from fastapi import FastAPI

from .api import router
from .config import Settings, get_settings
from .db import CandleStore
from .engine import MarketDataEngine, OhlcvExchange

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")


def create_app(
    settings: Settings | None = None,
    exchange_factory: Callable[[], OhlcvExchange] | None = None,
) -> FastAPI:
    settings = settings or get_settings()

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        store = CandleStore(settings.database_url)
        store.create_schema()
        engine = MarketDataEngine(settings, store, exchange_factory)
        app.state.settings = settings
        app.state.store = store
        app.state.engine = engine
        if settings.engine_enabled:
            engine.start()
        try:
            yield
        finally:
            await engine.stop()

    app = FastAPI(title="AI Crypto Trader – Market Data Engine", version=settings.app_version, lifespan=lifespan)
    app.include_router(router)
    return app


app = create_app()
