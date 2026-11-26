"""Independent fact-check of each claim using Gemini + Google Search grounding."""
from google import genai
from google.genai import types

from .config import GEMINI_MODEL, require
from .util import extract_json

_client = None


def _gemini():
    global _client
    if _client is None:
        _client = genai.Client(api_key=require("GEMINI_API_KEY"))
    return _client


def verify_claim(claim: dict) -> dict:
    prompt = (
        "You are an independent fact-checker. Search the web and judge this claim.\n"
        f"CLAIM: {claim['claim']}\n\n"
        'Return ONLY JSON: {"verdict": "supported|contradicted|unclear", '
        '"explanation": "one or two sentences", "correct_info": "corrected fact or null", '
        '"evidence_urls": ["..."]}'
    )
    resp = _gemini().models.generate_content(
        model=GEMINI_MODEL,
        contents=prompt,
        config=types.GenerateContentConfig(
            tools=[types.Tool(google_search=types.GoogleSearch())], temperature=0
        ),
    )
    try:
        result = extract_json(resp.text or "")
    except Exception:
        result = {"verdict": "unclear", "explanation": "Verifier returned unparseable output.",
                  "correct_info": None, "evidence_urls": []}
    return {**claim, **result}


def verify_all(claims: list[dict]) -> list[dict]:
    return [verify_claim(c) for c in claims]
