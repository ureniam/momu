# MoMu - Multi-User Colab GPU AI Broker & Android App

[![Open In Colab](https://colab.research.google.com/assets/colab-badge.svg)](https://colab.research.google.com/github/ureniam/momu/blob/main/colab/momu_worker.ipynb)

Turn Google Colab GPU runtimes into private, **multi-user** multimodal AI engines controlled from Web Studio or Android -- with strict per-user `user_id` backend isolation, live HuggingFace **GREEN / RED GPU VRAM compatibility checks**, **Text / Image / Video / Audio** categories, **download ETA & Ready notifications**, and an **OpenAI-compatible API Key Gateway (`/v1`)**.

## Multi-User Isolation
- Every user signs up for their own account (`POST /api/auth/register`) with persistent auto-remember login sessions.
- Every user gets strictly isolated:
  - Colab GPU pairing code & WebSocket worker
  - HuggingFace Access Token
  - OpenAI-compatible `/v1` API keys
  - Uploaded & generated media files
  - Job history & ready notifications
- Admin (`role=admin`) can view aggregate user metadata and remove accounts via `/api/admin/users` without exposing other users' raw HF tokens, API keys, pairing codes, or media contents.

## Components
- `broker/`: FastAPI + SQLite + WebSocket Broker Server (`https://mk.momumo.shop`, deployed on `makima`).
- `colab/`: Pre-configured T4 GPU Colab Worker Notebook (`momu_worker.ipynb`) & Python GPU worker (`momu_worker.py`).
- `android/`: Native Kotlin + Jetpack Compose Android App (`com.momu.app`, v1.2.0).
- `mk-pay/`: Support & crypto donation page (`/support`), branding assets (`logo.png`, `favicon.png`), Binance Pay QR, and public chain/fee sync script (`sync_networks.py`).
- `.github/workflows/build-apk.yml`: Automated GitHub Actions Android APK builder.

## Environment Variables (`broker/.env`)
Never commit secrets to git. Configure credentials via environment variables on your broker host:
```env
MOMU_PUBLIC_URL=https://mk.momumo.shop
MOMU_AUTH_ENABLED=true
MOMU_ALLOW_SIGNUP=true
MOMU_ADMIN_USER=admin
MOMU_ADMIN_PASS=your-strong-password
```
