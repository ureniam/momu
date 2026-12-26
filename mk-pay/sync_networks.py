#!/usr/bin/env python3
"""Refresh networks.json from Binance public capital API (no key needed).

Usage: python3 sync_networks.py [--out networks.json]
Fee shown in UI = withdrawFee (Binance's network withdrawal fee),
used as a network-cost estimate for the sender. Deposit itself is free
on Binance side; sender's own exchange/wallet may charge differently.
"""
import argparse, json, sys, urllib.request
from datetime import datetime, timezone
from pathlib import Path

API = "https://www.binance.com/bapi/capital/v1/public/capital/getNetworkCoinAll"

POPULAR_50 = """BTC ETH USDT BNB USDC XRP SOL ADA DOGE TRX
LINK AVAX DOT POL LTC BCH NEAR UNI ATOM XLM
ETC FIL APT ARB OP INJ SUI SEI TIA PEPE
SHIB WLD RENDER FET IMX HBAR VET ALGO ICP FTM
SAND MANA AXS AAVE THETA EOS TAO XTZ GRT BONK""".split()


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(Path(__file__).with_name("networks.json")))
    args = ap.parse_args()

    req = urllib.request.Request(API, headers={"User-Agent": "Mozilla/5.0 mk-pay-sync"})
    with urllib.request.urlopen(req, timeout=30) as r:
        payload = json.load(r)
    if payload.get("code") != "000000":
        print("Binance API error:", payload.get("code"), payload.get("message"), file=sys.stderr)
        return 1

    by_coin = {c["coin"]: c for c in payload["data"]}
    coins, missing = [], []
    for sym in POPULAR_50:
        c = by_coin.get(sym)
        if not c:
            missing.append(sym)
            continue
        nets = []
        for n in c.get("networkList", []):
            nets.append({
                "network": n["network"],               # key used in addresses.json
                "name": n.get("name", n["network"]),   # e.g. "BNB Smart Chain (BEP20)"
                "depositEnable": bool(n.get("depositEnable")),
                "withdrawFee": n.get("withdrawFee"),   # network cost estimate
                "withdrawMin": n.get("withdrawMin"),
                "minDeposit": n.get("depositDust"),    # deposits below this may be lost
                "isDefault": bool(n.get("isDefault")),
                "busy": bool(n.get("busy")),
                "memoLabel": n.get("label") or "",     # e.g. "MEMO" -> address needs memo/tag
                "minConfirm": n.get("minConfirm"),
            })
        # deposit-enabled first, default network first, then cheapest fee
        def fee(n):
            try: return float(n["withdrawFee"])
            except (TypeError, ValueError): return 1e18
        nets.sort(key=lambda n: (not n["depositEnable"], not n["isDefault"], fee(n)))
        coins.append({"coin": sym, "name": c.get("name", sym),
                      "logo": c.get("logoUrl", ""), "networks": nets})

    out = {"generatedAt": datetime.now(timezone.utc).isoformat(),
           "source": API, "coins": coins}
    Path(args.out).write_text(json.dumps(out, ensure_ascii=False, indent=1))
    print(f"wrote {args.out}: {len(coins)} coins, "
          f"{sum(len(c['networks']) for c in coins)} networks"
          + (f", missing: {missing}" if missing else ""))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
