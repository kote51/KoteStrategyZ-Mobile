#!/usr/bin/env python3
from pathlib import Path
p=(Path(__file__).resolve().parents[1]/"scripts/apply-premium-ui.py").read_text(encoding="utf-8")
for key in ("status_button","status_text","proxy_address","awg_button","diagnostics_button","support_author_button","KszPremiumMotion.apply","DecelerateInterpolator","setStartDelay(index * 65L)"):
    if key not in p: raise SystemExit("Premium UI contract missing: "+key)
print("KSZ premium UI contract OK")
