"""Thin wrapper around the Anthropic Messages API with the server-side web search tool."""
import anthropic

from .config import CLAUDE_MODEL, require

_client = None


def client() -> anthropic.Anthropic:
    global _client
    if _client is None:
        _client = anthropic.Anthropic(api_key=require("ANTHROPIC_API_KEY"))
    return _client


def ask(prompt: str, system: str = "", web_search: bool = False, max_tokens: int = 8000) -> str:
    kwargs = {}
    if web_search:
        kwargs["tools"] = [{"type": "web_search_20250305", "name": "web_search", "max_uses": 8}]
    if system:
        kwargs["system"] = system
    messages = [{"role": "user", "content": prompt}]
    texts = []
    for _ in range(5):  # server tools may return pause_turn; resume until done
        resp = client().messages.create(
            model=CLAUDE_MODEL, max_tokens=max_tokens, messages=messages, **kwargs
        )
        texts += [b.text for b in resp.content if b.type == "text"]
        if resp.stop_reason != "pause_turn":
            break
        messages.append({"role": "assistant", "content": resp.content})
    return "".join(texts).strip()
