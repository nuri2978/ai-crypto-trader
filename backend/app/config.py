"""Backend configuration, read from environment variables.

No secrets are hard-coded. V1.0 only reads public market data, so no exchange
API key is required; if one is ever provided it is only read from the
environment and never logged.
"""
from __future__ import annotations

import os
from dataclasses import dataclass, field

SUPPORTED_TIMEFRAMES: tuple[str, ...] = ("1m", "5m", "15m", "1h", "4h", "1d")

TIMEFRAME_MS: dict[str, int] = {
    "1m": 60_000,
    "5m": 5 * 60_000,
    "15m": 15 * 60_000,
    "1h": 60 * 60_000,
    "4h": 4 * 60 * 60_000,
    "1d": 24 * 60 * 60_000,
}


def _env_list(name: str, default: str) -> list[str]:
    raw = os.getenv(name, default)
    return [s.strip() for s in raw.split(",") if s.strip()]


@dataclass(frozen=True)
class Settings:
    app_version: str = "1.0.0"
    database_url: str = field(
        default_factory=lambda: os.getenv(
            "DATABASE_URL",
            "postgresql+psycopg2://postgres:postgres@localhost:5432/ai_crypto_trader",
        )
    )
    exchange_id: str = field(default_factory=lambda: os.getenv("EXCHANGE_ID", "binance"))
    symbols: list[str] = field(
        default_factory=lambda: _env_list("SYMBOLS", "BTC/USDT,ETH/USDT,SOL/USDT")
    )
    timeframes: list[str] = field(
        default_factory=lambda: _env_list("TIMEFRAMES", ",".join(SUPPORTED_TIMEFRAMES))
    )
    # How many closed candles to backfill per symbol/timeframe on start-up.
    backfill_limit: int = field(default_factory=lambda: int(os.getenv("BACKFILL_LIMIT", "1000")))
    # Seconds between incremental syncs.
    sync_interval_sec: int = field(default_factory=lambda: int(os.getenv("SYNC_INTERVAL_SEC", "30")))
    # Disable the background engine (useful for tests).
    engine_enabled: bool = field(
        default_factory=lambda: os.getenv("ENGINE_ENABLED", "1") not in ("0", "false", "False")
    )
    # Data older than this many seconds (relative to the expected last close) is flagged stale.
    stale_after_sec: int = field(default_factory=lambda: int(os.getenv("STALE_AFTER_SEC", "180")))


def get_settings() -> Settings:
    return Settings()
