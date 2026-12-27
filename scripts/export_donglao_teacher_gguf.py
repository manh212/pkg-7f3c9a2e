#!/usr/bin/env python3
import argparse
import hashlib
import json
import math
import shutil
import struct
import tempfile
import urllib.request
import zipfile
from pathlib import Path

import gguf
from gguf import GGMLQuantizationType as Q
import numpy as np
import onnx
from onnx import numpy_helper

ALIGN = 64
HF_TEACHER_URL = "https://huggingface.co/DongLao/DongLao-TTS-v1/resolve/main/teacher/model.bf16.safetensors"
HF_ONNX_BASE = "https://huggingface.co/DongLao/DongLao-TTS-v1-onnx/resolve/main"
ONNX_ASSETS = ("config.json", "vocab.json", "constants.npz", "decoder_stream.onnx", "decoder_alpha.npz")
ONNX_PACK_FILES = {
    "prefix.onnx",
    "backbone_int8.onnx",
    "guided_head.onnx",
    "decoder_stream.onnx",
    "bos_latent.f32",
    "null_prefix.f32",
}


def download_file(url: str, dest: Path) -> Path:
    dest.parent.mkdir(parents=True, exist_ok=True)
    if dest.is_file() and dest.stat().st_size > 0:
        return dest
    tmp = dest.with_suffix(dest.suffix + ".part")
    req = urllib.request.Request(url, headers={"User-Agent": "Meridian-DongLao-Exporter/1.0"})
    with urllib.request.urlopen(req) as resp, open(tmp, "wb") as out:
        shutil.copyfileobj(resp, out, 1024 * 1024)
    tmp.replace(dest)
    return dest


def load_safetensors_f32(path: Path) -> dict[str, np.ndarray]:
    out = {}
    with open(path, "rb") as f:
        hlen = struct.unpack("<Q", f.read(8))[0]
        hdr = json.loads(f.read(hlen))
        base = 8 + hlen
        for k, meta in hdr.items():
            if k == "__metadata__":
                continue
            dt = meta["dtype"]
            shape = meta["shape"]
            s, e = meta["data_offsets"]
            f.seek(base + s)
            raw = f.read(e - s)
            if dt == "BF16":
                u16 = np.frombuffer(raw, dtype=np.uint16)
                u32 = u16.astype(np.uint32) << 16
                arr = u32.view(np.float32).reshape(shape).copy()
            elif dt == "F32":
                arr = np.frombuffer(raw, dtype=np.float32).reshape(shape).copy()
            elif dt == "F16":
                arr = np.frombuffer(raw, dtype=np.float16).astype(np.float32).reshape(shape).copy()
            else:
                raise ValueError(f"Unsupported dtype {dt} for {k}")
            out[k] = arr
    return out


def silu(x: np.ndarray) -> np.ndarray:
    return x / (1.0 + np.exp(-x))


def rms_norm(x: np.ndarray, alpha: np.ndarray, eps: float = 1e-5) -> np.ndarray:
    scale = np.mean(x * x, axis=-1, keepdims=True) + eps
    return x * (alpha / np.sqrt(scale))


def compute_tcond(st: dict[str, np.ndarray]) -> np.ndarray:
    embs = []
    for idx, tval in enumerate((0.0, 1.0)):
        p = f"flow_lm.flow_net.time_embed.{idx}."
        freqs = st[p + "freqs"]
        args = tval * freqs
        e = np.concatenate([np.cos(args), np.sin(args)], axis=-1)
        h = silu(e @ st[p + "mlp.0.weight"].T + st[p + "mlp.0.bias"])
        h = h @ st[p + "mlp.2.weight"].T + st[p + "mlp.2.bias"]
        h = rms_norm(h, st[p + "mlp.3.alpha"], 1e-5)
        embs.append(h)
    return (0.5 * (embs[0] + embs[1])).astype(np.float32)


def compute_audio_cond(st: dict[str, np.ndarray]) -> np.ndarray:
    w = st["flow_lm.condition_provider.conditioners.duration_delta.output_proj.weight"]
    half = w.shape[1] // 2
    emb = np.concatenate([np.ones(half, np.float32), np.zeros(half, np.float32)], axis=0)
    return (w @ emb).astype(np.float32)


def init_map(path: Path) -> dict[str, np.ndarray]:
    m = onnx.load(str(path), load_external_data=True)
    return {t.name: numpy_helper.to_array(t) for t in m.graph.initializer}


class GgufBuilder:
    def __init__(self, path: Path, lm_type: Q, head_type: Q, dec_type: Q):
        self.w = gguf.GGUFWriter(str(path), "donglaotts")
        self.w.add_custom_alignment(ALIGN)
        self.groups = {"lm": lm_type, "head": head_type, "dec": dec_type, "small": Q.F32}
        self.total_bytes = 0
        self.count = 0

    def add(self, name: str, arr: np.ndarray, group: str = "small"):
        arr = np.ascontiguousarray(arr.astype(np.float32))
        t = self.groups[group]
        bs = 32 if t == Q.Q8_0 else 1
        if arr.ndim < 2 or arr.shape[-1] % bs != 0:
            t = Q.F32
        if t == Q.F32:
            data = arr
        elif t == Q.F16:
            data = arr.astype(np.float16)
        else:
            data = gguf.quants.quantize(arr, t)
        self.w.add_tensor(name, data, raw_dtype=t)
        self.total_bytes += data.nbytes
        self.count += 1


def export_teacher_gguf(safetensors_path: Path, onnx_dir: Path, out_path: Path):
    st = load_safetensors_f32(safetensors_path)
    cfg = json.loads((onnx_dir / "config.json").read_text(encoding="utf-8"))
    vocab = json.loads((onnx_dir / "vocab.json").read_text(encoding="utf-8"))
    consts = np.load(onnx_dir / "constants.npz")
    dec = {
        k: v
        for k, v in init_map(onnx_dir / "decoder_stream.onnx").items()
        if not k.startswith("onnx::Mul_") and not k.startswith("onnx::Reciprocal_")
    }
    dec.update(np.load(onnx_dir / "decoder_alpha.npz"))

    d, n_layers, ffn, hdim, nb = 512, 24, 2048, 64, 6
    out_path.parent.mkdir(parents=True, exist_ok=True)
    o = GgufBuilder(out_path, Q.Q8_0, Q.Q8_0, Q.F16)

    o.add("tok_embd.weight", st["flow_lm.conditioner.embed.weight"])
    o.add("voice_proj.weight", st["flow_lm.voice_proj_weight"])
    o.add("bos_before_voice", st["flow_lm.bos_before_voice"].reshape(d))
    o.add("bos_latent", st["flow_lm.bos_emb"].reshape(64))
    o.add("in_proj.weight", st["flow_lm.input_linear.weight"])
    o.add("audio_cond", compute_audio_cond(st))

    inv_sqrt_d = 1.0 / math.sqrt(hdim)
    for i in range(n_layers):
        sp = f"flow_lm.transformer.layers.{i}."
        p = f"blk.{i}."
        o.add(p + "attn_norm.weight", st[sp + "norm1.weight"])
        o.add(p + "attn_norm.bias", st[sp + "norm1.bias"])
        o.add(p + "ffn_norm.weight", st[sp + "norm2.weight"])
        o.add(p + "ffn_norm.bias", st[sp + "norm2.bias"])

        qkv = st[sp + "self_attn.in_proj.weight"].copy()
        qkv[:d, :] *= inv_sqrt_d
        o.add(p + "attn_qkv.weight", qkv, "lm")
        o.add(p + "attn_out.weight", st[sp + "self_attn.out_proj.weight"], "lm")
        o.add(p + "ffn_up.weight", st[sp + "linear1.weight"], "lm")
        o.add(p + "ffn_down.weight", st[sp + "linear2.weight"], "lm")

    o.add("out_norm.weight", st["flow_lm.out_norm.weight"])
    o.add("out_norm.bias", st["flow_lm.out_norm.bias"])
    o.add("eos.weight", st["flow_lm.out_eos.weight"].reshape(d))
    o.add("eos.bias", st["flow_lm.out_eos.bias"].reshape(1))

    h = "flow_lm.flow_net."
    o.add("head.tcond", compute_tcond(st))
    o.add("head.cond_embed.weight", st[h + "cond_embed.weight"], "head")
    o.add("head.cond_embed.bias", st[h + "cond_embed.bias"])
    o.add("head.in_proj.weight", st[h + "input_proj.weight"])
    o.add("head.in_proj.bias", st[h + "input_proj.bias"])
    for i in range(nb):
        r, p = f"{h}res_blocks.{i}.", f"head.blk.{i}."
        o.add(p + "ln.weight", st[r + "in_ln.weight"])
        o.add(p + "ln.bias", st[r + "in_ln.bias"])
        o.add(p + "mlp0.weight", st[r + "mlp.0.weight"], "head")
        o.add(p + "mlp0.bias", st[r + "mlp.0.bias"])
        o.add(p + "mlp1.weight", st[r + "mlp.2.weight"], "head")
        o.add(p + "mlp1.bias", st[r + "mlp.2.bias"])
        o.add(p + "ada.weight", st[r + "adaLN_modulation.1.weight"], "head")
        o.add(p + "ada.bias", st[r + "adaLN_modulation.1.bias"])
    o.add("head.final.ada.weight", st[h + "final_layer.adaLN_modulation.1.weight"], "head")
    o.add("head.final.ada.bias", st[h + "final_layer.adaLN_modulation.1.bias"])
    o.add("head.final.linear.weight", st[h + "final_layer.linear.weight"])
    o.add("head.final.linear.bias", st[h + "final_layer.linear.bias"])
    o.add("rope_cos", consts["rope_cos"])
    o.add("rope_sin", consts["rope_sin"])

    o.add("dec.mean", st["flow_lm.emb_mean"].reshape(1, 64, 1))
    o.add("dec.std", st["flow_lm.emb_std"].reshape(1, 64, 1))
    for k, v in dec.items():
        if k in ("mean", "std") or k.startswith("onnx::Add_") or k.startswith("poly_w"):
            continue
        name = "dec." + k.removeprefix("dec.")
        if k.endswith(".alpha"):
            o.add(name, v.reshape(-1))
        elif k.endswith(".weight") and v.ndim == 3 and v.shape[1] == 1 and v.shape[2] == 7 and v.shape[0] > 1:
            o.add(name, v.reshape(v.shape[0], 7))
        elif k.endswith(".weight") and v.ndim == 3 and v.shape[2] == 1:
            o.add(name, v.reshape(v.shape[0], v.shape[1]), "dec")
        elif k == "dec.model.7.weight":
            o.add(name, v.reshape(1, 48, 7).transpose(0, 2, 1).reshape(7, 48))
        else:
            o.add(name, v)
    polys = sorted((k for k in dec if k.startswith("poly_w")), key=lambda k: int(k[6:]))
    biases = {int(v.shape[1]): v.reshape(-1) for k, v in dec.items() if k.startswith("onnx::Add_")}
    for i, k in enumerate(polys):
        w = dec[k]
        o.add(f"dec.up{i}.weight", np.concatenate([w[:, :, 0], w[:, :, 1]], axis=0), "dec")
        cout = dec[f"dec.model.{2 + i}.block.2.block.0.alpha"].shape[1]
        o.add(f"dec.up{i}.bias", biases[cout])

    w = o.w
    for key, val in (
        ("sample_rate", 24000),
        ("frame_size", 1920),
        ("latent_dim", 64),
        ("d_model", d),
        ("n_layers", n_layers),
        ("n_heads", 8),
        ("head_dim", hdim),
        ("ffn_dim", ffn),
        ("head_blocks", nb),
        ("max_voice_prompt_frames", 80),
        ("eos_countdown", 2),
    ):
        w.add_uint32(f"donglaotts.{key}", int(val))
    for key, val in (
        ("frame_rate", 12.5),
        ("temp", 0.7),
        ("eos_threshold", -4.0),
        ("max_sec", 20.0),
        ("fade_in_ms", 20.0),
        ("fade_out_ms", 40.0),
        ("rope_max_period", 10000.0),
        ("cfg_coef", 2.0),
    ):
        w.add_float32(f"donglaotts.{key}", float(val))
    w.add_array("donglaotts.vocab", list(vocab["symbols"]))
    w.add_array("donglaotts.decoder_states", [int(x) for s in cfg["decoder_states"] for x in s])
    w.add_string("donglaotts.source", json.dumps({"variant": "teacher"}))
    w.add_string("donglaotts.precision", json.dumps({"lm": "q8_0", "head": "q8_0", "dec": "f16"}))
    w.write_header_to_file()
    w.write_kv_data_to_file()
    w.write_tensors_to_file()
    w.close()
    print(f"Wrote {out_path} ({o.total_bytes / 2**20:.1f} MiB, {o.count} tensors)")


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def repack_beta_zip(source_zip: Path, gguf_file: Path, output_zip: Path, gguf_only: bool):
    with tempfile.TemporaryDirectory() as tmp:
        stage = Path(tmp) / "pack"
        with zipfile.ZipFile(source_zip, "r") as zf:
            zf.extractall(stage)
        if gguf_only:
            for name in ONNX_PACK_FILES:
                target = stage / name
                if target.exists():
                    target.unlink()
            cfg_path = stage / "config.json"
            cfg = json.loads(cfg_path.read_text(encoding="utf-8"))
            cfg["precision"] = "gguf-q8_0"
            cfg_path.write_text(json.dumps(cfg, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        shutil.copy2(gguf_file, stage / "teacher-q8_0.gguf")
        manifest_path = stage / "manifest.json"
        files = []
        for p in sorted(stage.rglob("*")):
            if not p.is_file() or p == manifest_path:
                continue
            rel = p.relative_to(stage).as_posix()
            files.append({"path": rel, "size": p.stat().st_size, "sha256": sha256_file(p)})
        manifest = {"format": 1, "id": "donglao-teacher-int8-v1", "files": files}
        manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        output_zip.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(output_zip, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as out_zf:
            for item in files:
                p = stage / item["path"]
                comp = zipfile.ZIP_STORED if item["path"].endswith(".gguf") else zipfile.ZIP_DEFLATED
                out_zf.write(p, arcname=item["path"], compress_type=comp)
            out_zf.write(manifest_path, arcname="manifest.json", compress_type=zipfile.ZIP_DEFLATED)
    print(f"Wrote {output_zip} ({output_zip.stat().st_size / 2**20:.1f} MiB, sha256={sha256_file(output_zip)})")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--work-dir", type=Path, default=Path("/tmp/donglao_gguf_export"))
    parser.add_argument("--safetensors", type=Path, default=None)
    parser.add_argument("--onnx-dir", type=Path, default=None)
    parser.add_argument("--output", type=Path, default=Path("teacher-q8_0.gguf"))
    parser.add_argument("--source-pack-zip", type=Path, default=None)
    parser.add_argument("--output-pack-zip", type=Path, default=None)
    parser.add_argument("--gguf-only", action="store_true")
    args = parser.parse_args()

    st_path = args.safetensors or download_file(HF_TEACHER_URL, args.work_dir / "teacher.bf16.safetensors")
    onnx_dir = args.onnx_dir or (args.work_dir / "onnx")
    if args.onnx_dir is None:
        for asset in ONNX_ASSETS:
            download_file(f"{HF_ONNX_BASE}/{asset}", onnx_dir / asset)

    export_teacher_gguf(st_path, onnx_dir, args.output)
    if args.source_pack_zip and args.output_pack_zip:
        repack_beta_zip(args.source_pack_zip, args.output, args.output_pack_zip, args.gguf_only)


if __name__ == "__main__":
    main()
