import os
from pathlib import Path

from dotenv import load_dotenv

# Load .env from the project root regardless of the current working directory
# (MCP clients launch the server from an arbitrary folder).
load_dotenv(Path(__file__).resolve().parent.parent / ".env")

CLAUDE_MODEL = os.getenv("CLAUDE_MODEL", "claude-sonnet-5-5")
GEMINI_MODEL = os.getenv("GEMINI_MODEL", "gemini-2.5-flash")


def require(name: str) -> str:
    value = os.getenv(name)
    if not value:
        raise SystemExit(f"Missing {name}. Copy .env.example to .env and fill it in.")
    return value
