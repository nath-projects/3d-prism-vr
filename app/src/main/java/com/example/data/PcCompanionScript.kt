package com.example.data

object PcCompanionScript {

    const val ADB_REVERSE_COMMAND = "adb reverse tcp:9876 tcp:9876"
    const val PIP_INSTALL_COMMAND = "python -m pip install mss pillow dxcam simplejpeg numpy"
    const val RUN_COMMAND = "python prismvr_host.py --fps 120 --width 1280 --quality 70"
    const val RUN_GAMER_240_COMMAND = "python prismvr_host.py --h264 --fps 240 --width 1920 --bitrate 24M"

    val PYTHON_SERVER_SCRIPT: String = """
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
    from PIL import Image
except ImportError:
    Image = None

MAGIC = b"PRSM"
FRAME_JPEG = 0x01
FRAME_H264 = 0x02
FRAME_PONG = 0x03
DISCOVERY_PORT = 9877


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


def encode_rgb_frame_fast(rgb_array_or_pil, max_width: int, quality: int) -> bytes:
    # Encodes an RGB frame to JPEG using SIMD simplejpeg (6-10x faster) with Pillow fallback.
    if simplejpeg is not None and np is not None and isinstance(rgb_array_or_pil, np.ndarray):
        arr = rgb_array_or_pil
        h, w = arr.shape[:2]
        if w > max_width:
            # Ultra-fast nearest/stride downscale when > 1.8x wider, else PIL NEAREST/BILINEAR
            if w >= max_width * 2:
                step = max(2, int(round(w / float(max_width))))
                arr = np.ascontiguousarray(arr[::step, ::step, :3])
            elif Image is not None:
                ratio = max_width / float(w)
                pil_img = Image.fromarray(arr).resize((max_width, max(2, int(h * ratio))), Image.NEAREST)
                arr = np.asarray(pil_img)
        if not arr.flags["C_CONTIGUOUS"]:
            arr = np.ascontiguousarray(arr)
        return simplejpeg.encode_jpeg(arr, quality=quality, colorspace="RGB", colorsubsampling="420", fastdct=True)

    # Pillow fallback (fast NEAREST resize + no Huffman optimize -> 2.5x faster than default!)
    img = rgb_array_or_pil if not (np is not None and isinstance(rgb_array_or_pil, np.ndarray)) else Image.fromarray(rgb_array_or_pil)
    if img.width > max_width:
        ratio = max_width / float(img.width)
        img = img.resize((max_width, max(2, int(img.height * ratio))), Image.NEAREST)
    buf = io.BytesIO()
    img.save(buf, format="JPEG", quality=quality, subsampling=2, optimize=False)
    return buf.getvalue()


def handle_client_h264(conn: socket.socket, addr, target_fps: int, max_width: int, bitrate: str):
    # Hardware-accelerated 60-240 FPS H.264 Zero-Latency streamer via FFmpeg (NVENC/AMF/QSV/x264).
    ffmpeg_bin = shutil.which("ffmpeg")
    if not ffmpeg_bin:
        print("[PrismVR] FFmpeg introuvable dans le PATH ! Bascule automatique en mode JPEG Turbo.")
        return False

    # Pick fastest hardware encoder available on Windows / Linux / macOS
    encoders_to_try = [
        ("h264_nvenc", ["-preset", "p1", "-tune", "ull", "-rc", "cbr", "-zerolatency", "1", "-bf", "0", "-g", str(target_fps)]),
        ("h264_amf", ["-quality", "speed", "-usage", "ultralowlatency", "-bf", "0", "-g", str(target_fps)]),
        ("h264_qsv", ["-preset", "veryfast", "-low_power", "1", "-bf", "0", "-g", str(target_fps)]),
        ("libx264", ["-preset", "ultrafast", "-tune", "zerolatency", "-bf", "0", "-g", str(target_fps)]),
    ]

    is_win = sys.platform.startswith("win")
    scale_filter = f"scale='min({max_width},iw)':-2:flags=fast_bilinear,format=yuv420p"

    # Try Windows DXGI ddagrab first, then gdigrab fallback for hybrid laptops / older FFmpeg!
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
                "-b:v", bitrate, "-maxrate", bitrate, "-bufsize", "2M",
                "-f", "h264", "pipe:1",
            ]
            try:
                test_proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, bufsize=0)
                time.sleep(0.4)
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
    start_code = b"\x00\x00\x00\x01"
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

            # os.read returns IMMEDIATELY as soon as FFmpeg writes any frame bytes (zero pipe lag!)
            chunk = os.read(stdout_fd, 65536)
            if not chunk:
                break
            buf.extend(chunk)

            # Bundle SPS/PPS/SEI with the following slice so Android MediaCodec gets complete Access Units!
            first = buf.find(start_code)
            if first < 0:
                continue
            search_from = first + 4
            while True:
                nxt = buf.find(start_code, search_from)
                if nxt < 0:
                    break
                nal = bytes(buf[first:nxt])
                del buf[:nxt]
                first = 0
                search_from = 4

                if len(nal) > 4:
                    nal_type = nal[4] & 0x1F
                    if nal_type in (6, 7, 8, 9):
                        pending_headers.extend(nal)
                    else:
                        if pending_headers:
                            au = bytes(pending_headers) + nal
                            pending_headers.clear()
                        else:
                            au = nal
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
    # Decoupled Multi-Threaded Capture/Encode -> Single-Slot Latest-Frame Sender.
    # Drops stale frames automatically instead of queueing TCP latency!
    # Uses Windows DXGI GPU capture (dxcam) + SIMD simplejpeg when installed.
    stop_event = threading.Event()
    slot_cond = threading.Condition()
    latest_slots = {}  # monitor_idx -> jpeg_bytes (always freshest frame!)

    use_dxcam = (dxcam is not None and sys.platform.startswith("win"))
    enc_label = "simplejpeg SIMD" if simplejpeg is not None else "Pillow rapide"
    cap_label = "DXGI GPU (dxcam)" if use_dxcam else "MSS CPU"
    print(f"[PrismVR] Pipeline Turbo -> {addr[0]} | Capture: {cap_label} | Encode: {enc_label} | Cible: {target_fps} FPS @ {max_width}px Q={quality}")

    def capture_worker():
        frame_interval = 1.0 / max(15, min(target_fps, 240))
        if use_dxcam:
            cam = None
            try:
                cam = dxcam.create(output_idx=0, output_color="RGB")
                cam.start(target_fps=min(target_fps, 240), video_mode=True)
                while not stop_event.is_set():
                    frame = cam.get_latest_frame()
                    if frame is None:
                        time.sleep(0.001)
                        continue
                    jpeg = encode_rgb_frame_fast(frame, max_width, quality)
                    with slot_cond:
                        latest_slots[0] = jpeg
                        slot_cond.notify()
            except Exception as exc:
                print(f"[PrismVR] Avertissement dxcam ({exc}), bascule sur MSS...")
            finally:
                if cam is not None:
                    try:
                        cam.stop()
                    except Exception:
                        pass

        # Fallback or multi-monitor MSS capture loop
        if stop_event.is_set() or mss is None:
            return
        with mss.mss() as sct:
            monitors = sct.monitors[1:] or [sct.monitors[0]]
            monitors = monitors[:1] if single_monitor else monitors[:3]
            while not stop_event.is_set():
                t0 = time.perf_counter()
                for idx, mon in enumerate(monitors):
                    if stop_event.is_set():
                        break
                    raw = sct.grab(mon)
                    if simplejpeg is not None and np is not None:
                        # Zero-copy BGRA -> RGB slice into SIMD libjpeg-turbo!
                        bgra = np.frombuffer(raw.bgra, dtype=np.uint8).reshape(raw.height, raw.width, 4)
                        rgb = bgra[:, :, 2::-1]
                        jpeg = encode_rgb_frame_fast(rgb, max_width, quality)
                    else:
                        img = Image.frombytes("RGB", raw.size, raw.rgb)
                        jpeg = encode_rgb_frame_fast(img, max_width, quality)
                    with slot_cond:
                        latest_slots[idx] = jpeg
                        slot_cond.notify()

                sleep_s = frame_interval - (time.perf_counter() - t0)
                if sleep_s > 0.0005:
                    time.sleep(sleep_s)

    worker = threading.Thread(target=capture_worker, daemon=True)
    worker.start()

    seq = 0
    sent_frames = 0
    last_log_t = time.perf_counter()

    try:
        while not stop_event.is_set():
            # Non-blocking incoming check (PING/HEAD)
            readable, _, _ = select.select([conn], [], [], 0.0)
            if readable:
                incoming = conn.recv(1024)
                if not incoming:
                    break
                if b"PING" in incoming:
                    conn.sendall(struct.pack(">4sBBHI", MAGIC, FRAME_PONG, 0, seq & 0xFFFF, 0))

            # Pop ONLY the newest encoded frame(s), skipping any superseded frames!
            batch = []
            with slot_cond:
                if not latest_slots:
                    slot_cond.wait(timeout=0.05)
                if latest_slots:
                    batch = list(latest_slots.items())
                    latest_slots.clear()

            for idx, jpeg_bytes in batch:
                header = struct.pack(">4sBBHI", MAGIC, FRAME_JPEG, idx, seq & 0xFFFF, len(jpeg_bytes))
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
""".trimIndent()
}
