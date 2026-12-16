# MoMu - Colab GPU AI Broker & Android App

[![Open In Colab](https://colab.research.google.com/assets/colab-badge.svg)](https://colab.research.google.com/github/ureniam/momu/blob/main/colab/momu_worker.ipynb)

Turn a Google Colab GPU runtime into a personal multimodal AI engine controlled from Android -- with live HuggingFace **GREEN / RED GPU VRAM compatibility checks**, **Text / Image / Video / Audio** categories, **download ETA & Ready notifications**, and an **OpenAI-compatible API Key Gateway (`/v1`)**.

## Components
- `broker/`: FastAPI + SQLite + WebSocket Broker Server (`https://momu.duckdns.org`, deployed on `elaine`).
- `colab/`: Pre-configured T4 GPU Colab Worker Notebook (`momu_worker.ipynb`) & Python GPU worker (`momu_worker.py`).
- `android/`: Native Kotlin + Jetpack Compose Android App (`com.momu.app`).
- `.github/workflows/build-apk.yml`: Automated GitHub Actions Android APK builder.

## Environment Variables (`broker/.env`)
Never commit secrets to git. Configure credentials via environment variables on your broker host:
```env
MOMU_PUBLIC_URL=https://momu.duckdns.org
MOMU_ADMIN_USER=admin
MOMU_ADMIN_PASS=your-strong-password
```
