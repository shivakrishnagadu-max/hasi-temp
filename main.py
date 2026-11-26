import sys

from research_agent.pipeline import run

if __name__ == "__main__":
    if len(sys.argv) < 2:
        raise SystemExit('Usage: python main.py "your research topic"')
    print(f"\nReport saved: {run(' '.join(sys.argv[1:]))}")
