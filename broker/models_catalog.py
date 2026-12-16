import re
from typing import Any, Dict, List, Optional
import httpx

# Curated starter models across Text, Image, Video, and Audio (both standard & uncensored).
# Sizes include both 4-bit quantized and FP16 VRAM estimates so the GPU Fit Engine
# accurately marks models GREEN (runs on connected GPU) vs RED (too big for connected GPU).
CURATED_MODELS: List[Dict[str, Any]] = [
    # ==================== TEXT ====================
    {
        "repo_id": "Qwen/Qwen2.5-3B-Instruct",
        "name": "Qwen 2.5 3B Instruct",
        "category": "text",
        "task": "chat",
        "uncensored": False,
        "gated": False,
        "params_b": 3.1,
        "vram_4bit_gb": 2.8,
        "vram_fp16_gb": 7.2,
        "disk_gb": 6.2,
        "supports_4bit": True,
        "description": "Ultra-fast multilingual chat & coding model. Loads in under 1 min on T4.",
    },
    {
        "repo_id": "Qwen/Qwen2.5-7B-Instruct",
        "name": "Qwen 2.5 7B Instruct",
        "category": "text",
        "task": "chat",
        "uncensored": False,
        "gated": False,
        "params_b": 7.6,
        "vram_4bit_gb": 5.6,
        "vram_fp16_gb": 16.5,
        "disk_gb": 15.2,
        "supports_4bit": True,
        "description": "Strong all-round assistant & Banglish/English chat model. Smooth in 4-bit on T4.",
    },
    {
        "repo_id": "cognitivecomputations/Dolphin3.0-Llama3.1-8B",
        "name": "Dolphin 3.0 Llama 3.1 8B",
        "category": "text",
        "task": "chat",
        "uncensored": True,
        "gated": False,
        "params_b": 8.0,
        "vram_4bit_gb": 6.0,
        "vram_fp16_gb": 17.5,
        "disk_gb": 16.1,
        "supports_4bit": True,
        "description": "Uncensored general-purpose Llama 3.1 8B fine-tune. Fits cleanly in 4-bit on T4.",
    },
    {
        "repo_id": "mlabonne/NeuralDaredevil-8B-abliterated",
        "name": "NeuralDaredevil 8B Abliterated",
        "category": "text",
        "task": "chat",
        "uncensored": True,
        "gated": False,
        "params_b": 8.0,
        "vram_4bit_gb": 6.0,
        "vram_fp16_gb": 17.5,
        "disk_gb": 16.0,
        "supports_4bit": True,
        "description": "Uncensored abliterated 8B model with zero refusal behavior. Great on T4 4-bit.",
    },
    {
        "repo_id": "Qwen/Qwen2.5-14B-Instruct",
        "name": "Qwen 2.5 14B Instruct",
        "category": "text",
        "task": "chat",
        "uncensored": False,
        "gated": False,
        "params_b": 14.7,
        "vram_4bit_gb": 10.2,
        "vram_fp16_gb": 31.0,
        "disk_gb": 29.5,
        "supports_4bit": True,
        "description": "High-intelligence 14B reasoning model. Fits T4 in 4-bit (~10.2 GB VRAM).",
    },
    {
        "repo_id": "Qwen/Qwen2.5-32B-Instruct",
        "name": "Qwen 2.5 32B Instruct",
        "category": "text",
        "task": "chat",
        "uncensored": False,
        "gated": False,
        "params_b": 32.5,
        "vram_4bit_gb": 21.5,
        "vram_fp16_gb": 66.0,
        "disk_gb": 64.0,
        "supports_4bit": True,
        "description": "Heavyweight 32B model. Requires L4 (24 GB) or A100 (40+ GB) -- too big for T4.",
    },
    {
        "repo_id": "meta-llama/Llama-3.3-70B-Instruct",
        "name": "Llama 3.3 70B Instruct",
        "category": "text",
        "task": "chat",
        "uncensored": False,
        "gated": True,
        "params_b": 70.6,
        "vram_4bit_gb": 43.0,
        "vram_fp16_gb": 142.0,
        "disk_gb": 140.0,
        "supports_4bit": True,
        "description": "Flagship 70B model. Requires A100 80GB -- will show RED on free T4 15GB.",
    },

    # ==================== IMAGE ====================
    {
        "repo_id": "Qwen/Qwen2.5-VL-7B-Instruct",
        "name": "Qwen 2.5 VL 7B (Photo & Video Vision)",
        "category": "image",
        "task": "vision_chat",
        "uncensored": False,
        "gated": False,
        "params_b": 8.3,
        "vram_4bit_gb": 6.8,
        "vram_fp16_gb": 18.0,
        "disk_gb": 16.5,
        "supports_4bit": True,
        "description": "Upload any Photo or Video and chat/analyze/OCR with AI. Smooth in 4-bit on T4.",
    },
    {
        "repo_id": "stabilityai/sdxl-turbo",
        "name": "SDXL Turbo (Fast Text-to-Image)",
        "category": "image",
        "task": "text2img",
        "uncensored": True,
        "gated": False,
        "params_b": 3.5,
        "vram_4bit_gb": 6.8,
        "vram_fp16_gb": 7.2,
        "disk_gb": 7.0,
        "supports_4bit": False,
        "description": "Generates images in 1-4 steps (~2 sec on T4). Unfiltered local generation.",
    },
    {
        "repo_id": "Lykon/dreamshaper-8",
        "name": "DreamShaper 8 (Photoreal & Anime)",
        "category": "image",
        "task": "text2img",
        "uncensored": True,
        "gated": False,
        "params_b": 1.1,
        "vram_4bit_gb": 3.8,
        "vram_fp16_gb": 4.2,
        "disk_gb": 4.5,
        "supports_4bit": False,
        "description": "Lightweight uncensored SD 1.5 checkpoint for Text-to-Image and Photo-to-Photo.",
    },
    {
        "repo_id": "stabilityai/stable-diffusion-xl-base-1.0",
        "name": "Stable Diffusion XL 1.0",
        "category": "image",
        "task": "text2img",
        "uncensored": True,
        "gated": False,
        "params_b": 3.5,
        "vram_4bit_gb": 7.6,
        "vram_fp16_gb": 8.2,
        "disk_gb": 7.5,
        "supports_4bit": False,
        "description": "High-resolution 1024x1024 image generator. Runs comfortably on T4.",
    },
    {
        "repo_id": "black-forest-labs/FLUX.1-schnell",
        "name": "FLUX.1 Schnell (12B)",
        "category": "image",
        "task": "text2img",
        "uncensored": True,
        "gated": False,
        "params_b": 12.0,
        "vram_4bit_gb": 11.5,
        "vram_fp16_gb": 24.5,
        "disk_gb": 24.0,
        "supports_4bit": True,
        "description": "Top-tier image quality. Fits T4 only with CPU offload/4-bit; RED in FP16.",
    },
    {
        "repo_id": "black-forest-labs/FLUX.1-dev",
        "name": "FLUX.1 Dev (12B Gated)",
        "category": "image",
        "task": "text2img",
        "uncensored": True,
        "gated": True,
        "params_b": 12.0,
        "vram_4bit_gb": 16.5,
        "vram_fp16_gb": 26.0,
        "disk_gb": 25.0,
        "supports_4bit": True,
        "description": "Pro-grade FLUX.1 Dev (requires HF token + 24GB L4/A100 GPU).",
    },

    # ==================== VIDEO ====================
    {
        "repo_id": "Qwen/Qwen2.5-VL-3B-Instruct",
        "name": "Qwen 2.5 VL 3B (Fast Video & Photo AI)",
        "category": "video",
        "task": "vision_chat",
        "uncensored": False,
        "gated": False,
        "params_b": 3.7,
        "vram_4bit_gb": 3.6,
        "vram_fp16_gb": 8.4,
        "disk_gb": 7.5,
        "supports_4bit": True,
        "description": "Fast Video & Photo understanding model. Upload clips and ask anything.",
    },
    {
        "repo_id": "damo-vilab/text-to-video-ms-1.7b",
        "name": "ModelScope Text-to-Video 1.7B",
        "category": "video",
        "task": "text2vid",
        "uncensored": True,
        "gated": False,
        "params_b": 1.7,
        "vram_4bit_gb": 6.5,
        "vram_fp16_gb": 7.0,
        "disk_gb": 7.0,
        "supports_4bit": False,
        "description": "Lightweight Text-to-Video generator that runs cleanly on free Colab T4.",
    },
    {
        "repo_id": "Wan-AI/Wan2.1-T2V-1.3B-Diffusers",
        "name": "Wan 2.1 Text-to-Video 1.3B",
        "category": "video",
        "task": "text2vid",
        "uncensored": True,
        "gated": False,
        "params_b": 1.3,
        "vram_4bit_gb": 8.8,
        "vram_fp16_gb": 9.5,
        "disk_gb": 10.5,
        "supports_4bit": False,
        "description": "Modern high-quality 480p AI video generator with CPU offload on T4.",
    },
    {
        "repo_id": "Lightricks/LTX-Video",
        "name": "LTX-Video 2B (Text/Image to Video)",
        "category": "video",
        "task": "text2vid",
        "uncensored": True,
        "gated": False,
        "params_b": 2.0,
        "vram_4bit_gb": 10.2,
        "vram_fp16_gb": 11.2,
        "disk_gb": 12.0,
        "supports_4bit": False,
        "description": "Fast DiT video generation model supporting text-to-video & image-to-video.",
    },
    {
        "repo_id": "THUDM/CogVideoX-5b",
        "name": "CogVideoX 5B",
        "category": "video",
        "task": "text2vid",
        "uncensored": True,
        "gated": False,
        "params_b": 5.0,
        "vram_4bit_gb": 18.5,
        "vram_fp16_gb": 24.0,
        "disk_gb": 22.0,
        "supports_4bit": True,
        "description": "High-detail 5B video generator. Needs 24 GB+ VRAM -- shows RED on T4.",
    },
    {
        "repo_id": "Wan-AI/Wan2.1-T2V-14B-Diffusers",
        "name": "Wan 2.1 Text-to-Video 14B",
        "category": "video",
        "task": "text2vid",
        "uncensored": True,
        "gated": False,
        "params_b": 14.0,
        "vram_4bit_gb": 28.0,
        "vram_fp16_gb": 38.0,
        "disk_gb": 36.0,
        "supports_4bit": True,
        "description": "Cinema-grade 14B video model. Requires A100 40GB/80GB -- RED on free T4.",
    },

    # ==================== AUDIO ====================
    {
        "repo_id": "openai/whisper-large-v3-turbo",
        "name": "Whisper Large v3 Turbo (STT)",
        "category": "audio",
        "task": "stt",
        "uncensored": True,
        "gated": False,
        "params_b": 0.8,
        "vram_4bit_gb": 2.6,
        "vram_fp16_gb": 2.9,
        "disk_gb": 1.7,
        "supports_4bit": False,
        "description": "Ultra-accurate multilingual Speech-to-Text (Bangla/English). Super fast on T4.",
    },
    {
        "repo_id": "facebook/musicgen-small",
        "name": "MusicGen Small (Text-to-Music)",
        "category": "audio",
        "task": "music",
        "uncensored": True,
        "gated": False,
        "params_b": 0.3,
        "vram_4bit_gb": 2.4,
        "vram_fp16_gb": 2.8,
        "disk_gb": 2.2,
        "supports_4bit": False,
        "description": "Generate custom background music & beats from text prompts on T4.",
    },
    {
        "repo_id": "suno/bark-small",
        "name": "Bark Small (TTS + SFX)",
        "category": "audio",
        "task": "tts",
        "uncensored": True,
        "gated": False,
        "params_b": 0.4,
        "vram_4bit_gb": 2.8,
        "vram_fp16_gb": 3.2,
        "disk_gb": 2.5,
        "supports_4bit": False,
        "description": "Realistic Text-to-Speech with laughter, pauses, and sound effects.",
    },
    {
        "repo_id": "facebook/musicgen-medium",
        "name": "MusicGen Medium (1.5B)",
        "category": "audio",
        "task": "music",
        "uncensored": True,
        "gated": False,
        "params_b": 1.5,
        "vram_4bit_gb": 6.2,
        "vram_fp16_gb": 6.8,
        "disk_gb": 6.5,
        "supports_4bit": False,
        "description": "Richer 1.5B stereo music generator. Runs smoothly on T4.",
    },
    {
        "repo_id": "facebook/musicgen-large",
        "name": "MusicGen Large (3.3B FP32)",
        "category": "audio",
        "task": "music",
        "uncensored": True,
        "gated": False,
        "params_b": 3.3,
        "vram_4bit_gb": 16.5,
        "vram_fp16_gb": 18.0,
        "disk_gb": 14.0,
        "supports_4bit": False,
        "description": "Full studio 3.3B MusicGen. Exceeds free 15 GB T4 headroom -- RED on T4.",
    },
]


def evaluate_gpu_fit(
    model: Dict[str, Any],
    gpu_vram_gb: float,
    disk_free_gb: Optional[float] = None,
    use_4bit: bool = True,
) -> Dict[str, Any]:
    """Compute GREEN (compatible=True) vs RED (compatible=False) status for the connected GPU."""
    supports_4bit = bool(model.get("supports_4bit", True))
    required_vram = float(
        model.get("vram_4bit_gb") if (use_4bit and supports_4bit) else model.get("vram_fp16_gb", 6.0)
    )
    disk_needed = float(model.get("disk_gb", required_vram * 1.4))

    # Leave ~1.2 GB safety headroom on GPU for CUDA context + activations
    usable_vram = max(0.0, gpu_vram_gb - 1.2)
    fits_vram = required_vram <= usable_vram
    fits_disk = True if (disk_free_gb is None or disk_free_gb <= 0) else (disk_needed <= disk_free_gb - 3.0)
    compatible = fits_vram and fits_disk

    if compatible:
        mode_tag = "4-bit" if (use_4bit and supports_4bit) else "FP16"
        reason = f"Fits GPU (~{required_vram:.1f} GB / {gpu_vram_gb:.1f} GB, {mode_tag})"
    elif not fits_vram:
        reason = f"Too big for GPU (Needs ~{required_vram:.1f} GB, GPU has {gpu_vram_gb:.1f} GB)"
    else:
        reason = f"Low disk space (Needs ~{disk_needed:.1f} GB, Disk free {disk_free_gb:.1f} GB)"

    out = dict(model)
    out["required_vram_gb"] = round(required_vram, 1)
    out["gpu_vram_gb"] = round(gpu_vram_gb, 1)
    out["compatible"] = compatible
    out["fit_status"] = "green" if compatible else "red"
    out["fit_reason"] = reason
    return out


def _infer_category_and_task(pipeline_tag: str, tags: List[str], repo_id: str) -> tuple[str, str]:
    pt = (pipeline_tag or "").lower()
    low = (repo_id + " " + " ".join(tags)).lower()

    if pt in ("text-to-video", "image-to-video", "video-text-to-text") or any(
        k in low for k in ("t2v", "i2v", "text-to-video", "cogvideo", "wan2", "ltx-video", "mochi", "hunyuanvideo")
    ):
        task = "vision_chat" if "vl" in low or pt == "video-text-to-text" else "text2vid"
        return "video", task

    if pt in ("automatic-speech-recognition", "text-to-speech", "text-to-audio", "audio-to-audio") or any(
        k in low for k in ("whisper", "musicgen", "bark", "kokoro", "parler-tts", "xtts", "audio")
    ):
        if "whisper" in low or "asr" in low or pt == "automatic-speech-recognition":
            return "audio", "stt"
        if "music" in low or pt == "text-to-audio":
            return "audio", "music"
        return "audio", "tts"

    if pt in ("text-to-image", "image-to-image", "image-text-to-text", "visual-question-answering") or any(
        k in low for k in ("stable-diffusion", "sdxl", "flux", "diffusers", "-vl-", "llava", "pixtral", "internvl")
    ):
        if pt in ("image-text-to-text", "visual-question-answering") or any(k in low for k in ("-vl-", "llava", "internvl")):
            return "image", "vision_chat"
        return "image", "text2img"

    return "text", "chat"


def _estimate_params_b(item: Dict[str, Any]) -> float:
    safetensors = item.get("safetensors") or {}
    total = safetensors.get("total")
    if isinstance(total, (int, float)) and total > 0:
        return round(total / 1e9, 2)

    # Parse from model ID like "7B", "8B", "14B", "70B", "1.5B", "0.5B", "32b", "500M"
    rid = item.get("id", "")
    m = re.search(r"(?:^|[-_/.])(\d+(?:\.\d+)?)\s*([bBmM])(?:$|[-_/.])", rid)
    if m:
        val = float(m.group(1))
        unit = m.group(2).lower()
        return round(val / 1000.0, 2) if unit == "m" else round(val, 2)

    # Fallback based on pipeline tag
    pt = (item.get("pipeline_tag") or "").lower()
    if "video" in pt:
        return 4.0
    if "image" in pt:
        return 3.5
    if "audio" in pt or "speech" in pt:
        return 1.0
    return 7.0


def _hf_item_to_model(item: Dict[str, Any], forced_category: Optional[str] = None) -> Dict[str, Any]:
    repo_id = item.get("id") or item.get("modelId") or ""
    tags = [str(t) for t in (item.get("tags") or [])]
    pt = str(item.get("pipeline_tag") or "")
    cat, task = _infer_category_and_task(pt, tags, repo_id)
    if forced_category in ("text", "image", "video", "audio"):
        cat = forced_category

    params_b = _estimate_params_b(item)
    low = (repo_id + " " + " ".join(tags)).lower()
    uncensored = any(
        k in low
        for k in ("uncensored", "abliterated", "dolphin", "nsfw", "unfiltered", "hermes", "mythomax", "dreamshaper")
    ) or (task in ("text2img", "text2vid", "stt", "tts", "music"))

    supports_4bit = cat in ("text", "image") and task in ("chat", "vision_chat") or params_b >= 6.0
    if task in ("text2img", "text2vid"):
        vram_fp16 = max(3.5, round(params_b * 2.1 + 1.5, 1))
        vram_4bit = max(3.2, round(params_b * 1.15 + 2.2, 1)) if supports_4bit else vram_fp16
    elif cat == "audio":
        vram_fp16 = max(1.8, round(params_b * 2.4 + 1.2, 1))
        vram_4bit = vram_fp16
    else:
        vram_fp16 = max(2.0, round(params_b * 2.05 + 1.2, 1))
        vram_4bit = max(1.8, round(params_b * 0.62 + 1.1, 1))

    disk_gb = max(1.5, round(params_b * 2.0, 1))
    gated = bool(item.get("gated", False))
    likes = int(item.get("likes", 0) or 0)
    downloads = int(item.get("downloads", 0) or 0)

    return {
        "repo_id": repo_id,
        "name": repo_id.split("/")[-1] if "/" in repo_id else repo_id,
        "category": cat,
        "task": task,
        "uncensored": uncensored,
        "gated": gated,
        "params_b": params_b,
        "vram_4bit_gb": vram_4bit,
        "vram_fp16_gb": vram_fp16,
        "disk_gb": disk_gb,
        "supports_4bit": supports_4bit,
        "likes": likes,
        "downloads": downloads,
        "description": f"HF {pt or cat} | ~{params_b}B params | {likes} likes | {downloads:,} downloads",
    }


async def search_huggingface_models(
    query: str,
    category: Optional[str] = None,
    hf_token: Optional[str] = None,
    limit: int = 20,
) -> List[Dict[str, Any]]:
    params: Dict[str, Any] = {
        "search": query.strip(),
        "sort": "downloads",
        "direction": "-1",
        "limit": min(max(limit, 1), 30),
        "expand[]": ["safetensors", "pipeline_tag", "tags", "gated", "likes", "downloads"],
    }
    if category == "text":
        params["pipeline_tag"] = "text-generation"
    elif category == "image":
        # Do not over-restrict since image includes text-to-image AND image-text-to-text
        pass
    elif category == "video":
        pass
    elif category == "audio":
        pass

    headers = {"User-Agent": "MoMu-Broker/1.0"}
    if hf_token:
        headers["Authorization"] = f"Bearer {hf_token.strip()}"

    async with httpx.AsyncClient(timeout=15.0) as client:
        # If query looks like exact "owner/model", fetch direct model info first
        results: List[Dict[str, Any]] = []
        if "/" in query.strip() and " " not in query.strip():
            r_exact = await client.get(
                f"https://huggingface.co/api/models/{query.strip()}",
                params={"expand[]": ["safetensors", "pipeline_tag", "tags", "gated", "likes", "downloads"]},
                headers=headers,
            )
            if r_exact.status_code == 200:
                results.append(_hf_item_to_model(r_exact.json(), forced_category=category))

        r = await client.get("https://huggingface.co/api/models", params=params, headers=headers)
        if r.status_code == 200:
            seen = {m["repo_id"] for m in results}
            for item in r.json():
                rid = item.get("id")
                if not rid or rid in seen:
                    continue
                m = _hf_item_to_model(item)
                if category and category != "all" and m["category"] != category:
                    # Still include if exact query matched strongly
                    if query.strip().lower() not in rid.lower():
                        continue
                results.append(m)
                seen.add(rid)
        return results
