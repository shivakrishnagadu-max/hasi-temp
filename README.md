# Research Agent with Gemini Fact-Checking

```
topic -> [Claude + web search] draft report
      -> [Claude] extract verifiable claims
      -> [Gemini + Google Search] verify each claim independently
      -> [Claude] revise report using verdicts
      -> reports/<date>-<topic>.md  (with verification appendix)
```

Two different models with two different search backends reduce the chance that
one model's mistake goes unnoticed.

## Setup
```
python -m venv .venv
.venv\Scripts\activate
pip install -r requirements.txt
copy .env.example .env      # add ANTHROPIC_API_KEY and GEMINI_API_KEY
python main.py "impact of solid-state batteries on EVs"
```
Models can be changed via `CLAUDE_MODEL` / `GEMINI_MODEL` in `.env`.
