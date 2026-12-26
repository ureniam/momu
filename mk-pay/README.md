# MoMu Support / Crypto Payment Page (`mk-pay`)

Public support and crypto donation page served at `https://mk.momumo.shop/support`, paired with the MoMu logo (`logo.png`), favicon (`favicon.png`), and floating **Buy Me a Coffee** button injected via Nginx `sub_filter`.

## Contents
- `support.html`: Support page with Binance Pay ID (`991271244`) + live QR code generator across 50 coins from `networks.json` (47 coins with live deposit addresses in `addresses.json`, including all 19 USDT chains).
- `addresses.json`: Public deposit addresses and required memos/tags per coin and Binance network code.
- `networks.json`: Cached chain metadata and network withdrawal fee estimates synced from Binance's public capital API (no API key required).
- `sync_networks.py`: Refreshes `networks.json` from `https://www.binance.com/bapi/capital/v1/public/capital/getNetworkCoinAll`.
- `logo.png` & `favicon.png`: Installed MoMu branding assets.
- `qr/`: Pre-rendered QR PNG assets (`btc.png`, `usdt-bep20.png`, `usdt-polygon.png`, `usdt-trc20.png`).

## Daily Network & Fee Sync
```bash
python3 sync_networks.py --out networks.json
```

## Example Nginx Integration
```nginx
location = /logo.png { alias /var/www/mk-momumo/logo.png; access_log off; expires 7d; }
location = /favicon.png { alias /var/www/mk-momumo/favicon.png; access_log off; expires 7d; }
location = /favicon.ico { alias /var/www/mk-momumo/favicon.png; access_log off; expires 7d; }
location = /support { alias /var/www/mk-momumo/support.html; default_type text/html; }
location = /support.html { alias /var/www/mk-momumo/support.html; default_type text/html; }
location = /networks.json { alias /var/www/mk-momumo/networks.json; default_type application/json; add_header Cache-Control "no-cache"; }
location = /addresses.json { alias /var/www/mk-momumo/addresses.json; default_type application/json; add_header Cache-Control "no-cache"; }
location /qr/ { alias /var/www/mk-momumo/qr/; access_log off; expires 7d; }

location / {
    proxy_pass http://<BROKER_HOST>:8095;
    proxy_set_header Accept-Encoding "";
    sub_filter_once off;
    sub_filter '<title>' '<link rel="icon" type="image/png" href="/favicon.png"><title>';
    sub_filter '<div class="chip-icon">M</div>' '<img src="/logo.png" alt="MoMu logo" width="44" height="44" style="border-radius:12px;display:block">';
    sub_filter '<div class="chip-icon" style="width:38px;height:38px;font-size:17px">M</div>' '<img src="/logo.png" alt="MoMu logo" width="38" height="38" style="border-radius:10px;display:block">';
    sub_filter '</body>' '<a href="/support" style="position:fixed;right:18px;bottom:18px;z-index:9999;background:#00e5ff;color:#04222b;font-weight:700;padding:12px 18px;border-radius:999px;text-decoration:none;box-shadow:0 6px 24px rgba(0,229,255,.45);font-family:system-ui,sans-serif">Buy Me a Coffee</a></body>';
}
```
