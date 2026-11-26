from .claude_client import ask
from .util import extract_json

SYSTEM = (
    "You are a rigorous research analyst. Use web search to gather current, "
    "primary-source evidence. Every factual statement must be traceable to a "
    "source URL. Prefer specific numbers, dates and names over vague wording. "
    "Clearly separate facts from your own analysis."
)


def research(topic: str) -> str:
    prompt = (
        f"Research topic: {topic}\n\n"
        "Write a structured markdown report: Executive Summary, Background, "
        "Key Findings, Analysis, Risks/Open Questions, Sources. "
        "Cite sources inline as [n] and list URLs under Sources."
    )
    return ask(prompt, system=SYSTEM, web_search=True)


def extract_claims(report: str) -> list[dict]:
    prompt = (
        "From the report below, list the 8-15 most important verifiable factual "
        "claims (numbers, dates, named events, attributions). Skip opinions.\n"
        'Return ONLY JSON: [{"id": 1, "claim": "...", "cited_source": "url or null"}]\n\n'
        f"REPORT:\n{report}"
    )
    return extract_json(ask(prompt, max_tokens=3000))
