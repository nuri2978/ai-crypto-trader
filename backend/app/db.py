"""PostgreSQL storage for closed OHLCV candles (SQLAlchemy 2.x)."""
from __future__ import annotations

from typing import Iterable, Sequence

from sqlalchemy import (
    BigInteger,
    Float,
    Integer,
    String,
    UniqueConstraint,
    create_engine,
    func,
    select,
    text,
)
from sqlalchemy.engine import Engine
from sqlalchemy.orm import DeclarativeBase, Mapped, Session, mapped_column, sessionmaker


class Base(DeclarativeBase):
    pass


class Candle(Base):
    """One *closed* candle. ``ts`` is the open time in UTC milliseconds."""

    __tablename__ = "candles"
    __table_args__ = (UniqueConstraint("symbol", "timeframe", "ts", name="uq_candle"),)

    id: Mapped[int] = mapped_column(
        BigInteger().with_variant(Integer, "sqlite"), primary_key=True, autoincrement=True
    )
    symbol: Mapped[str] = mapped_column(String(32), index=True)
    timeframe: Mapped[str] = mapped_column(String(8), index=True)
    ts: Mapped[int] = mapped_column(BigInteger, index=True)
    open: Mapped[float] = mapped_column(Float)
    high: Mapped[float] = mapped_column(Float)
    low: Mapped[float] = mapped_column(Float)
    close: Mapped[float] = mapped_column(Float)
    volume: Mapped[float] = mapped_column(Float)


class CandleStore:
    def __init__(self, database_url: str):
        kwargs = {"pool_pre_ping": True}
        if database_url.startswith("sqlite"):
            kwargs = {"connect_args": {"check_same_thread": False}}
        self.engine: Engine = create_engine(database_url, **kwargs)
        self._sessions = sessionmaker(self.engine, expire_on_commit=False)

    def create_schema(self) -> None:
        Base.metadata.create_all(self.engine)

    def ping(self) -> bool:
        try:
            with self.engine.connect() as conn:
                conn.execute(text("SELECT 1"))
            return True
        except Exception:
            return False

    def session(self) -> Session:
        return self._sessions()

    def upsert(self, symbol: str, timeframe: str, rows: Iterable[Sequence[float]]) -> int:
        """Insert candles that are not stored yet. Rows: [ts, o, h, l, c, v]."""
        rows = list(rows)
        if not rows:
            return 0
        with self.session() as s:
            existing = set(
                s.scalars(
                    select(Candle.ts).where(
                        Candle.symbol == symbol,
                        Candle.timeframe == timeframe,
                        Candle.ts >= int(min(r[0] for r in rows)),
                    )
                )
            )
            new = [
                Candle(
                    symbol=symbol,
                    timeframe=timeframe,
                    ts=int(r[0]),
                    open=float(r[1]),
                    high=float(r[2]),
                    low=float(r[3]),
                    close=float(r[4]),
                    volume=float(r[5] or 0.0),
                )
                for r in rows
                if int(r[0]) not in existing
            ]
            s.add_all(new)
            s.commit()
            return len(new)

    def last_ts(self, symbol: str, timeframe: str) -> int | None:
        with self.session() as s:
            return s.scalar(
                select(func.max(Candle.ts)).where(Candle.symbol == symbol, Candle.timeframe == timeframe)
            )

    def candles(self, symbol: str, timeframe: str, limit: int, since: int | None = None) -> list[Candle]:
        with self.session() as s:
            q = select(Candle).where(Candle.symbol == symbol, Candle.timeframe == timeframe)
            if since is not None:
                q = q.where(Candle.ts >= since).order_by(Candle.ts.asc()).limit(limit)
                return list(s.scalars(q))
            q = q.order_by(Candle.ts.desc()).limit(limit)
            return list(reversed(list(s.scalars(q))))
