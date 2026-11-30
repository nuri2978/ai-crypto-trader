"""Market Data Engine: downloads historical candles via CCXT and keeps them in sync.

Only *closed* candles are ever stored or served. A candle opened at ``ts`` is
closed when ``ts + timeframe_ms <= now``; the still-forming candle that
exchanges return as the last row is always dropped.
"""
from __future__ import annotations

import asyncio
import logging
import time
from dataclasses import dataclass, field
from typing import Any, Callable, Protocol

from .config import TIMEFRAME_MS, Settings
from .db import CandleStore

log = logging.getLogger("market_data_engine")


class OhlcvExchange(Protocol):
    """Subset of the CCXT exchange interface used by the engine."""

    def fetch_ohlcv(self, symbol: str, timeframe: str, since: int | None = None, limit: int | None = None) -> list[list[Any]]:
        ...


def now_ms() -> int:
    return int(time.time() * 1000)


def only_closed(rows: list[list[Any]], timeframe: str, now: int | None = None) -> list[list[Any]]:
    """Drop candles that have not closed yet."""
    now = now_ms() if now is None else now
    tf = TIMEFRAME_MS[timeframe]
    return [r for r in rows if int(r[0]) + tf <= now]


def make_ccxt_exchange(exchange_id: str) -> OhlcvExchange:
    import ccxt  # imported lazily so tests do not need network access

    cls = getattr(ccxt, exchange_id)
    # Public market data only: no apiKey / secret is passed.
    return cls({"enableRateLimit": True, "timeout": 15000})


@dataclass
class EngineStatus:
    running: bool = False
    last_sync_ms: int | None = None
    last_error: str | None = None
    exchange_ok: bool = False
    synced: dict[str, int] = field(default_factory=dict)


class MarketDataEngine:
    def __init__(
        self,
        settings: Settings,
        store: CandleStore,
        exchange_factory: Callable[[], OhlcvExchange] | None = None,
        clock: Callable[[], int] = now_ms,
    ):
        self.settings = settings
        self.store = store
        self._exchange_factory = exchange_factory or (lambda: make_ccxt_exchange(settings.exchange_id))
        self._exchange: OhlcvExchange | None = None
        self._clock = clock
        self._task: asyncio.Task | None = None
        self.status = EngineStatus()

    @property
    def exchange(self) -> OhlcvExchange:
        if self._exchange is None:
            self._exchange = self._exchange_factory()
        return self._exchange

    def sync_pair(self, symbol: str, timeframe: str) -> int:
        """Fetch missing closed candles for one symbol/timeframe. Returns rows inserted."""
        tf = TIMEFRAME_MS[timeframe]
        last = self.store.last_ts(symbol, timeframe)
        now = self._clock()
        if last is None:
            since = now - tf * (self.settings.backfill_limit + 1)
        else:
            if last + 2 * tf > now:  # next candle has not closed yet
                return 0
            since = last + tf
        inserted = 0
        # Page forward (exchanges cap ``limit`` at ~1000 per request).
        for _ in range(20):
            rows = self.exchange.fetch_ohlcv(symbol, timeframe, since=since, limit=1000)
            rows = only_closed(rows or [], timeframe, now)
            rows = [r for r in rows if _valid_row(r)]
            if not rows:
                break
            inserted += self.store.upsert(symbol, timeframe, rows)
            next_since = int(rows[-1][0]) + tf
            if next_since <= since or next_since + tf > now:
                break
            since = next_since
        return inserted

    def sync_all(self) -> None:
        errors = []
        for symbol in self.settings.symbols:
            for timeframe in self.settings.timeframes:
                try:
                    n = self.sync_pair(symbol, timeframe)
                    self.status.synced[f"{symbol}|{timeframe}"] = n
                except Exception as exc:  # network / exchange errors must not kill the engine
                    errors.append(f"{symbol} {timeframe}: {type(exc).__name__}")
                    log.warning("sync failed for %s %s: %s", symbol, timeframe, type(exc).__name__)
        self.status.last_sync_ms = self._clock()
        self.status.exchange_ok = not errors
        self.status.last_error = "; ".join(errors[:3]) if errors else None

    async def _loop(self) -> None:
        self.status.running = True
        try:
            while True:
                await asyncio.to_thread(self.sync_all)
                await asyncio.sleep(self.settings.sync_interval_sec)
        finally:
            self.status.running = False

    def start(self) -> None:
        if self._task is None:
            self._task = asyncio.create_task(self._loop())

    async def stop(self) -> None:
        if self._task is not None:
            self._task.cancel()
            try:
                await self._task
            except asyncio.CancelledError:
                pass
            self._task = None


def _valid_row(r: list[Any]) -> bool:
    try:
        ts, o, h, l, c = int(r[0]), float(r[1]), float(r[2]), float(r[3]), float(r[4])
    except (TypeError, ValueError, IndexError):
        return False
    return ts > 0 and min(o, h, l, c) > 0 and h >= max(o, c, l) and l <= min(o, c)
