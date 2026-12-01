#!/usr/bin/env python3
# PrismVR PC Host Server v3 — Ultra-Low Latency 120–240 FPS Engine
# Compatible Windows (DXGI GPU dxcam + NVENC/AMF/QSV) / macOS / Linux -> S23 Ultra VR
#
# Installation recommandée (Windows — capture GPU DXGI + JPEG SIMD 10x plus rapide) :
#     python -m pip install mss pillow dxcam simplejpeg numpy
#
# Mode PC Portable (fluide 60–120 FPS sans lag) :
#     python prismvr_host.py --fps 120 --width 1280 --quality 70
#
# Mode PC Gamer 240 FPS Zéro-Délai (H.264 matériel NVENC/AMF/QSV via FFmpeg) :
#     python prismvr_host.py --h264 --fps 240 --width 1920 --bitrate 24M
#
# Liaison USB-C Gigabit (< 5 ms latence) :
#     adb reverse tcp:9876 tcp:9876

import argparse
from concurrent.futures import ThreadPoolExecutor
import ctypes
import io
import os
import select
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time

try:
    import mss
except ImportError:
    mss = None

try:
    import dxcam
except ImportError:
    dxcam = None

try:
    import simplejpeg
except ImportError:
    simplejpeg = None

try:
    import numpy as np
except ImportError:
    np = None

try:
    import cv2
except ImportError:
    cv2 = None

try:
    from PIL import Image, ImageGrab
except ImportError:
    Image = None
    ImageGrab = None

MAGIC = b"PRSM"
FRAME_JPEG = 0x01
FRAME_H264 = 0x02
FRAME_PONG = 0x03
DISCOVERY_PORT = 9877

_SCALE_IDX_CACHE = {}
_WIN_TIMER_ACTIVE = False


def enable_windows_high_res_timer():
    global _WIN_TIMER_ACTIVE
    if sys.platform.startswith("win") and not _WIN_TIMER_ACTIVE:
        try:
            ctypes.windll.winmm.timeBeginPeriod(1)
            _WIN_TIMER_ACTIVE = True
        except Exception:
            pass


def precise_sleep_until(target_perf_counter: float):
    rem = target_perf_counter - time.perf_counter()
    if rem > 0.0022:
        time.sleep(rem - 0.0015)
    while time.perf_counter() < target_perf_counter:
        pass


def get_local_lan_ip() -> str:
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("8.8.8.8", 80))
            return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"


def detect_monitor_count() -> int:
    if mss is not None:
        with mss.mss() as sct:
            return min(3, max(1, len(sct.monitors) - 1))
    return 1


def udp_discovery_beacon(tcp_port: int, monitor_count: int, supports_h264: int):
    hostname = socket.gethostname()
    payload = f"PRISMVR_HOST|{hostname}|{tcp_port}|{monitor_count}|{supports_h264}".encode("utf-8")
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        sock.bind(("", DISCOVERY_PORT))
    except OSError:
        pass
    sock.settimeout(1.5)

    while True:
        try:
            sock.sendto(payload, ("255.255.255.255", DISCOVERY_PORT))
        except OSError:
            pass
        try:
            data, addr = sock.recvfrom(256)
            if data.startswith(b"PRISMVR_DISCOVER"):
                sock.sendto(payload, addr)
        except socket.timeout:
            continue
        except OSError:
            time.sleep(1.0)


def _fast_downscale_np(arr, max_width: int):
    h, w = arr.shape[:2]
    if w <= max_width:
        return arr
    new_w = max_width
    new_h = max(2, int(round(h * (new_w / float(w)))) & ~1)
    if cv2 is not None:
        return cv2.resize(arr, (new_w, new_h), interpolation=cv2.INTER_NEAREST)
    if w >= max_width * 2:
        step = max(2, int(round(w / float(max_width))))
        return np.ascontiguousarray(arr[::step, ::step])
    key = (h, w, new_h, new_w)
    cached = _SCALE_IDX_CACHE.get(key)
    if cached is None:
        y_idx = np.linspace(0, h - 1, new_h, dtype=np.intp)
        x_idx = np.linspace(0, w - 1, new_w, dtype=np.intp)
        _SCALE_IDX_CACHE[key] = (y_idx, x_idx)
    else:
        y_idx, x_idx = cached
    return np.ascontiguousarray(arr[y_idx][:, x_idx])


def encode_rgb_frame_fast(frame_data, max_width: int, quality: int, colorspace: str = "RGB") -> bytes:
    if simplejpeg is not None and np is not None and isinstance(frame_data, np.ndarray):
        try:
            arr = _fast_downscale_np(frame_data, max_width)
            if not arr.flags["C_CONTIGUOUS"]:
                arr = np.ascontiguousarray(arr)
            return simplejpeg.encode_jpeg(
                arr,
                quality=quality,
                colorspace=colorspace,
                colorsubsampling="420",
                fastdct=True,
            )
        except Exception:
            pass

    if Image is None:
        raise RuntimeError("Pillow non installé : python -m pip install mss pillow")

    if np is not None and isinstance(frame_data, np.ndarray):
        arr = _fast_downscale_np(frame_data, max_width)
        img = Image.fromarray(arr[:, :, 2::-1], mode="RGB") if colorspace == "BGRA" else Image.fromarray(arr)
    else:
        img = frame_data

    if img.mode != "RGB":
        img = img.convert("RGB")
    if img.width > max_width:
        ratio = max_width / float(img.width)
        img = img.resize((max_width, max(2, int(img.height * ratio))), Image.NEAREST)
    buf = io.BytesIO()
    img.save(buf, format="JPEG", quality=quality, subsampling=2, optimize=False)
    return buf.getvalue()


def _find_annexb_start_code(data: bytearray, start: int = 0):
    i = data.find(b"\x00\x00\x01", start)
    if i < 0:
        return -1, 0
    if i > 0 and data[i - 1] == 0 and i - 1 >= start:
        return i - 1, 4
    return i, 3


def handle_client_h264(conn: socket.socket, addr, target_fps: int, max_width: int, bitrate: str):
    # Hardware-accelerated 60-240 FPS H.264 Zero-Latency streamer via FFmpeg (NVENC/AMF/QSV/x264).
    ffmpeg_bin = shutil.which("ffmpeg")
    if not ffmpeg_bin:
        print("[PrismVR] FFmpeg introuvable dans le PATH ! Bascule automatique en mode JPEG Turbo.")
        return False

    encoders_to_try = [
        ("h264_nvenc", ["-preset", "p1", "-tune", "ull", "-rc", "cbr", "-zerolatency", "1", "-bf", "0", "-g", str(target_fps)]),
        ("h264_amf", ["-quality", "speed", "-usage", "ultralowlatency", "-bf", "0", "-g", str(target_fps)]),
        ("h264_qsv", ["-preset", "veryfast", "-low_power", "1", "-bf", "0", "-g", str(target_fps)]),
        ("libx264", ["-preset", "ultrafast", "-tune", "zerolatency", "-bf", "0", "-g", str(target_fps)]),
    ]

    is_win = sys.platform.startswith("win")
    scale_filter = f"scale='min({max_width},iw)':-2:flags=fast_bilinear,format=yuv420p"

    # On Windows laptops (Optimus iGPU+dGPU or older FFmpeg), try ddagrab first then gdigrab fallback!
    capture_modes = [
        ("ddagrab", ["-filter_complex", f"ddagrab=framerate={target_fps}:draw_mouse=1,hwdownload,format=bgra,{scale_filter}"]),
        ("gdigrab", ["-f", "gdigrab", "-framerate", str(target_fps), "-draw_mouse", "1", "-i", "desktop", "-vf", scale_filter]),
    ] if is_win else [
        ("x11grab", ["-f", "x11grab", "-framerate", str(target_fps), "-i", ":0.0", "-vf", scale_filter]),
    ]

    proc = None
    chosen_enc = None
    chosen_cap = None
    for cap_name, cap_args in capture_modes:
        for enc_name, enc_flags in encoders_to_try:
            cmd = [
                ffmpeg_bin, "-loglevel", "error", "-fflags", "nobuffer", "-flags", "low_delay",
                *cap_args,
                "-c:v", enc_name, *enc_flags,
                "-pix_fmt", "yuv420p",
                "-b:v", bitrate, "-maxrate", bitrate, "-bufsize", "2M",
                "-bsf:v", "dump_extra",
                "-f", "h264", "pipe:1",
            ]
            try:
                test_proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, bufsize=0)
                time.sleep(0.45)
                if test_proc.poll() is None:
                    proc = test_proc
                    chosen_enc = enc_name
                    chosen_cap = cap_name
                    break
                test_proc.kill()
            except OSError:
                continue
        if proc is not None:
            break

    if proc is None:
        print("[PrismVR] Capture FFmpeg H.264 indisponible, bascule en mode JPEG Turbo...")
        return False

    print(f"[PrismVR] Flux H.264 Matériel actif ({chosen_cap} + {chosen_enc} @ {target_fps} FPS, {bitrate}) -> {addr[0]}")
    seq = 0
    sent_frames = 0
    last_log_t = time.perf_counter()
    buf = bytearray()
    pending_headers = bytearray()
    stdout_fd = proc.stdout.fileno()

    try:
        while True:
            readable, _, _ = select.select([conn], [], [], 0.0)
            if readable:
                incoming = conn.recv(1024)
                if not incoming:
                    break
                if b"PING" in incoming:
                    conn.sendall(struct.pack(">4sBBHI", MAGIC, FRAME_PONG, 0, seq & 0xFFFF, 0))

            chunk = os.read(stdout_fd, 65536)
            if not chunk:
                break
            buf.extend(chunk)

            first, sc_len = _find_annexb_start_code(buf, 0)
            if first < 0:
                continue
            while True:
                nxt, nxt_len = _find_annexb_start_code(buf, first + sc_len)
                if nxt < 0:
                    break
                nal_body = bytes(buf[first + sc_len:nxt])
                del buf[:nxt]
                first = 0
                sc_len = nxt_len

                if len(nal_body) > 0:
                    nal = b"\x00\x00\x00\x01" + nal_body
                    nal_type = nal_body[0] & 0x1F
                    if nal_type in (6, 7, 8, 9):
                        pending_headers.extend(nal)
                    else:
                        au = (bytes(pending_headers) + nal) if pending_headers else nal
                        pending_headers.clear()
                        hdr = struct.pack(">4sBBHI", MAGIC, FRAME_H264, 0, seq & 0xFFFF, len(au))
                        conn.sendall(hdr + au)
                        seq = (seq + 1) & 0xFFFF
                        sent_frames += 1

            now = time.perf_counter()
            if now - last_log_t >= 4.0:
                print(f"[PrismVR] H.264 ({chosen_cap}/{chosen_enc}) -> {addr[0]} : {sent_frames / (now - last_log_t):.1f} img/s")
                sent_frames = 0
                last_log_t = now
    except (BrokenPipeError, ConnectionResetError, OSError) as exc:
        print(f"[PrismVR] Fin session H.264 {addr} ({exc})")
    finally:
        proc.kill()
        try:
            conn.close()
        except OSError:
            pass
    return True


def handle_client_turbo_jpeg(
    conn: socket.socket,
    addr,
    target_fps: int,
    quality: int,
    max_width: int,
    single_monitor: bool,
):
    # High-Throughput 3-Stage Pipeline: Capture -> 3-Worker Parallel GIL-Free Encode -> Zero-Stall TCP Sender.
    enable_windows_high_res_timer()
    stop_event = threading.Event()
    slot_cond = threading.Condition()
    latest_slots = {}
    latest_seq = {}
    send_lock = threading.Lock()

    encode_pool = ThreadPoolExecutor(max_workers=3, thread_name_prefix="prism_enc")
    inflight_sem = threading.Semaphore(4)

    use_dxcam = (dxcam is not None and sys.platform.startswith("win"))
    enc_label = "simplejpeg×3 SIMD" if simplejpeg is not None else "Pillow×3 C-Fast"
    cap_label = "DXGI GPU BGRA (dxcam)" if use_dxcam else "MSS C-Fast"
    print(f"[PrismVR] Pipeline Turbo ×3 -> {addr[0]} | Capture: {cap_label} | Encode: {enc_label} | Cible: {target_fps} FPS @ {max_width}px Q={quality}")

    def submit_encode(mon_idx: int, seq_id: int, frame_obj, colorspace: str):
        if not inflight_sem.acquire(blocking=False):
            return

        def _job():
            try:
                jpeg = encode_rgb_frame_fast(frame_obj, max_width, quality, colorspace=colorspace)
                with slot_cond:
                    if seq_id > latest_seq.get(mon_idx, -1):
                        latest_seq[mon_idx] = seq_id
                        latest_slots[mon_idx] = jpeg
                        slot_cond.notify()
            except Exception:
                pass
            finally:
                inflight_sem.release()

        encode_pool.submit(_job)

    def ping_reader_worker():
        conn.settimeout(0.4)
        try:
            while not stop_event.is_set():
                try:
                    incoming = conn.recv(1024)
                    if not incoming:
                        stop_event.set()
                        break
                    if b"PING" in incoming:
                        pong = struct.pack(">4sBBHI", MAGIC, FRAME_PONG, 0, 0, 0)
                        with send_lock:
                            conn.sendall(pong)
                except socket.timeout:
                    continue
                except OSError:
                    stop_event.set()
                    break
        finally:
            with slot_cond:
                slot_cond.notify_all()

    def capture_worker():
        frame_interval = 1.0 / max(15, min(target_fps, 240))
        cap_seq = 0
        if use_dxcam:
            cam = None
            try:
                cam = dxcam.create(output_idx=0, output_color="BGRA")
                if cam is None:
                    raise RuntimeError("dxcam.create() returned None")
                cam.start(target_fps=min(target_fps, 240), video_mode=True)
                start_wait = time.perf_counter()
                got_any = False
                next_t = time.perf_counter()
                while not stop_event.is_set():
                    frame = cam.get_latest_frame()
                    if frame is None:
                        if not got_any and (time.perf_counter() - start_wait) > 1.5:
                            raise RuntimeError("0 image reçue en 1.5s (GPU hybride/Optimus)")
                        time.sleep(0.001)
                        continue
                    got_any = True
                    cap_seq += 1
                    submit_encode(0, cap_seq, frame, "BGRA")
                    next_t += frame_interval
                    now_c = time.perf_counter()
                    if next_t > now_c:
                        precise_sleep_until(next_t)
                    else:
                        next_t = now_c
            except Exception as exc:
                print(f"[PrismVR] Avertissement dxcam ({exc}), bascule sur MSS C-Fast ×3...")
            finally:
                if cam is not None:
                    try:
                        cam.stop()
                    except Exception:
                        pass

        if stop_event.is_set():
            return

        if mss is not None:
            try:
                with mss.mss() as sct:
                    monitors = sct.monitors[1:] or [sct.monitors[0]]
                    monitors = monitors[:1] if single_monitor else monitors[:3]
                    next_t = time.perf_counter()
                    while not stop_event.is_set():
                        for idx, mon in enumerate(monitors):
                            if stop_event.is_set():
                                break
                            raw = sct.grab(mon)
                            cap_seq += 1
                            if simplejpeg is not None and np is not None:
                                bgra = np.frombuffer(raw.bgra, dtype=np.uint8).reshape(raw.height, raw.width, 4)
                                submit_encode(idx, cap_seq, bgra, "BGRA")
                            else:
                                img = Image.frombuffer("RGB", raw.size, raw.bgra, "raw", "BGRX", 0, 1)
                                submit_encode(idx, cap_seq, img, "RGB")
                        next_t += frame_interval
                        now_c = time.perf_counter()
                        if next_t > now_c:
                            precise_sleep_until(next_t)
                        else:
                            next_t = now_c
                return
            except Exception as exc:
                print(f"[PrismVR] Erreur MSS ({exc}), bascule ImageGrab...")

        if ImageGrab is not None:
            try:
                next_t = time.perf_counter()
                while not stop_event.is_set():
                    img = ImageGrab.grab()
                    cap_seq += 1
                    submit_encode(0, cap_seq, img, "RGB")
                    next_t += frame_interval
                    now_c = time.perf_counter()
                    if next_t > now_c:
                        precise_sleep_until(next_t)
                    else:
                        next_t = now_c
            except Exception as exc:
                print(f"[PrismVR] Erreur capture ImageGrab : {exc}")

    threading.Thread(target=ping_reader_worker, daemon=True).start()
    worker = threading.Thread(target=capture_worker, daemon=True)
    worker.start()

    seq = 0
    sent_frames = 0
    last_log_t = time.perf_counter()

    try:
        while not stop_event.is_set():
            batch = []
            with slot_cond:
                if not latest_slots:
                    slot_cond.wait(timeout=0.04)
                if latest_slots:
                    batch = list(latest_slots.items())
                    latest_slots.clear()

            for idx, jpeg_bytes in batch:
                header = struct.pack(">4sBBHI", MAGIC, FRAME_JPEG, idx, seq & 0xFFFF, len(jpeg_bytes))
                with send_lock:
                    conn.sendall(header + jpeg_bytes)
                seq = (seq + 1) & 0xFFFF
                sent_frames += 1

            now = time.perf_counter()
            if now - last_log_t >= 4.0:
                print(f"[PrismVR] Flux actif -> {addr[0]} : {sent_frames / (now - last_log_t):.1f} img/s")
                sent_frames = 0
                last_log_t = now
    except (BrokenPipeError, ConnectionResetError, OSError) as exc:
        print(f"[PrismVR] Fin de session {addr} ({exc})")
    finally:
        stop_event.set()
        with slot_cond:
            slot_cond.notify_all()
        encode_pool.shutdown(wait=False)
        try:
            conn.close()
        except OSError:
            pass
        print(f"[PrismVR] Casque déconnecté : {addr}")


def handle_client(conn: socket.socket, addr, args):
    print(f"[PrismVR] Casque connecté : {addr}")
    conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    conn.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 4 * 1024 * 1024)
    conn.settimeout(5.0)

    if args.h264:
        handled = handle_client_h264(conn, addr, args.fps, args.width, args.bitrate)
        if handled:
            return
    handle_client_turbo_jpeg(conn, addr, args.fps, args.quality, args.width, args.single_monitor)


def main():
    parser = argparse.ArgumentParser(description="Serveur PC PrismVR Ultra 120–240 FPS")
    parser.add_argument("--port", type=int, default=9876)
    parser.add_argument("--fps", type=int, default=120, help="FPS cible (ex: 120 ou 240 sur PC Gamer)")
    parser.add_argument("--quality", type=int, default=70, help="Qualité JPEG 40-92 (70 recommandé)")
    parser.add_argument("--width", type=int, default=1280, help="Largeur max (1280 portable / 1920 PC Gamer)")
    parser.add_argument("--h264", action="store_true", help="Active l'encodage matériel H.264 FFmpeg (NVENC/AMF/QSV 240 FPS)")
    parser.add_argument("--bitrate", type=str, default="24M", help="Débit H.264 (ex: 18M, 24M, 35M)")
    parser.add_argument("--single-monitor", action="store_true", help="Diffuse uniquement l'écran principal pour un maximum de FPS")
    args = parser.parse_args()

    mon_count = 1 if (args.single_monitor or args.h264 or dxcam is not None) else detect_monitor_count()
    threading.Thread(
        target=udp_discovery_beacon,
        args=(args.port, mon_count, 1 if args.h264 else 0),
        daemon=True,
    ).start()

    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("0.0.0.0", args.port))
    srv.listen(4)
    lan_ip = get_local_lan_ip()
    mode_tag = f"H.264 Matériel ({args.bitrate})" if args.h264 else ("DXGI GPU + TurboJPEG" if (dxcam and simplejpeg) else "Turbo JPEG")
    print(f"[PrismVR] Serveur v3 prêt sur {lan_ip}:{args.port} | Mode: {mode_tag} | Cible: {args.fps} FPS ({args.width}px)")
    if dxcam is None and sys.platform.startswith("win"):
        print("[Astuce Windows] Pour passer à 120–240 FPS : python -m pip install dxcam simplejpeg numpy")

    while True:
        client, addr = srv.accept()
        threading.Thread(target=handle_client, args=(client, addr, args), daemon=True).start()


if __name__ == "__main__":
    main()
