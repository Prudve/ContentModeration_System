import sys
from pathlib import Path

# Add model directory to sys.path so app modules are discoverable from root
sys.path.insert(0, str(Path(__file__).resolve().parent / "model"))

from app.normalize import normalize_text

print(normalize_text("phr33 1ph0n3"))
