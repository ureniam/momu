#!/usr/bin/env python3
"""
MoMu Colab GPU Worker (Colab GPU AI Broker)
Connects a Google Colab GPU runtime to the MoMu Broker Server over outbound WebSocket.
Supports HuggingFace model downloading with real-time speed/ETA, VRAM telemetry,
and Text / Image / Video / Audio AI models (both standard & uncensored).
"""

import argparse
import asyncio
import gc
import importlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path
from typing import Any, Dict, List, Optional


def ensure_pkg(import_name: str, pip_name: Optional[str] = None) -> None:
    try:
        importlib.import_module(import_name)
    except ImportError:
        pkg = pip_name or import_name
        print(f"[MoMu] Installing {pkg}...", flush=True)
        subprocess.check_call(
            [sys.executable, "-m", "pip", "install", "-q", "--upgrade", pkg]
        )


def ensure_base_deps() -> None:
    ensure_pkg("websockets", "websockets>=14.0")
    ensure_pkg("httpx", "httpx>=0.27.0")
    ensure_pkg("huggingface_hub", "huggingface_hub>=0.26.0")
    ensure_pkg("psutil", "psutil")


ensure_base_deps()

import httpx
import psutil
import websockets
from huggingface_hub import HfApi, snapshot_download


def get_dir_size(path: Path) -> int:
    total = 0
    if not path.exists():
        return 0
    for root, _, files in os.walk(path):
        for fn in files:
            try:
                total += os.path.getsize(os.path.join(root, fn))
            except OSError:
                pass
    return total


def query_gpu_stats() -> Dict[str, Any]:
    stats = {
        "gpu_name": "CPU Only (No GPU Runtime)",
        "gpu_available": False,
        "vram_total_mb": 0,
        "vram_used_mb": 0,
        "vram_free_mb": 0,
    }
    try:
        out = subprocess.check_output(
            [
                "nvidia-smi",
                "--query-gpu=name,memory.total,memory.used,memory.free",
                "--format=csv,noheader,nounits",
            ],
            stderr=subprocess.DEVNULL,
            text=True,
            timeout=5,
        ).strip()
        if out:
            line = out.splitlines()[0]
            parts = [p.strip() for p in line.split(",")]
            if len(parts) >= 4:
                stats["gpu_name"] = parts[0]
                stats["gpu_available"] = True
                stats["vram_total_mb"] = int(float(parts[1]))
                stats["vram_used_mb"] = int(float(parts[2]))
                stats["vram_free_mb"] = int(float(parts[3]))
    except Exception:
        pass

    vm = psutil.virtual_memory()
    disk = shutil.disk_usage("/")
    stats["ram_total_gb"] = round(vm.total / (1024**3), 2)
    stats["ram_used_gb"] = round(vm.used / (1024**3), 2)
    stats["disk_free_gb"] = round(disk.free / (1024**3), 2)
    return stats


class MoMuWorker:
    def __init__(self, broker_url: str, pair_code: str, cache_dir: str = "/content/momu_models"):
        self.broker_url = broker_url.rstrip("/")
        self.pair_code = pair_code.strip()
        self.cache_root = Path(cache_dir if os.path.isdir("/content") else tempfile.gettempdir()) / "momu_models"
        self.cache_root.mkdir(parents=True, exist_ok=True)

        self.model_id: Optional[str] = None
        self.model_category: Optional[str] = None
        self.model_task: Optional[str] = None
        self.model_status: str = "idle"
        self.model_error: Optional[str] = None
        self.use_4bit: bool = True
        self.progress: Dict[str, Any] = {
            "percent": 0.0,
            "downloaded_gb": 0.0,
            "total_gb": 0.0,
            "speed_mbps": 0.0,
            "eta_seconds": -1,
            "phase": "idle",
            "message": "Colab GPU Ready. Pick a GREEN model in MoMu App!",
        }

        self.loaded_obj: Any = None
        self.loaded_tokenizer: Any = None
        self.loaded_processor: Any = None
        self.load_lock = threading.Lock()
        self.ws: Optional[Any] = None

    def build_telemetry(self) -> Dict[str, Any]:
        hw = query_gpu_stats()
        hw.update(
            {
                "model_id": self.model_id,
                "model_category": self.model_category,
                "model_task": self.model_task,
                "model_status": self.model_status,
                "model_error": self.model_error,
                "use_4bit": self.use_4bit,
                "progress": dict(self.progress),
            }
        )
        return hw

    def unload_current(self) -> None:
        self.loaded_obj = None
        self.loaded_tokenizer = None
        self.loaded_processor = None
        self.model_id = None
        self.model_category = None
        self.model_task = None
        self.model_status = "idle"
        self.model_error = None
        self.progress = {
            "percent": 0.0,
            "downloaded_gb": 0.0,
            "total_gb": 0.0,
            "speed_mbps": 0.0,
            "eta_seconds": -1,
            "phase": "idle",
            "message": "VRAM cleared. Ready for next model.",
        }
        gc.collect()
        try:
            import torch
            if torch.cuda.is_available():
                torch.cuda.empty_cache()
        except Exception:
            pass

    def _ensure_ml_deps(self, category: str, task: str, use_4bit: bool) -> None:
        ensure_pkg("transformers", "transformers>=4.49.0")
        ensure_pkg("accelerate", "accelerate>=1.0.0")
        ensure_pkg("sentencepiece", "sentencepiece")
        if use_4bit:
            ensure_pkg("bitsandbytes", "bitsandbytes>=0.44.0")
        if task in ("text2img", "img2img", "text2vid", "img2vid"):
            ensure_pkg("diffusers", "diffusers>=0.32.0")
            ensure_pkg("PIL", "pillow")
        if task in ("text2vid", "img2vid") or category == "video":
            ensure_pkg("imageio", "imageio[ffmpeg]")
            ensure_pkg("cv2", "opencv-python-headless")
        if task == "vision_chat":
            ensure_pkg("PIL", "pillow")
            ensure_pkg("qwen_vl_utils", "qwen-vl-utils")
        if category == "audio":
            ensure_pkg("scipy", "scipy")
            ensure_pkg("soundfile", "soundfile")

    def _load_model_blocking(
        self, repo_id: str, category: str, task: str, use_4bit: bool, hf_token: str
    ) -> None:
        with self.load_lock:
            self.unload_current()
            self.model_id = repo_id
            self.model_category = category
            self.model_task = task
            self.use_4bit = use_4bit
            self.model_status = "downloading"
            self.model_error = None
            token = hf_token.strip() or None

            try:
                self.progress = {
                    "percent": 2.0,
                    "downloaded_gb": 0.0,
                    "total_gb": 0.0,
                    "speed_mbps": 0.0,
                    "eta_seconds": -1,
                    "phase": "preparing",
                    "message": f"Checking dependencies & HuggingFace metadata for {repo_id}...",
                }
                self._ensure_ml_deps(category, task, use_4bit)

                # Smart ignore patterns: avoid downloading duplicate single-file checkpoints
                # when a diffusers repo (model_index.json) also hosts old monolithic .safetensors
                total_bytes = 0
                ignore_pats = ["*.msgpack", "*.h5", "*.ot", "flax_model*", "tf_model*"]
                try:
                    api = HfApi(token=token)
                    info = api.model_info(repo_id, files_metadata=True)
                    fnames = [s.rfilename or "" for s in (info.siblings or [])]
                    has_model_index = "model_index.json" in fnames
                    if has_model_index:
                        # Skip root-level standalone checkpoints (e.g. LTX-Video hosts multiple 10GB+ root checkpoints)
                        for fn in fnames:
                            if "/" not in fn and fn.endswith((".safetensors", ".ckpt", ".pt", ".bin")):
                                ignore_pats.append(fn)
                    for sib in info.siblings or []:
                        fn = sib.rfilename or ""
                        if fn.endswith((".md", ".png", ".jpg", ".gif", ".h5", ".ot", ".msgpack")):
                            continue
                        if fn in ignore_pats:
                            continue
                        if getattr(sib, "size", None):
                            total_bytes += int(sib.size)
                except Exception as e:
                    print(f"[MoMu] Metadata size lookup note: {e}", flush=True)

                total_gb = round(total_bytes / (1024**3), 2) if total_bytes > 0 else 0.0
                safe_name = repo_id.replace("/", "__")
                local_dir = self.cache_root / safe_name
                local_dir.mkdir(parents=True, exist_ok=True)

                done_flag = threading.Event()
                start_ts = time.time()
                start_bytes = get_dir_size(local_dir)

                def monitor_download():
                    while not done_flag.is_set():
                        cur_bytes = get_dir_size(local_dir)
                        elapsed = max(0.5, time.time() - start_ts)
                        delta = max(0, cur_bytes - start_bytes)
                        speed_bps = delta / elapsed
                        speed_mbps = round(speed_bps / (1024 * 1024), 1)
                        dl_gb = round(cur_bytes / (1024**3), 2)
                        if total_bytes > 0:
                            pct = min(92.0, round((cur_bytes / total_bytes) * 90.0, 1))
                            rem = max(0, total_bytes - cur_bytes)
                            eta = int(rem / speed_bps) if speed_bps > 100_000 else -1
                        else:
                            pct = min(85.0, round(5.0 + min(80.0, elapsed * 0.8), 1))
                            eta = -1
                        self.progress = {
                            "percent": max(3.0, pct),
                            "downloaded_gb": dl_gb,
                            "total_gb": total_gb,
                            "speed_mbps": speed_mbps,
                            "eta_seconds": eta,
                            "phase": "downloading",
                            "message": f"Downloading {repo_id} ({dl_gb:.2f} / {total_gb:.2f} GB @ {speed_mbps} MB/s)",
                        }
                        time.sleep(1.2)

                mon_thread = threading.Thread(target=monitor_download, daemon=True)
                mon_thread.start()
                try:
                    print(f"[MoMu] Downloading {repo_id} -> {local_dir}", flush=True)
                    snapshot_download(
                        repo_id=repo_id,
                        local_dir=str(local_dir),
                        token=token,
                        ignore_patterns=ignore_pats,
                    )
                finally:
                    done_flag.set()
                    mon_thread.join(timeout=2)

                # Phase 2: Load weights into GPU VRAM
                self.model_status = "loading"
                final_gb = round(get_dir_size(local_dir) / (1024**3), 2)
                self.progress = {
                    "percent": 94.0,
                    "downloaded_gb": final_gb,
                    "total_gb": max(total_gb, final_gb),
                    "speed_mbps": 0.0,
                    "eta_seconds": 25,
                    "phase": "loading",
                    "message": f"Loading {repo_id} onto Colab GPU VRAM...",
                }

                import torch
                device = "cuda" if torch.cuda.is_available() else "cpu"
                dtype = torch.float16 if device == "cuda" else torch.float32

                if task == "chat":
                    from transformers import AutoModelForCausalLM, AutoTokenizer, BitsAndBytesConfig

                    self.loaded_tokenizer = AutoTokenizer.from_pretrained(str(local_dir), trust_remote_code=True)
                    kwargs: Dict[str, Any] = {"device_map": "auto", "trust_remote_code": True}
                    if use_4bit and device == "cuda":
                        kwargs["quantization_config"] = BitsAndBytesConfig(
                            load_in_4bit=True,
                            bnb_4bit_quant_type="nf4",
                            bnb_4bit_use_double_quant=True,
                            bnb_4bit_compute_dtype=torch.float16,
                        )
                    else:
                        kwargs["torch_dtype"] = dtype
                    self.loaded_obj = AutoModelForCausalLM.from_pretrained(str(local_dir), **kwargs)

                elif task == "vision_chat":
                    from transformers import AutoProcessor, BitsAndBytesConfig

                    self.loaded_processor = AutoProcessor.from_pretrained(str(local_dir), trust_remote_code=True)
                    kwargs = {"device_map": "auto", "trust_remote_code": True}
                    if use_4bit and device == "cuda":
                        kwargs["quantization_config"] = BitsAndBytesConfig(
                            load_in_4bit=True,
                            bnb_4bit_quant_type="nf4",
                            bnb_4bit_use_double_quant=True,
                            bnb_4bit_compute_dtype=torch.float16,
                        )
                    else:
                        kwargs["torch_dtype"] = dtype

                    try:
                        from transformers import AutoModelForImageTextToText
                        self.loaded_obj = AutoModelForImageTextToText.from_pretrained(str(local_dir), **kwargs)
                    except Exception:
                        from transformers import AutoModelForVision2Seq
                        self.loaded_obj = AutoModelForVision2Seq.from_pretrained(str(local_dir), **kwargs)

                elif task in ("text2img", "img2img"):
                    from diffusers import AutoPipelineForText2Image

                    pipe = AutoPipelineForText2Image.from_pretrained(
                        str(local_dir),
                        torch_dtype=dtype,
                        variant="fp16" if (device == "cuda" and any(local_dir.rglob("*fp16*"))) else None,
                    )
                    if hasattr(pipe, "safety_checker"):
                        pipe.safety_checker = None
                    if hasattr(pipe, "upcast_vae"):
                        try:
                            pipe.upcast_vae()
                        except Exception:
                            pass
                    if device == "cuda":
                        try:
                            pipe.enable_model_cpu_offload()
                        except Exception:
                            pipe = pipe.to(device)
                    self.loaded_obj = pipe

                elif task in ("text2vid", "img2vid"):
                    from diffusers import DiffusionPipeline, DPMSolverMultistepScheduler

                    is_ms_t2v = "text-to-video-ms" in (repo_id or "").lower()
                    # ModelScope T2V 1.7B produces noise in fp16 on Turing/T4 GPUs -> force float32!
                    vid_dtype = torch.float32 if is_ms_t2v else dtype
                    pipe = DiffusionPipeline.from_pretrained(str(local_dir), torch_dtype=vid_dtype)
                    if is_ms_t2v:
                        try:
                            pipe.scheduler = DPMSolverMultistepScheduler.from_config(pipe.scheduler.config)
                        except Exception:
                            pass
                    if device == "cuda":
                        try:
                            pipe.enable_model_cpu_offload()
                        except Exception:
                            pipe = pipe.to(device)
                        if hasattr(pipe, "enable_vae_slicing"):
                            pipe.enable_vae_slicing()
                        elif hasattr(pipe, "vae") and hasattr(pipe.vae, "enable_slicing"):
                            pipe.vae.enable_slicing()
                        if not is_ms_t2v and hasattr(pipe, "vae") and hasattr(pipe.vae, "enable_tiling"):
                            pipe.vae.enable_tiling()
                    self.loaded_obj = pipe

                elif task == "stt":
                    from transformers import pipeline as hf_pipeline

                    self.loaded_obj = hf_pipeline(
                        "automatic-speech-recognition",
                        model=str(local_dir),
                        torch_dtype=dtype,
                        device=0 if device == "cuda" else -1,
                    )

                elif task in ("tts", "music"):
                    from transformers import pipeline as hf_pipeline

                    self.loaded_obj = hf_pipeline(
                        "text-to-audio",
                        model=str(local_dir),
                        torch_dtype=dtype if task == "music" else torch.float32,
                        device=0 if device == "cuda" else -1,
                    )
                else:
                    raise ValueError(f"Unsupported task: {task}")

                self.model_status = "ready"
                self.progress = {
                    "percent": 100.0,
                    "downloaded_gb": final_gb,
                    "total_gb": max(total_gb, final_gb),
                    "speed_mbps": 0.0,
                    "eta_seconds": 0,
                    "phase": "ready",
                    "message": f"READY: {repo_id} running on Colab GPU!",
                }
                print(f"[MoMu] READY: {repo_id}", flush=True)

            except Exception as e:
                self.model_status = "error"
                self.model_error = str(e)
                self.progress = {
                    "percent": 0.0,
                    "downloaded_gb": 0.0,
                    "total_gb": 0.0,
                    "speed_mbps": 0.0,
                    "eta_seconds": -1,
                    "phase": "error",
                    "message": f"Load failed: {str(e)[:220]}",
                }
                print(f"[MoMu] ERROR loading {repo_id}: {e}", flush=True)

    def _download_input_media(self, media_url: str, suffix: str = ".bin") -> Path:
        tmp = Path(tempfile.mkstemp(prefix="momu_in_", suffix=suffix)[1])
        with httpx.Client(timeout=120.0, follow_redirects=True) as client:
            r = client.get(media_url, headers={"X-Pair-Code": self.pair_code})
            r.raise_for_status()
            tmp.write_bytes(r.content)
        return tmp

    def _upload_output_media(self, file_path: Path, content_type: str) -> str:
        with httpx.Client(timeout=180.0) as client:
            with file_path.open("rb") as f:
                r = client.post(
                    f"{self.broker_url}/api/media/upload",
                    headers={"X-Pair-Code": self.pair_code},
                    files={"file": (file_path.name, f, content_type)},
                )
            r.raise_for_status()
            return r.json()["media_id"]

    def _extract_video_frames(self, video_path: Path, max_frames: int = 8) -> List[Any]:
        import cv2
        from PIL import Image

        cap = cv2.VideoCapture(str(video_path))
        total = int(cap.get(cv2.CAP_PROP_FRAME_COUNT) or 0)
        frames = []
        if total > 0:
            idxs = [int(i * (total - 1) / max(1, max_frames - 1)) for i in range(min(max_frames, total))]
            for idx in idxs:
                cap.set(cv2.CAP_PROP_POS_FRAMES, idx)
                ok, frame = cap.read()
                if ok:
                    rgb = cv2.cvtColor(frame, cv2.COLOR_BGR2RGB)
                    frames.append(Image.fromarray(rgb))
        else:
            while len(frames) < max_frames:
                ok, frame = cap.read()
                if not ok:
                    break
                rgb = cv2.cvtColor(frame, cv2.COLOR_BGR2RGB)
                frames.append(Image.fromarray(rgb))
        cap.release()
        return frames

    def _run_job_blocking(self, job_type: str, params: Dict[str, Any]) -> Dict[str, Any]:
        t0 = time.time()
        try:
            import torch

            task = self.model_task or job_type
            prompt = str(params.get("prompt") or "")
            media_url = params.get("media_url")
            media_type = params.get("media_type")

            if task == "chat":
                messages = params.get("messages") or []
                if not messages:
                    sys_p = params.get("system_prompt")
                    if sys_p:
                        messages.append({"role": "system", "content": sys_p})
                    messages.append({"role": "user", "content": prompt})

                tok = self.loaded_tokenizer
                if hasattr(tok, "apply_chat_template") and tok.chat_template:
                    text_in = tok.apply_chat_template(messages, tokenize=False, add_generation_prompt=True)
                else:
                    text_in = "\n".join(f"{m['role']}: {m['content']}" for m in messages) + "\nassistant:"

                inputs = tok(text_in, return_tensors="pt").to(self.loaded_obj.device)
                max_new = int(params.get("max_tokens", 512) or 512)
                temp = float(params.get("temperature", 0.7) or 0.7)
                with torch.inference_mode():
                    out_ids = self.loaded_obj.generate(
                        **inputs,
                        max_new_tokens=max_new,
                        do_sample=temp > 0.05,
                        temperature=max(0.05, temp),
                        pad_token_id=tok.eos_token_id,
                    )
                gen_ids = out_ids[0][inputs["input_ids"].shape[-1]:]
                reply = tok.decode(gen_ids, skip_special_tokens=True).strip()
                return {"ok": True, "text": reply, "elapsed_sec": round(time.time() - t0, 2)}

            elif task == "vision_chat":
                from PIL import Image

                proc = self.loaded_processor
                images: List[Any] = []
                tmp_in: Optional[Path] = None
                try:
                    if media_url:
                        ext = ".mp4" if media_type == "video" else ".jpg"
                        tmp_in = self._download_input_media(media_url, suffix=ext)
                        if media_type == "video":
                            images = self._extract_video_frames(tmp_in, max_frames=8)
                        else:
                            images = [Image.open(tmp_in).convert("RGB")]

                    content_blocks: List[Dict[str, Any]] = []
                    for _ in images:
                        content_blocks.append({"type": "image"})
                    content_blocks.append({"type": "text", "text": prompt or "Describe this in detail."})
                    messages = [{"role": "user", "content": content_blocks}]

                    text_prompt = proc.apply_chat_template(messages, tokenize=False, add_generation_prompt=True)
                    if images:
                        inputs = proc(text=[text_prompt], images=images, padding=True, return_tensors="pt")
                    else:
                        inputs = proc(text=[text_prompt], padding=True, return_tensors="pt")
                    inputs = {k: v.to(self.loaded_obj.device) for k, v in inputs.items()}

                    with torch.inference_mode():
                        out_ids = self.loaded_obj.generate(
                            **inputs,
                            max_new_tokens=int(params.get("max_tokens", 512) or 512),
                        )
                    gen_ids = out_ids[0][inputs["input_ids"].shape[-1]:]
                    reply = proc.batch_decode([gen_ids], skip_special_tokens=True)[0].strip()
                    return {"ok": True, "text": reply, "elapsed_sec": round(time.time() - t0, 2)}
                finally:
                    if tmp_in and tmp_in.exists():
                        tmp_in.unlink(missing_ok=True)

            elif task in ("text2img", "img2img"):
                steps = int(params.get("steps", 20) or 20)
                if "turbo" in (self.model_id or "").lower() or "schnell" in (self.model_id or "").lower():
                    steps = min(steps, 4)
                width = int(params.get("width", 512) or 512)
                height = int(params.get("height", 512) or 512)
                kwargs: Dict[str, Any] = {
                    "prompt": prompt,
                    "num_inference_steps": steps,
                    "width": width,
                    "height": height,
                }
                neg = params.get("negative_prompt")
                if neg:
                    kwargs["negative_prompt"] = neg
                if "turbo" in (self.model_id or "").lower():
                    kwargs["guidance_scale"] = 0.0

                with torch.inference_mode():
                    result = self.loaded_obj(**kwargs)
                img = result.images[0]
                out_file = Path(tempfile.mkstemp(prefix="momu_img_", suffix=".png")[1])
                try:
                    img.save(out_file, format="PNG")
                    mid = self._upload_output_media(out_file, "image/png")
                    return {
                        "ok": True,
                        "text": f"Image generated in {time.time() - t0:.1f}s ({width}x{height})",
                        "media_id": mid,
                        "media_type": "image",
                        "elapsed_sec": round(time.time() - t0, 2),
                    }
                finally:
                    out_file.unlink(missing_ok=True)

            elif task in ("text2vid", "img2vid"):
                from diffusers.utils import export_to_video

                is_ms_t2v = "text-to-video-ms" in (self.model_id or "").lower()
                raw_steps = int(params.get("steps", 50 if is_ms_t2v else 25) or (50 if is_ms_t2v else 25))
                if is_ms_t2v:
                    # ModelScope T2V 1.7B breaks above 256x256 or with too-low steps/guidance
                    steps = max(40, min(raw_steps if raw_steps > 25 else 50, 60))
                    num_frames = max(16, min(32, int(params.get("duration_sec", 3) or 3) * 8))
                    vid_kwargs: Dict[str, Any] = {
                        "prompt": prompt,
                        "num_inference_steps": steps,
                        "num_frames": num_frames,
                        "height": 256,
                        "width": 256,
                        "guidance_scale": 9.0,
                    }
                    neg = params.get("negative_prompt")
                    if neg:
                        vid_kwargs["negative_prompt"] = neg
                else:
                    steps = max(10, min(raw_steps, 60))
                    num_frames = max(16, min(49, int(params.get("duration_sec", 3) or 3) * 8))
                    vid_kwargs = {
                        "prompt": prompt,
                        "num_inference_steps": steps,
                        "num_frames": num_frames,
                    }

                with torch.inference_mode():
                    res = self.loaded_obj(**vid_kwargs)
                frames = res.frames[0]
                raw_mp4 = Path(tempfile.mkstemp(prefix="momu_vid_raw_", suffix=".mp4")[1])
                out_file = Path(tempfile.mkstemp(prefix="momu_vid_", suffix=".mp4")[1])
                try:
                    export_to_video(frames, str(raw_mp4), fps=8)
                    # Re-encode to universal H.264 yuv420p for smooth web & Android ExoPlayer playback
                    ff = subprocess.run(
                        [
                            "ffmpeg", "-y", "-i", str(raw_mp4),
                            "-c:v", "libx264", "-pix_fmt", "yuv420p",
                            "-movflags", "+faststart", str(out_file),
                        ],
                        stdout=subprocess.DEVNULL,
                        stderr=subprocess.DEVNULL,
                    )
                    upload_path = out_file if (ff.returncode == 0 and out_file.exists() and out_file.stat().st_size > 0) else raw_mp4
                    mid = self._upload_output_media(upload_path, "video/mp4")
                    meta_info = f"256x256 fp32, {steps} steps, cfg 9" if is_ms_t2v else f"{steps} steps"
                    return {
                        "ok": True,
                        "text": f"Video generated in {time.time() - t0:.1f}s ({num_frames} frames, {meta_info})",
                        "media_id": mid,
                        "media_type": "video",
                        "elapsed_sec": round(time.time() - t0, 2),
                    }
                finally:
                    raw_mp4.unlink(missing_ok=True)
                    out_file.unlink(missing_ok=True)

            elif task == "stt":
                if not media_url:
                    return {"ok": False, "error": "Please attach an audio file for transcription"}
                tmp_in = self._download_input_media(media_url, suffix=".wav")
                try:
                    res = self.loaded_obj(str(tmp_in))
                    text = res.get("text", "") if isinstance(res, dict) else str(res)
                    return {"ok": True, "text": text.strip(), "elapsed_sec": round(time.time() - t0, 2)}
                finally:
                    tmp_in.unlink(missing_ok=True)

            elif task in ("tts", "music"):
                import numpy as np
                import scipy.io.wavfile as wavfile

                gen_kwargs: Dict[str, Any] = {}
                if task == "music":
                    dur = max(2, min(15, int(params.get("duration_sec", 6) or 6)))
                    gen_kwargs["forward_params"] = {"do_sample": True, "max_new_tokens": dur * 50}
                res = self.loaded_obj(prompt, **gen_kwargs)
                audio = res["audio"]
                sr = int(res["sampling_rate"])
                arr = np.asarray(audio)
                if arr.ndim > 1:
                    arr = arr.squeeze()
                arr = np.clip(arr, -1.0, 1.0)
                pcm = (arr * 32767.0).astype(np.int16)
                out_file = Path(tempfile.mkstemp(prefix="momu_aud_", suffix=".wav")[1])
                try:
                    wavfile.write(str(out_file), sr, pcm)
                    mid = self._upload_output_media(out_file, "audio/wav")
                    return {
                        "ok": True,
                        "text": f"Audio generated in {time.time() - t0:.1f}s ({sr} Hz)",
                        "media_id": mid,
                        "media_type": "audio",
                        "elapsed_sec": round(time.time() - t0, 2),
                    }
                finally:
                    out_file.unlink(missing_ok=True)

            return {"ok": False, "error": f"Unknown task: {task}"}
        except Exception as e:
            return {"ok": False, "error": str(e), "elapsed_sec": round(time.time() - t0, 2)}

    async def run_forever(self) -> None:
        ws_base = self.broker_url.replace("https://", "wss://").replace("http://", "ws://")
        ws_url = f"{ws_base}/ws/worker?code={self.pair_code}"

        hw = query_gpu_stats()
        print("==================================================", flush=True)
        print("  MoMu Colab GPU Worker Connected Mode", flush=True)
        print(f"  GPU   : {hw['gpu_name']} ({hw['vram_total_mb']} MB VRAM)", flush=True)
        print(f"  RAM   : {hw['ram_total_gb']} GB | Disk Free: {hw['disk_free_gb']} GB", flush=True)
        print(f"  Broker: {self.broker_url}", flush=True)
        print("==================================================", flush=True)
        if not hw["gpu_available"]:
            print("WARNING: No CUDA GPU detected! In Colab, go to Runtime -> Change runtime type -> T4 GPU!", flush=True)

        backoff = 2
        while True:
            try:
                async with websockets.connect(ws_url, ping_interval=20, ping_timeout=20, max_size=20 * 1024 * 1024) as ws:
                    self.ws = ws
                    backoff = 2
                    print("[MoMu] Connected to Broker! Open your MoMu Android App now.", flush=True)

                    async def telemetry_loop():
                        tick = 0
                        while True:
                            telem = self.build_telemetry()
                            await ws.send(json.dumps({"type": "telemetry", "data": telem}))
                            tick += 1
                            # Print periodic keepalive status every 60s so Colab cell stays visibly active
                            if tick % 30 == 0:
                                ts = time.strftime("%H:%M:%S")
                                print(
                                    f"[MoMu {ts}] Alive | {telem.get('gpu_name')} | "
                                    f"VRAM {telem.get('vram_used_mb')}/{telem.get('vram_total_mb')} MB | "
                                    f"Model: {telem.get('model_id') or 'idle'} ({telem.get('model_status')})",
                                    flush=True,
                                )
                            await asyncio.sleep(2.0)

                    t_task = asyncio.create_task(telemetry_loop())
                    try:
                        async for raw in ws:
                            msg = json.loads(raw)
                            mtype = msg.get("type")

                            if mtype == "load_model":
                                repo_id = msg.get("repo_id", "")
                                category = msg.get("category", "text")
                                task = msg.get("task", "chat")
                                use_4bit = bool(msg.get("use_4bit", True))
                                hf_token = msg.get("hf_token", "")
                                threading.Thread(
                                    target=self._load_model_blocking,
                                    args=(repo_id, category, task, use_4bit, hf_token),
                                    daemon=True,
                                ).start()

                            elif mtype == "unload_model":
                                threading.Thread(target=self.unload_current, daemon=True).start()

                            elif mtype == "run_job":
                                job_id = msg.get("job_id")
                                job_type = msg.get("job_type", "chat")
                                params = msg.get("params") or {}

                                async def exec_and_reply(jid=job_id, jt=job_type, prm=params):
                                    res = await asyncio.to_thread(self._run_job_blocking, jt, prm)
                                    res["type"] = "job_result"
                                    res["job_id"] = jid
                                    await ws.send(json.dumps(res))

                                asyncio.create_task(exec_and_reply())
                    finally:
                        t_task.cancel()
            except Exception as e:
                print(f"[MoMu] Connection dropped ({e}). Reconnecting in {backoff}s...", flush=True)
                await asyncio.sleep(backoff)
                backoff = min(20, backoff * 2)


def main():
    parser = argparse.ArgumentParser(description="MoMu Colab GPU Worker")
    parser.add_argument("--broker", default=os.environ.get("MOMU_BROKER_URL", "https://momu.duckdns.org"))
    parser.add_argument("--code", required=True, help="Pairing code from MoMu Android App")
    args = parser.parse_args()

    worker = MoMuWorker(broker_url=args.broker, pair_code=args.code)
    asyncio.run(worker.run_forever())


if __name__ == "__main__":
    main()
