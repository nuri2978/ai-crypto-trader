from __future__ import annotations

import time

import pytest
from fastapi.testclient import TestClient

from app.config import TIMEFRAME_MS, Settings
from app.demo_exchange import DemoExchange
from app.engine import only_closed
from app.main import create_app


@pytest.fixture()
def client(tmp_path):
    settings = Settings(
        database_url=f"sqlite:///{tmp_path/'t.db'}",
        engine_enabled=False,
        backfill_limit=1500,
    )
    app = create_app(settings, exchange_factory=DemoExchange)
    with TestClient(app) as c:
        c.app.state.engine.sync_all()
        yield c


def test_only_closed_drops_forming_candle():
    now = 10 * 60_000 + 30_000
    rows = [[i * 60_000, 1, 1, 1, 1, 1] for i in range(11)]
    closed = only_closed(rows, "1m", now)
    assert closed[-1][0] == 9 * 60_000  # candle opened at 10:00 closes at 11:00 > now


def test_health(client):
    r = client.get("/api/v1/health")
    assert r.status_code == 200
    body = r.json()
    assert body["database"] == "ok"
    assert body["symbols"] == ["BTC/USDT", "ETH/USDT", "SOL/USDT"]
    assert body["exchange_ok"] is True


def test_symbols(client):
    body = client.get("/api/v1/symbols").json()
    assert body["timeframes"] == ["1m", "5m", "15m", "1h", "4h", "1d"]


@pytest.mark.parametrize("tf", ["1m", "5m", "15m", "1h", "4h", "1d"])
def test_candles_only_closed(client, tf):
    r = client.get("/api/v1/candles", params={"symbol": "BTC/USDT", "timeframe": tf, "limit": 200})
    assert r.status_code == 200
    candles = r.json()["candles"]
    assert len(candles) == 200
    now = int(time.time() * 1000)
    ts = [c["t"] for c in candles]
    assert ts == sorted(ts)
    assert all(b - a == TIMEFRAME_MS[tf] for a, b in zip(ts, ts[1:]))
    assert all(c["t"] + TIMEFRAME_MS[tf] <= now for c in candles)
    for c in candles:
        assert c["l"] <= min(c["o"], c["c"]) <= max(c["o"], c["c"]) <= c["h"]


def test_candles_symbol_aliases_and_errors(client):
    assert client.get("/api/v1/candles", params={"symbol": "ethusdt", "timeframe": "1h"}).json()["symbol"] == "ETH/USDT"
    assert client.get("/api/v1/candles", params={"symbol": "SOL-USDT"}).status_code == 200
    assert client.get("/api/v1/candles", params={"symbol": "DOGE/USDT"}).status_code == 404
    assert client.get("/api/v1/candles", params={"symbol": "BTC/USDT", "timeframe": "3m"}).status_code == 400
    assert client.get("/api/v1/candles", params={"symbol": "BTC/USDT", "limit": 0}).status_code == 422


def test_tickers(client):
    body = client.get("/api/v1/tickers").json()
    assert body["market_trend"] in {"bullish", "bearish", "neutral"}
    assert [t["symbol"] for t in body["tickers"]] == ["BTC/USDT", "ETH/USDT", "SOL/USDT"]
    for t in body["tickers"]:
        assert t["low_24h"] <= t["last_price"] <= t["high_24h"]
        assert t["change_24h"] == pytest.approx(t["last_price"] - t["open_24h"])
        assert t["is_stale"] is False


def test_incremental_sync_is_idempotent(client):
    engine = client.app.state.engine
    before = engine.store.last_ts("BTC/USDT", "1h")
    engine.sync_all()
    assert engine.store.last_ts("BTC/USDT", "1h") == before


def test_exchange_failure_does_not_crash(tmp_path):
    class Broken:
        def fetch_ohlcv(self, *a, **k):
            raise ConnectionError("offline")

    settings = Settings(database_url=f"sqlite:///{tmp_path/'b.db'}", engine_enabled=False)
    app = create_app(settings, exchange_factory=Broken)
    with TestClient(app) as c:
        c.app.state.engine.sync_all()
        h = c.get("/api/v1/health").json()
        assert h["exchange_ok"] is False
        t = c.get("/api/v1/tickers").json()
        assert t["tickers"] == [] and t["market_trend"] == "unknown"
