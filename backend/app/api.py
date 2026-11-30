"""REST API consumed by the Android app (prefix: /api/v1).

Endpoints
---------
GET /api/v1/health                      backend / database / exchange status
GET /api/v1/symbols                     tracked symbols and timeframes
GET /api/v1/tickers                     24h summary per symbol + market trend
GET /api/v1/candles?symbol=&timeframe=&limit=   closed OHLCV candles
"""
from __future__ import annotations

from datetime import datetime, timezone
from typing import Literal

from fastapi import APIRouter, HTTPException, Query, Request
from pydantic import BaseModel

from .config import TIMEFRAME_MS
from .engine import now_ms

router = APIRouter(prefix="/api/v1")

DAY_MS = 24 * 60 * 60_000


class HealthOut(BaseModel):
    status: Literal["ok", "degraded"]
    version: str
    server_time: int
    server_time_iso: str
    database: Literal["ok", "error"]
    exchange: str
    exchange_ok: bool
    engine_running: bool
    last_sync: int | None
    symbols: list[str]


class SymbolsOut(BaseModel):
    symbols: list[str]
    timeframes: list[str]


class TickerOut(BaseModel):
    symbol: str
    last_price: float
    open_24h: float
    high_24h: float
    low_24h: float
    change_24h: float
    change_pct_24h: float
    volume_24h: float
    last_candle_close_time: int
    is_stale: bool


class TickersOut(BaseModel):
    server_time: int
    market_trend: Literal["bullish", "bearish", "neutral", "unknown"]
    tickers: list[TickerOut]


class CandleOut(BaseModel):
    t: int  # open time, UTC ms
    o: float
    h: float
    l: float
    c: float
    v: float


class CandlesOut(BaseModel):
    symbol: str
    timeframe: str
    server_time: int
    candles: list[CandleOut]


def _resolve_symbol(request: Request, raw: str) -> str:
    key = raw.upper().replace("/", "").replace("-", "").replace("_", "")
    for s in request.app.state.settings.symbols:
        if s.replace("/", "").upper() == key:
            return s
    raise HTTPException(status_code=404, detail=f"Unknown symbol: {raw}")


@router.get("/health", response_model=HealthOut)
def health(request: Request) -> HealthOut:
    st = request.app.state
    db_ok = st.store.ping()
    engine = st.engine
    now = now_ms()
    return HealthOut(
        status="ok" if db_ok else "degraded",
        version=st.settings.app_version,
        server_time=now,
        server_time_iso=datetime.fromtimestamp(now / 1000, tz=timezone.utc).isoformat(),
        database="ok" if db_ok else "error",
        exchange=st.settings.exchange_id,
        exchange_ok=engine.status.exchange_ok if engine else False,
        engine_running=engine.status.running if engine else False,
        last_sync=engine.status.last_sync_ms if engine else None,
        symbols=st.settings.symbols,
    )


@router.get("/symbols", response_model=SymbolsOut)
def symbols(request: Request) -> SymbolsOut:
    s = request.app.state.settings
    return SymbolsOut(symbols=s.symbols, timeframes=s.timeframes)


@router.get("/tickers", response_model=TickersOut)
def tickers(request: Request) -> TickersOut:
    st = request.app.state
    settings = st.settings
    now = now_ms()
    # Use the finest available timeframe for an accurate rolling 24h window.
    tf = next((t for t in ("1m", "5m", "15m", "1h") if t in settings.timeframes), settings.timeframes[0])
    tf_ms = TIMEFRAME_MS[tf]
    per_day = DAY_MS // tf_ms
    out: list[TickerOut] = []
    for symbol in settings.symbols:
        rows = st.store.candles(symbol, tf, limit=per_day)
        if not rows:
            continue
        last = rows[-1]
        last_close_time = last.ts + tf_ms
        window = [r for r in rows if r.ts >= last_close_time - DAY_MS]
        first = window[0]
        change = last.close - first.open
        out.append(
            TickerOut(
                symbol=symbol,
                last_price=last.close,
                open_24h=first.open,
                high_24h=max(r.high for r in window),
                low_24h=min(r.low for r in window),
                change_24h=change,
                change_pct_24h=(change / first.open * 100.0) if first.open else 0.0,
                volume_24h=sum(r.volume for r in window),
                last_candle_close_time=last_close_time,
                is_stale=now - last_close_time > settings.stale_after_sec * 1000 + tf_ms,
            )
        )
    if not out:
        trend = "unknown"
    else:
        avg = sum(t.change_pct_24h for t in out) / len(out)
        trend = "bullish" if avg > 1.0 else "bearish" if avg < -1.0 else "neutral"
    return TickersOut(server_time=now, market_trend=trend, tickers=out)


@router.get("/candles", response_model=CandlesOut)
def candles(
    request: Request,
    symbol: str = Query(..., description="BTC/USDT, BTC-USDT or BTCUSDT"),
    timeframe: str = Query("1h"),
    limit: int = Query(300, ge=1, le=1000),
) -> CandlesOut:
    st = request.app.state
    sym = _resolve_symbol(request, symbol)
    if timeframe not in st.settings.timeframes:
        raise HTTPException(status_code=400, detail=f"Unsupported timeframe: {timeframe}")
    now = now_ms()
    tf_ms = TIMEFRAME_MS[timeframe]
    rows = [r for r in st.store.candles(sym, timeframe, limit=limit) if r.ts + tf_ms <= now]
    return CandlesOut(
        symbol=sym,
        timeframe=timeframe,
        server_time=now,
        candles=[CandleOut(t=r.ts, o=r.open, h=r.high, l=r.low, c=r.close, v=r.volume) for r in rows],
    )
