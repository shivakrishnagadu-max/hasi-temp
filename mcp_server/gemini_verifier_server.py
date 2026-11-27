"""MCP server: lets Claude fact-check claims with Gemini + Google Search grounding.

Runs locally over stdio. The Gemini key is read from the environment / .env and is
never sent to Claude. NOTE: never print to stdout here - stdout carries the MCP protocol.
"""
import sys
from pathlib import Path

# Make `research_agent` importable no matter where the client launches us from.
ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from mcp.server.fastmcp import FastMCP  # noqa: E402

from research_agent.verifier import verify_claim  # noqa: E402

mcp = FastMCP("gemini-verifier")


def _check(claim_id: int, claim: str) -> dict:
    try:
        r = verify_claim({"id": claim_id, "claim": claim})
        return {
            "id": claim_id,
            "claim": claim,
            "verdict": r.get("verdict", "unclear"),
            "explanation": r.get("explanation"),
            "correct_info": r.get("correct_info"),
            "evidence_urls": r.get("evidence_urls", []),
        }
    except (Exception, SystemExit) as e:  # SystemExit: missing API key
        return {"id": claim_id, "claim": claim, "verdict": "error", "explanation": str(e)}


@mcp.tool()
def verify_claim_with_gemini(claim: str) -> dict:
    """Independently fact-check ONE factual claim using Gemini with Google Search.

    Returns verdict (supported | contradicted | unclear | error), an explanation,
    corrected info if the claim is wrong, and evidence URLs.
    """
    return _check(1, claim)


@mcp.tool()
def verify_claims_with_gemini(claims: list[str]) -> list[dict]:
    """Independently fact-check a LIST of factual claims (max 20) with Gemini + Google Search.

    Pass each claim as a short, self-contained, verifiable statement (include names,
    numbers and dates). Returns one result per claim, in order.
    """
    return [_check(i, c) for i, c in enumerate(claims[:20], start=1)]


if __name__ == "__main__":
    mcp.run()  # stdio transport
