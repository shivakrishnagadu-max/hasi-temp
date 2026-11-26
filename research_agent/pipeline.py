from datetime import datetime
from pathlib import Path

from .claude_client import ask
from .researcher import extract_claims, research
from .verifier import verify_all

ICON = {"supported": "✅", "contradicted": "❌", "unclear": "⚠️"}


def verification_table(results: list[dict]) -> str:
    rows = ["| # | Claim | Gemini verdict | Note |", "|---|---|---|---|"]
    for r in results:
        note = (r.get("correct_info") or r.get("explanation") or "").replace("\n", " ")
        rows.append(f"| {r['id']} | {r['claim']} | {ICON.get(r['verdict'], '?')} {r['verdict']} | {note} |")
    return "\n".join(rows)


def revise(draft: str, results: list[dict]) -> str:
    prompt = (
        "Revise the draft report using the independent fact-check results. "
        "Fix or remove contradicted claims, soften or flag unclear ones, keep "
        "supported ones. Keep the structure and citations. Return only the report.\n\n"
        f"DRAFT:\n{draft}\n\nFACT-CHECK RESULTS (JSON):\n{results}"
    )
    return ask(prompt)


def run(topic: str, out_dir: str = "reports") -> Path:
    print("1/4 Researching with Claude + web search...")
    draft = research(topic)
    print("2/4 Extracting claims...")
    claims = extract_claims(draft)
    print(f"3/4 Verifying {len(claims)} claims with Gemini...")
    results = verify_all(claims)
    print("4/4 Revising report...")
    final = revise(draft, results)

    bad = sum(r["verdict"] == "contradicted" for r in results)
    ok = sum(r["verdict"] == "supported" for r in results)
    report = (
        f"{final}\n\n---\n## Verification Appendix\n"
        f"Checked {len(results)} claims independently with Gemini: {ok} supported, "
        f"{bad} contradicted, {len(results) - ok - bad} unclear.\n\n{verification_table(results)}\n"
    )
    out = Path(out_dir)
    out.mkdir(exist_ok=True)
    slug = "".join(c if c.isalnum() else "-" for c in topic.lower())[:50].strip("-")
    path = out / f"{datetime.now():%Y%m%d-%H%M}-{slug}.md"
    path.write_text(report, encoding="utf-8")
    return path
