"""Deterministic offline exchange used by tests and the demo server.

It mimics ``ccxt.Exchange.fetch_ohlcv`` and, like a real exchange, also
returns the still-open (forming) candle as the last row so the closed-candle
filter is exercised. Prices are a deterministic function of time.
"""
from __future__ import annotations

import math
import time

from .config import TIMEFRAME_MS

BASE = {"BTC/USDT": 95000.0, "ETH/USDT": 3400.0, "SOL/USDT": 180.0}


def _price(symbol: str, t_ms: int) -> float:
    base = BASE.get(symbol, 100.0)
    x = t_ms / 60_000.0  # minutes
    seed = sum(ord(c) for c in symbol)
    wave = (
        0.03 * math.sin(x / 720.0 + seed)
        + 0.01 * math.sin(x / 97.0 + seed * 0.3)
        + 0.004 * math.sin(x / 13.0 + seed * 0.7)
    )
    return base * (1.0 + wave)


class DemoExchange:
    def __init__(self, clock=lambda: int(time.time() * 1000)):
        self.clock = clock
        self.calls = 0

    def fetch_ohlcv(self, symbol, timeframe, since=None, limit=None):
        self.calls += 1
        tf = TIMEFRAME_MS[timeframe]
        limit = limit or 500
        now = self.clock()
        current_open = now - now % tf
        start = current_open - tf * (limit - 1) if since is None else since - since % tf
        rows = []
        t = start
        while t <= current_open and len(rows) < limit:
            end = min(t + tf, now)
            step = max(tf // 12, 60_000)
            pts = [_price(symbol, p) for p in range(t, end + 1, step)] or [_price(symbol, t)]
            o, c = _price(symbol, t), _price(symbol, end)
            h, l = max(pts + [o, c]), min(pts + [o, c])
            vol = 10.0 + 5.0 * abs(math.sin(t / tf))
            rows.append([t, o, h, l, c, vol])
            t += tf
        return rows
