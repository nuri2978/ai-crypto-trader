"""Run the API with the offline demo exchange and a local SQLite file.

For testing the Android app without Binance/PostgreSQL access:
    python run_demo.py            # listens on 0.0.0.0:8000
"""
import os

import uvicorn

from app.config import Settings
from app.demo_exchange import DemoExchange
from app.main import create_app

settings = Settings(
    database_url=os.getenv("DATABASE_URL", "sqlite:///./demo.db"),
    exchange_id="demo",
    backfill_limit=600,
    sync_interval_sec=20,
)

if __name__ == "__main__":
    uvicorn.run(create_app(settings, exchange_factory=DemoExchange), host="0.0.0.0", port=int(os.getenv("PORT", "8000")))
