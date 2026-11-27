"""Independent fact-check of each claim.

Two modes, chosen by VERIFIER in .env:
  * "tavily" (default when TAVILY_API_KEY is set): Tavily web search finds evidence,
    Gemini (no grounding) judges the claim against that evidence only.
  * "gemini_grounding": Gemini with built-in Google Search grounding (needs paid quota).
"""
import os
import time

import httpx
from google import genai
from google.genai import types

from .config import GEMINI_MODEL, require
from .util import extract_json

_client = None


def _gemini():
    global _client
    if _client is None:
        _client = genai.Client(
            api_key=require("GEMINI_API_KEY"),
            http_options=types.HttpOptions(timeout=30000),  # ms; never hang the MCP server
        )
    return _client


def _mode() -> str:
    explicit = os.getenv("VERIFIER", "").strip().lower()
    if explicit:
        return explicit
    return "tavily" if os.getenv("TAVILY_API_KEY") else "gemini_grounding"


def _generate(prompt: str, config=None) -> str:
    """Gemini call with a few retries for transient 429/503 errors."""
    last = None
    for attempt in range(4):
        try:
            return _gemini().models.generate_content(
                model=GEMINI_MODEL, contents=prompt, config=config
            ).text or ""
        except Exception as e:  # noqa: BLE001
            last = e
            if not any(code in str(e) for code in ("503", "504", "UNAVAILABLE", "DEADLINE_EXCEEDED", "disconnected", "timed out")):
                raise
            time.sleep(2 * (attempt + 1))
    raise last


def _parse(text: str) -> dict:
    try:
        return extract_json(text)
    except Exception:  # noqa: BLE001
        return {"verdict": "unclear", "explanation": "Verifier returned unparseable output.",
                "correct_info": None, "evidence_urls": []}


JSON_SPEC = (
    'Return ONLY JSON: {"verdict": "supported|contradicted|unclear", '
    '"explanation": "one or two sentences", "correct_info": "corrected fact or null", '
    '"evidence_urls": ["..."]}'
)


def _verify_grounded(claim: dict) -> dict:
    prompt = (
        "You are an independent fact-checker. Search the web and judge this claim.\n"
        f"CLAIM: {claim['claim']}\n\n{JSON_SPEC}"
    )
    cfg = types.GenerateContentConfig(
        tools=[types.Tool(google_search=types.GoogleSearch())], temperature=0
    )
    return _parse(_generate(prompt, cfg))


def _tavily_search(query: str) -> list[dict]:
    resp = httpx.post(
        "https://api.tavily.com/search",
        headers={"Authorization": f"Bearer {require('TAVILY_API_KEY')}"},
        json={"query": query, "search_depth": "basic", "max_results": 5},
        timeout=30,
    )
    resp.raise_for_status()
    return resp.json().get("results", [])


def _verify_tavily(claim: dict) -> dict:
    results = _tavily_search(claim["claim"])
    if not results:
        return {"verdict": "unclear", "explanation": "No search results found.",
                "correct_info": None, "evidence_urls": []}
    evidence = "\n\n".join(
        f"[{i}] {r.get('title', '')} ({r.get('url', '')})\n{(r.get('content') or '')[:800]}"
        for i, r in enumerate(results, 1)
    )
    prompt = (
        "You are an independent fact-checker. Judge the claim using ONLY the search "
        "evidence below. If the evidence does not clearly settle it, answer unclear. "
        "Do not rely on your own memory.\n"
        f"CLAIM: {claim['claim']}\n\nEVIDENCE:\n{evidence}\n\n{JSON_SPEC}"
    )
    out = _parse(_generate(prompt, types.GenerateContentConfig(temperature=0)))
    if not out.get("evidence_urls"):
        out["evidence_urls"] = [r["url"] for r in results[:3] if r.get("url")]
    return out


def verify_claim(claim: dict) -> dict:
    mode = _mode()
    if mode == "tavily":
        result = _verify_tavily(claim)
    elif mode == "gemini_grounding":
        result = _verify_grounded(claim)
    else:
        raise ValueError(f"Unknown VERIFIER '{mode}' (use 'tavily' or 'gemini_grounding')")
    return {**claim, **result}


def verify_all(claims: list[dict]) -> list[dict]:
    return [verify_claim(c) for c in claims]
