import json
import re


def extract_json(text: str):
    """Pull the first JSON object/array out of an LLM reply (handles ``` fences)."""
    text = re.sub(r"```(?:json)?", "", text)
    match = re.search(r"(\{.*\}|\[.*\])", text, re.DOTALL)
    if not match:
        raise ValueError(f"No JSON found in: {text[:200]}")
    return json.loads(match.group(1))
