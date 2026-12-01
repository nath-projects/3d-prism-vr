#!/usr/bin/env python3
"""
PrismVR Studio — Application PC Graphique Facile à Lancer (Windows / macOS / Linux)
Diffuse jusqu'à 240 FPS (H.264 matériel NVENC/AMF/QSV ou DXGI Turbo JPEG) vers votre Galaxy S23 Ultra
+ Pont optionnel Gyroscope Joy-Con PC -> Android (UDP 9878).

Double-cliquez simplement sur Lancer_PrismVR_PC.bat (Windows) ou lancez :
    python PrismVR_PC_App.py
"""

from concurrent.futures import ThreadPoolExecutor
import ctypes
import io
import math
import os
import queue
import select
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time
import tkinter as tk
from tkinter import ttk, messagebox

# Optional high-speed capture & encoding libraries (graceful fallback if not yet installed)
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

try:
    from pyjoycon import JoyCon, get_L_id, get_R_id
except ImportError:
    JoyCon = None
    get_L_id = None
    get_R_id = None


MAGIC = b"PRSM"
FRAME_JPEG = 0x01
FRAME_H264 = 0x02
FRAME_PONG = 0x03
DISCOVERY_PORT = 9877
JOYCON_UDP_PORT = 9878

_SCALE_IDX_CACHE = {}
_WIN_TIMER_ACTIVE = False


def enable_windows_high_res_timer():
    """Sets Windows timer resolution to 1ms (fixes default 15.6ms sleep tick that caps FPS at ~34.5!)."""
    global _WIN_TIMER_ACTIVE
    if sys.platform.startswith("win") and not _WIN_TIMER_ACTIVE:
        try:
            ctypes.windll.winmm.timeBeginPeriod(1)
            _WIN_TIMER_ACTIVE = True
        except Exception:
            pass


def disable_windows_high_res_timer():
    global _WIN_TIMER_ACTIVE
    if sys.platform.startswith("win") and _WIN_TIMER_ACTIVE:
        try:
            ctypes.windll.winmm.timeEndPeriod(1)
        except Exception:
            pass
        _WIN_TIMER_ACTIVE = False


def precise_sleep_until(target_perf_counter: float):
    """Sub-millisecond frame pacer: sleeps coarse remainder, spins only final <1.2ms."""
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
        try:
            with mss.mss() as sct:
                return min(3, max(1, len(sct.monitors) - 1))
        except Exception:
            pass
    return 1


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
    # Row-first slicing is C-contiguous & 5x faster than numpy->PIL->numpy roundtrip!
    return np.ascontiguousarray(arr[y_idx][:, x_idx])


def encode_rgb_frame_fast(frame_data, max_width: int, quality: int, colorspace: str = "RGB") -> bytes:
    """
    Ultra-fast zero-copy JPEG encoder supporting native BGRA / RGB numpy arrays (releases Python GIL!)
    and fast Pillow BGRX/RGB fallback.
    """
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
        raise RuntimeError("Pillow non installé (cliquez sur '⚡ Boost GPU').")

    if np is not None and isinstance(frame_data, np.ndarray):
        arr = _fast_downscale_np(frame_data, max_width)
        if colorspace == "BGRA":
            img = Image.fromarray(arr[:, :, 2::-1], mode="RGB")
        else:
            img = Image.fromarray(arr)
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
    """Finds the next 4-byte (00 00 00 01) or 3-byte (00 00 01) Annex-B NAL start code."""
    i = data.find(b"\x00\x00\x01", start)
    if i < 0:
        return -1, 0
    if i > 0 and data[i - 1] == 0 and i - 1 >= start:
        return i - 1, 4
    return i, 3


class PrismVrServerEngine:
    """Stoppable multi-threaded PrismVR streaming engine (H.264 HW + DXGI Turbo JPEG)."""

    def __init__(self, log_cb, stats_cb):
        self.log = log_cb
        self.on_stats = stats_cb
        self.stop_event = threading.Event()
        self.server_sock = None
        self.client_sockets = []
        self.client_lock = threading.Lock()
        self.last_client_ip = None
        self.threads = []
        self.running = False

    def start(self, port: int, fps: int, width: int, quality: int, use_h264: bool, bitrate: str, single_monitor: bool):
        if self.running:
            return
        self.stop_event.clear()
        self.running = True
        self.cfg = dict(
            port=port,
            fps=fps,
            width=width,
            quality=quality,
            use_h264=use_h264,
            bitrate=bitrate,
            single_monitor=single_monitor,
        )

        mon_count = 1 if (single_monitor or use_h264 or dxcam is not None) else detect_monitor_count()
        t_udp = threading.Thread(
            target=self._udp_beacon_loop,
            args=(port, mon_count, 1 if use_h264 else 0),
            daemon=True,
        )
        t_tcp = threading.Thread(target=self._tcp_accept_loop, args=(port,), daemon=True)
        self.threads = [t_udp, t_tcp]
        t_udp.start()
        t_tcp.start()

    def stop(self):
        if not self.running:
            return
        self.running = False
        self.stop_event.set()
        if self.server_sock is not None:
            try:
                self.server_sock.close()
            except OSError:
                pass
            self.server_sock = None
        with self.client_lock:
            for cs in list(self.client_sockets):
                try:
                    cs.close()
                except OSError:
                    pass
            self.client_sockets.clear()
        self.on_stats("Arrêté", 0.0, "-")
        self.log("Serveur arrêté proprement.")

    def _udp_beacon_loop(self, tcp_port: int, monitor_count: int, supports_h264: int):
        hostname = socket.gethostname()
        payload = f"PRISMVR_HOST|{hostname}|{tcp_port}|{monitor_count}|{supports_h264}".encode("utf-8")
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            sock.bind(("", DISCOVERY_PORT))
        except OSError:
            pass
        sock.settimeout(0.8)

        try:
            while not self.stop_event.is_set():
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
                    time.sleep(0.5)
        finally:
            try:
                sock.close()
            except OSError:
                pass

    def _tcp_accept_loop(self, port: int):
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            srv.bind(("0.0.0.0", port))
            srv.listen(4)
            srv.settimeout(0.6)
            self.server_sock = srv
        except OSError as exc:
            self.log(f"[Erreur] Impossible d'ouvrir le port {port} : {exc}")
            self.running = False
            self.on_stats("Erreur port", 0.0, "-")
            return

        ip = get_local_lan_ip()
        mode = f"H.264 ({self.cfg['bitrate']})" if self.cfg["use_h264"] else "Turbo JPEG"
        self.log(f"Serveur prêt sur {ip}:{port} | {mode} | Cible {self.cfg['fps']} FPS ({self.cfg['width']}px)")
        self.on_stats("En attente du S23 Ultra...", 0.0, "-")

        while not self.stop_event.is_set():
            try:
                client, addr = srv.accept()
            except socket.timeout:
                continue
            except OSError:
                break

            with self.client_lock:
                self.client_sockets.append(client)
            self.last_client_ip = addr[0]
            t = threading.Thread(target=self._handle_client, args=(client, addr), daemon=True)
            t.start()

        try:
            srv.close()
        except OSError:
            pass

    def _handle_client(self, conn: socket.socket, addr):
        self.log(f"Casque VR connecté : {addr[0]}")
        self.on_stats(f"Connecté ({addr[0]})", 0.0, "Démarrage...")
        conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        conn.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 4 * 1024 * 1024)
        conn.settimeout(5.0)

        try:
            if self.cfg["use_h264"]:
                ok = self._stream_h264(conn, addr)
                if ok:
                    return
            self._stream_turbo_jpeg(conn, addr)
        finally:
            with self.client_lock:
                if conn in self.client_sockets:
                    self.client_sockets.remove(conn)
            try:
                conn.close()
            except OSError:
                pass
            if not self.stop_event.is_set():
                self.on_stats("En attente du S23 Ultra...", 0.0, "-")
            self.log(f"Casque déconnecté : {addr[0]}")

    def _stream_h264(self, conn: socket.socket, addr) -> bool:
        ffmpeg_bin = shutil.which("ffmpeg")
        if not ffmpeg_bin:
            self.log("FFmpeg absent du PATH -> bascule automatique en Turbo JPEG.")
            return False

        target_fps = self.cfg["fps"]
        max_width = self.cfg["width"]
        bitrate = self.cfg["bitrate"]

        encoders = [
            ("h264_nvenc", ["-preset", "p1", "-tune", "ull", "-rc", "cbr", "-zerolatency", "1", "-bf", "0", "-g", str(target_fps)]),
            ("h264_amf", ["-quality", "speed", "-usage", "ultralowlatency", "-bf", "0", "-g", str(target_fps)]),
            ("h264_qsv", ["-preset", "veryfast", "-low_power", "1", "-bf", "0", "-g", str(target_fps)]),
            ("libx264", ["-preset", "ultrafast", "-tune", "zerolatency", "-bf", "0", "-g", str(target_fps)]),
        ]
        is_win = sys.platform.startswith("win")
        scale_filter = f"scale='min({max_width},iw)':-2:flags=fast_bilinear,format=yuv420p"
        captures = [
            ("ddagrab", ["-filter_complex", f"ddagrab=framerate={target_fps}:draw_mouse=1,hwdownload,format=bgra,{scale_filter}"]),
            ("gdigrab", ["-f", "gdigrab", "-framerate", str(target_fps), "-draw_mouse", "1", "-i", "desktop", "-vf", scale_filter]),
        ] if is_win else [
            ("x11grab", ["-f", "x11grab", "-framerate", str(target_fps), "-i", ":0.0", "-vf", scale_filter]),
        ]

        proc = None
        chosen_enc = ""
        chosen_cap = ""
        creation_flags = subprocess.CREATE_NO_WINDOW if is_win and hasattr(subprocess, "CREATE_NO_WINDOW") else 0

        for cap_name, cap_args in captures:
            for enc_name, enc_flags in encoders:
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
                    tp = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, bufsize=0, creationflags=creation_flags)
                    time.sleep(0.45)
                    if tp.poll() is None:
                        proc = tp
                        chosen_enc = enc_name
                        chosen_cap = cap_name
                        break
                    tp.kill()
                except OSError:
                    continue
            if proc is not None:
                break

        if proc is None:
            self.log("FFmpeg H.264 indisponible -> bascule en Turbo JPEG.")
            return False

        self.log(f"H.264 actif : {chosen_cap} + {chosen_enc} @ {target_fps} FPS ({bitrate})")
        seq = 0
        sent_frames = 0
        last_log = time.perf_counter()
        buf = bytearray()
        pending_hdr = bytearray()
        fd = proc.stdout.fileno()

        try:
            while not self.stop_event.is_set():
                r, _, _ = select.select([conn], [], [], 0.0)
                if r:
                    inc = conn.recv(1024)
                    if not inc:
                        break
                    if b"PING" in inc:
                        conn.sendall(struct.pack(">4sBBHI", MAGIC, FRAME_PONG, 0, seq & 0xFFFF, 0))

                chunk = os.read(fd, 65536)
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
                            pending_hdr.extend(nal)
                        else:
                            au = (bytes(pending_hdr) + nal) if pending_hdr else nal
                            pending_hdr.clear()
                            hdr = struct.pack(">4sBBHI", MAGIC, FRAME_H264, 0, seq & 0xFFFF, len(au))
                            conn.sendall(hdr + au)
                            seq = (seq + 1) & 0xFFFF
                            sent_frames += 1

                now = time.perf_counter()
                if now - last_log >= 1.0:
                    fps_real = sent_frames / (now - last_log)
                    self.on_stats(f"Stream actif ({addr[0]})", fps_real, f"H.264 {chosen_enc}")
                    sent_frames = 0
                    last_log = now
        except (BrokenPipeError, ConnectionResetError, OSError):
            pass
        finally:
            try:
                proc.kill()
            except Exception:
                pass
        return True

    def _stream_turbo_jpeg(self, conn: socket.socket, addr):
        if mss is None and dxcam is None and ImageGrab is None:
            self.log("[Erreur] Aucun moteur de capture installé ! Cliquez sur '⚡ Boost GPU' puis relancez.")
            return

        enable_windows_high_res_timer()
        target_fps = self.cfg["fps"]
        max_width = self.cfg["width"]
        quality = self.cfg["quality"]
        single_monitor = self.cfg["single_monitor"]

        client_stop = threading.Event()
        slot_cond = threading.Condition()
        latest_slots = {}
        latest_seq = {}
        send_lock = threading.Lock()

        # Parallel 3-worker encode pool: simplejpeg & Pillow C encoders release the Python GIL,
        # overlapping capture + downscale + JPEG encoding to shatter the ~34.5 FPS serial ceiling!
        encode_pool = ThreadPoolExecutor(max_workers=3, thread_name_prefix="prism_enc")
        inflight_sem = threading.Semaphore(4)

        use_dxcam = dxcam is not None and sys.platform.startswith("win")
        active_cap = ["DXGI GPU" if use_dxcam else ("MSS C-Fast" if mss is not None else "ImageGrab")]
        enc_label = "TurboJPEG×3" if simplejpeg is not None else "Pillow×3"
        self.log(f"Pipeline Turbo ×3 : {active_cap[0]} + {enc_label} @ {target_fps} FPS ({max_width}px, Q={quality})")

        def submit_encode(mon_idx: int, seq_id: int, frame_obj, colorspace: str):
            # Non-blocking backpressure: if all 4 encode slots are busy, drop frame immediately (0ms latency!)
            if not inflight_sem.acquire(blocking=False):
                return

            def _job():
                try:
                    jpg = encode_rgb_frame_fast(frame_obj, max_width, quality, colorspace=colorspace)
                    with slot_cond:
                        if seq_id > latest_seq.get(mon_idx, -1):
                            latest_seq[mon_idx] = seq_id
                            latest_slots[mon_idx] = jpg
                            slot_cond.notify()
                except Exception:
                    pass
                finally:
                    inflight_sem.release()

            encode_pool.submit(_job)

        def ping_reader_worker():
            """Dedicated lightweight PING reader so the hot video sender never stalls on select()."""
            conn.settimeout(0.4)
            try:
                while not client_stop.is_set() and not self.stop_event.is_set():
                    try:
                        inc = conn.recv(1024)
                        if not inc:
                            client_stop.set()
                            break
                        if b"PING" in inc:
                            pong = struct.pack(">4sBBHI", MAGIC, FRAME_PONG, 0, 0, 0)
                            with send_lock:
                                conn.sendall(pong)
                    except socket.timeout:
                        continue
                    except OSError:
                        client_stop.set()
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
                    # Native BGRA avoids dxcam's CPU BGRA->RGB swap -> faster DXGI capture!
                    cam = dxcam.create(output_idx=0, output_color="BGRA")
                    if cam is None:
                        raise RuntimeError("dxcam.create() a renvoyé None")
                    cam.start(target_fps=min(target_fps, 240), video_mode=True)
                    start_wait = time.perf_counter()
                    got_any_frame = False
                    next_t = time.perf_counter()
                    while not client_stop.is_set() and not self.stop_event.is_set():
                        frame = cam.get_latest_frame()
                        if frame is None:
                            if not got_any_frame and (time.perf_counter() - start_wait) > 1.5:
                                raise RuntimeError("0 image reçue en 1.5s (GPU hybride/Optimus)")
                            time.sleep(0.001)
                            continue
                        got_any_frame = True
                        cap_seq += 1
                        submit_encode(0, cap_seq, frame, "BGRA")
                        next_t += frame_interval
                        now_c = time.perf_counter()
                        if next_t > now_c:
                            precise_sleep_until(next_t)
                        else:
                            next_t = now_c
                except Exception as exc:
                    self.log(f"dxcam indisponible ({exc}) -> bascule MSS C-Fast ×3...")
                finally:
                    if cam is not None:
                        try:
                            cam.stop()
                        except Exception:
                            pass

            if client_stop.is_set() or self.stop_event.is_set():
                return

            if mss is not None:
                active_cap[0] = "MSS C-Fast"
                try:
                    with mss.mss() as sct:
                        monitors = sct.monitors[1:] or [sct.monitors[0]]
                        monitors = monitors[:1] if single_monitor else monitors[:3]
                        next_t = time.perf_counter()
                        while not client_stop.is_set() and not self.stop_event.is_set():
                            for idx, mon in enumerate(monitors):
                                if client_stop.is_set() or self.stop_event.is_set():
                                    break
                                raw = sct.grab(mon)
                                cap_seq += 1
                                if simplejpeg is not None and np is not None:
                                    # Zero-copy BGRA view directly to libjpeg-turbo SIMD (no channel swap!)
                                    bgra = np.frombuffer(raw.bgra, dtype=np.uint8).reshape(raw.height, raw.width, 4)
                                    submit_encode(idx, cap_seq, bgra, "BGRA")
                                else:
                                    # C-level BGRX->RGB unpack (10x faster than mss's Python raw.rgb!)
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
                    self.log(f"MSS erreur ({exc}) -> bascule ImageGrab...")

            if ImageGrab is not None and not client_stop.is_set() and not self.stop_event.is_set():
                active_cap[0] = "ImageGrab"
                try:
                    next_t = time.perf_counter()
                    while not client_stop.is_set() and not self.stop_event.is_set():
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
                    self.log(f"[Erreur Capture] {exc}")

        ping_thread = threading.Thread(target=ping_reader_worker, daemon=True)
        worker = threading.Thread(target=capture_worker, daemon=True)
        ping_thread.start()
        worker.start()

        seq = 0
        sent = 0
        last_log = time.perf_counter()
        try:
            while not self.stop_event.is_set() and not client_stop.is_set():
                batch = []
                with slot_cond:
                    if not latest_slots:
                        slot_cond.wait(timeout=0.04)
                    if latest_slots:
                        batch = list(latest_slots.items())
                        latest_slots.clear()

                for idx, jpg in batch:
                    hdr = struct.pack(">4sBBHI", MAGIC, FRAME_JPEG, idx, seq & 0xFFFF, len(jpg))
                    with send_lock:
                        conn.sendall(hdr + jpg)
                    seq = (seq + 1) & 0xFFFF
                    sent += 1

                now = time.perf_counter()
                if now - last_log >= 1.0:
                    fps_real = sent / (now - last_log)
                    self.on_stats(f"Stream actif ({addr[0]})", fps_real, f"{active_cap[0]} + {enc_label}")
                    sent = 0
                    last_log = now
        except (BrokenPipeError, ConnectionResetError, OSError):
            pass
        finally:
            client_stop.set()
            with slot_cond:
                slot_cond.notify_all()
            encode_pool.shutdown(wait=False)


class JoyConPcUdpBridge:
    """Optional PC Bluetooth Joy-Con IMU -> Android UDP 9878 relay (120Hz quaternion packets)."""

    def __init__(self, log_cb, target_ip_provider):
        self.log = log_cb
        self.get_target_ip = target_ip_provider
        self.stop_event = threading.Event()
        self.thread = None
        self.running = False

    def start(self):
        if self.running:
            return
        if JoyCon is None:
            self.log("[Joy-Con Pont PC] Installez le support PC : python -m pip install joycon-python hidapi pyglm")
            return
        self.stop_event.clear()
        self.running = True
        self.thread = threading.Thread(target=self._loop, daemon=True)
        self.thread.start()

    def stop(self):
        self.running = False
        self.stop_event.set()

    def _loop(self):
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)

        devices = {}
        try:
            lid = get_L_id()
            if lid and lid[0] is not None:
                devices["L"] = JoyCon(*lid)
                self.log("[Joy-Con Pont PC] Joy-Con Gauche détecté !")
        except Exception:
            pass
        try:
            rid = get_R_id()
            if rid and rid[0] is not None:
                devices["R"] = JoyCon(*rid)
                self.log("[Joy-Con Pont PC] Joy-Con Droit détecté !")
        except Exception:
            pass

        if not devices:
            self.log("[Joy-Con Pont PC] Aucun Joy-Con appairé au PC. Appairez-les en Bluetooth Windows ou sur le S23 Ultra.")
            self.running = False
            sock.close()
            return

        quats = {side: [1.0, 0.0, 0.0, 0.0] for side in devices}
        biases = {side: [0.0, 0.0, 0.0] for side in devices}
        last_t = time.perf_counter()
        next_tick = last_t

        try:
            while not self.stop_event.is_set():
                now = time.perf_counter()
                dt = max(0.002, min(0.04, now - last_t))
                last_t = now
                target_ip = self.get_target_ip() or "255.255.255.255"

                for side, jc in devices.items():
                    try:
                        st = jc.get_status()
                        gyro = st.get("gyro", {})
                        # Convert raw Joy-Con gyro counts (~0.061 deg/s) to rad/s
                        rx = gyro.get("x", 0) * 0.001065
                        ry = gyro.get("y", 0) * 0.001065
                        rz = gyro.get("z", 0) * 0.001065

                        # Map Joy-Con R/L raw axes to right-handed OpenGL Head-Local (+X right, +Y up, -Z fwd)
                        if side == "R":
                            mx, my, mz = -ry, rz, -rx
                        else:
                            mx, my, mz = ry, rz, rx

                        # Auto stationary gyro-bias calibration
                        b = biases[side]
                        if math.sqrt(mx * mx + my * my + mz * mz) < 0.07:
                            b[0] += (mx - b[0]) * 0.03
                            b[1] += (my - b[1]) * 0.03
                            b[2] += (mz - b[2]) * 0.03
                        gx, gy, gz = mx - b[0], my - b[1], mz - b[2]

                        qw, qx, qy, qz = quats[side]
                        hx, hy, hz = gx * 0.5 * dt, gy * 0.5 * dt, gz * 0.5 * dt
                        th = math.sqrt(hx * hx + hy * hy + hz * hz)
                        if th > 1e-6:
                            s = math.sin(th) / th
                            dqw, dqx, dqy, dqz = math.cos(th), hx * s, hy * s, hz * s
                        else:
                            dqw, dqx, dqy, dqz = 1.0, hx, hy, hz
                        nw = qw * dqw - qx * dqx - qy * dqy - qz * dqz
                        nx = qw * dqx + qx * dqw + qy * dqz - qz * dqy
                        ny = qw * dqy - qx * dqz + qy * dqw + qz * dqx
                        nz = qw * dqz + qx * dqy - qy * dqx + qz * dqw
                        norm = max(1e-5, math.sqrt(nw * nw + nx * nx + ny * ny + nz * nz))
                        quats[side] = [nw / norm, nx / norm, ny / norm, nz / norm]

                        btns = st.get("buttons", {})
                        shared = btns.get("shared", {})
                        side_btns = btns.get("right" if side == "R" else "left", {})
                        trig = 1 if (side_btns.get("zr", 0) or side_btns.get("r", 0) or side_btns.get("zl", 0) or side_btns.get("l", 0)) else 0
                        recenter = 1 if (shared.get("home", 0) or shared.get("capture", 0) or shared.get("plus", 0) or shared.get("minus", 0)) else 0
                        if recenter:
                            quats[side] = [1.0, 0.0, 0.0, 0.0]

                        stick = st.get("analog-sticks", {}).get("right" if side == "R" else "left", {})
                        sx = max(-1.0, min(1.0, (stick.get("horizontal", 2048) - 2048) / 1400.0))
                        sy = max(-1.0, min(1.0, (stick.get("vertical", 2048) - 2048) / 1400.0))

                        q = quats[side]
                        msg = f"JC|{side}|{q[0]:.4f}|{q[1]:.4f}|{q[2]:.4f}|{q[3]:.4f}|{trig}|{sx:.2f}|{sy:.2f}|{recenter}".encode("utf-8")
                        sock.sendto(msg, (target_ip, JOYCON_UDP_PORT))
                    except Exception:
                        continue
                next_tick += 1.0 / 120.0
                if next_tick < time.perf_counter():
                    next_tick = time.perf_counter()
                precise_sleep_until(next_tick)
        finally:
            self.running = False
            sock.close()


class PrismVrDesktopApp(tk.Tk):
    """Modern dark-theme PrismVR Studio desktop launcher & controller."""

    BG = "#0B0D17"
    CARD = "#141829"
    ACCENT = "#7C4DFF"
    CYAN = "#38F2E6"
    GREEN = "#2ECC71"
    RED = "#FF4757"
    TEXT = "#F4F6FF"
    MUTED = "#9AA4C4"

    def __init__(self):
        super().__init__()
        self.title("PrismVR Studio PC — Serveur 240 Hz & Joy-Con")
        self.geometry("720x690")
        self.minsize(640, 620)
        self.configure(bg=self.BG)

        self.log_queue = queue.Queue()
        self.engine = PrismVrServerEngine(self._enqueue_log, self._on_engine_stats)
        self.jc_bridge = JoyConPcUdpBridge(self._enqueue_log, lambda: self.engine.last_client_ip)

        # Reactive settings vars
        self.var_fps = tk.IntVar(value=120)
        self.var_width = tk.IntVar(value=1280)
        self.var_quality = tk.IntVar(value=70)
        self.var_bitrate = tk.StringVar(value="18M")
        self.var_codec = tk.StringVar(value="Turbo JPEG (Universel)")
        self.var_single_mon = tk.BooleanVar(value=True)
        self.var_joycon_bridge = tk.BooleanVar(value=False)

        self.var_status = tk.StringVar(value="Prêt à démarrer")
        self.var_fps_live = tk.StringVar(value="0 FPS")
        self.var_pipe_live = tk.StringVar(value="-")

        self._build_ui()
        self._poll_logs()
        self.protocol("WM_DELETE_WINDOW", self._on_close)

    def _build_ui(self):
        # Header
        header = tk.Frame(self, bg=self.BG)
        header.pack(fill="x", padx=20, pady=(16, 10))

        title_col = tk.Frame(header, bg=self.BG)
        title_col.pack(side="left")
        tk.Label(
            title_col, text="PrismVR Studio PC", fg=self.TEXT, bg=self.BG,
            font=("Segoe UI", 20, "bold")
        ).pack(anchor="w")
        tk.Label(
            title_col, text="Serveur VR 120–240 Hz • Galaxy S23 Ultra & Pont Joy-Con",
            fg=self.MUTED, bg=self.BG, font=("Segoe UI", 10)
        ).pack(anchor="w")

        ip_badge = tk.Frame(header, bg=self.CARD, highlightbackground="#2A3152", highlightthickness=1)
        ip_badge.pack(side="right", padx=4)
        self.lan_ip = get_local_lan_ip()
        tk.Label(
            ip_badge, text=f"IP PC : {self.lan_ip}:9876", fg=self.CYAN, bg=self.CARD,
            font=("Consolas", 11, "bold"), padx=12, pady=6
        ).pack()

        # Quick Presets Row
        presets_card = tk.Frame(self, bg=self.CARD, highlightbackground="#242B47", highlightthickness=1)
        presets_card.pack(fill="x", padx=20, pady=6)
        tk.Label(
            presets_card, text="Préréglages rapides (1 clic)", fg=self.TEXT, bg=self.CARD,
            font=("Segoe UI", 10, "bold")
        ).pack(anchor="w", padx=14, pady=(10, 6))

        prow = tk.Frame(presets_card, bg=self.CARD)
        prow.pack(fill="x", padx=12, pady=(0, 12))

        self._preset_btn(prow, "Turbo Wi-Fi 120 FPS\n(120 FPS • 960px • JPEG×3)", lambda: self._apply_preset(120, 960, 62, "12M", False)).pack(side="left", expand=True, fill="x", padx=4)
        self._preset_btn(prow, "Équilibré HD 120 FPS\n(120 FPS • 1280px • JPEG×3)", lambda: self._apply_preset(120, 1280, 66, "16M", False)).pack(side="left", expand=True, fill="x", padx=4)
        self._preset_btn(prow, "PC Gamer 240 FPS\n(240 FPS • 1080p • H.264)", lambda: self._apply_preset(240, 1920, 78, "24M", True)).pack(side="left", expand=True, fill="x", padx=4)

        # Settings Card
        cfg_card = tk.Frame(self, bg=self.CARD, highlightbackground="#242B47", highlightthickness=1)
        cfg_card.pack(fill="x", padx=20, pady=6)

        grid = tk.Frame(cfg_card, bg=self.CARD)
        grid.pack(fill="x", padx=14, pady=12)

        # Row 0: Codec & Resolution
        tk.Label(grid, text="Mode vidéo :", fg=self.MUTED, bg=self.CARD, font=("Segoe UI", 10)).grid(row=0, column=0, sticky="w", pady=4)
        codec_box = ttk.Combobox(
            grid, textvariable=self.var_codec, state="readonly", width=24,
            values=["Turbo JPEG (Universel)", "H.264 Matériel (FFmpeg 240 FPS)"]
        )
        codec_box.grid(row=0, column=1, sticky="w", padx=(6, 18), pady=4)

        tk.Label(grid, text="Largeur :", fg=self.MUTED, bg=self.CARD, font=("Segoe UI", 10)).grid(row=0, column=2, sticky="w", pady=4)
        width_box = ttk.Combobox(
            grid, textvariable=self.var_width, state="readonly", width=12,
            values=[960, 1280, 1600, 1920]
        )
        width_box.grid(row=0, column=3, sticky="w", padx=6, pady=4)

        # Row 1: FPS & Quality/Bitrate
        tk.Label(grid, text="FPS Cible :", fg=self.MUTED, bg=self.CARD, font=("Segoe UI", 10)).grid(row=1, column=0, sticky="w", pady=4)
        fps_box = ttk.Combobox(
            grid, textvariable=self.var_fps, state="readonly", width=12,
            values=[60, 90, 120, 165, 240]
        )
        fps_box.grid(row=1, column=1, sticky="w", padx=(6, 18), pady=4)

        tk.Label(grid, text="Qualité / Débit :", fg=self.MUTED, bg=self.CARD, font=("Segoe UI", 10)).grid(row=1, column=2, sticky="w", pady=4)
        qframe = tk.Frame(grid, bg=self.CARD)
        qframe.grid(row=1, column=3, sticky="w", padx=6, pady=4)
        tk.Spinbox(qframe, from_=40, to=92, textvariable=self.var_quality, width=5, bg="#1E243B", fg=self.TEXT, insertbackground=self.TEXT).pack(side="left")
        tk.Label(qframe, text=" / ", fg=self.MUTED, bg=self.CARD).pack(side="left")
        ttk.Combobox(qframe, textvariable=self.var_bitrate, state="readonly", width=6, values=["8M", "12M", "18M", "24M", "35M"]).pack(side="left")

        # Row 2: Toggles
        toggles = tk.Frame(cfg_card, bg=self.CARD)
        toggles.pack(fill="x", padx=14, pady=(0, 10))
        tk.Checkbutton(
            toggles, text="Écran principal uniquement (max FPS)", variable=self.var_single_mon,
            bg=self.CARD, fg=self.TEXT, selectcolor="#1E243B", activebackground=self.CARD, activeforeground=self.TEXT,
            font=("Segoe UI", 9)
        ).pack(side="left", padx=(0, 16))
        tk.Checkbutton(
            toggles, text="Pont Gyro Joy-Con PC → Android (UDP 9878)", variable=self.var_joycon_bridge,
            command=self._toggle_joycon_bridge,
            bg=self.CARD, fg=self.CYAN, selectcolor="#1E243B", activebackground=self.CARD, activeforeground=self.CYAN,
            font=("Segoe UI", 9, "bold")
        ).pack(side="left")

        # Action Buttons (Start + GPU Install + USB-C ADB)
        actions = tk.Frame(self, bg=self.BG)
        actions.pack(fill="x", padx=20, pady=8)

        self.btn_start = tk.Button(
            actions, text="▶  DÉMARRER LE SERVEUR", command=self._toggle_server,
            bg=self.ACCENT, fg="white", activebackground="#6838E8", activeforeground="white",
            font=("Segoe UI", 12, "bold"), relief="flat", cursor="hand2", padx=18, pady=12
        )
        self.btn_start.pack(side="left", expand=True, fill="x", padx=(0, 8))

        tk.Button(
            actions, text="⚡ Boost GPU", command=self._install_gpu_boost,
            bg="#1E2642", fg=self.CYAN, activebackground="#29345A", activeforeground=self.CYAN,
            font=("Segoe UI", 9, "bold"), relief="flat", cursor="hand2", padx=10, pady=12
        ).pack(side="left", padx=3)

        tk.Button(
            actions, text="🔓 Pare-feu 9876", command=self._open_windows_firewall,
            bg="#1E2642", fg="#FFB84D", activebackground="#29345A", activeforeground="#FFB84D",
            font=("Segoe UI", 9, "bold"), relief="flat", cursor="hand2", padx=10, pady=12
        ).pack(side="left", padx=3)

        tk.Button(
            actions, text="🔌 USB-C (ADB)", command=self._run_adb_reverse,
            bg="#1E2642", fg=self.TEXT, activebackground="#29345A", activeforeground=self.TEXT,
            font=("Segoe UI", 9, "bold"), relief="flat", cursor="hand2", padx=10, pady=12
        ).pack(side="left", padx=(3, 0))

        # Status & Diagnostics Bar
        diag = tk.Frame(self, bg=self.CARD, highlightbackground="#242B47", highlightthickness=1)
        diag.pack(fill="x", padx=20, pady=6)

        row_st = tk.Frame(diag, bg=self.CARD)
        row_st.pack(fill="x", padx=14, pady=(8, 4))
        tk.Label(row_st, text="État :", fg=self.MUTED, bg=self.CARD, font=("Segoe UI", 9)).pack(side="left")
        tk.Label(row_st, textvariable=self.var_status, fg=self.GREEN, bg=self.CARD, font=("Segoe UI", 10, "bold")).pack(side="left", padx=(6, 18))
        tk.Label(row_st, textvariable=self.var_fps_live, fg=self.CYAN, bg=self.CARD, font=("Consolas", 11, "bold")).pack(side="right")
        tk.Label(row_st, textvariable=self.var_pipe_live, fg=self.MUTED, bg=self.CARD, font=("Segoe UI", 9)).pack(side="right", padx=12)

        # Installed modules summary
        mods_text = (
            f"dxcam (GPU): {'OK' if dxcam else 'Non'}  •  "
            f"simplejpeg: {'OK' if simplejpeg else 'Non'}  •  "
            f"FFmpeg: {'OK' if shutil.which('ffmpeg') else 'Non'}  •  "
            f"ADB: {'OK' if shutil.which('adb') else 'Non'}  •  "
            f"JoyCon-PC: {'OK' if JoyCon else 'Optionnel'}"
        )
        self.lbl_mods = tk.Label(diag, text=mods_text, fg=self.MUTED, bg=self.CARD, font=("Consolas", 8))
        self.lbl_mods.pack(anchor="w", padx=14, pady=(0, 8))

        # Live Console Log
        log_frame = tk.Frame(self, bg=self.CARD, highlightbackground="#242B47", highlightthickness=1)
        log_frame.pack(fill="both", expand=True, padx=20, pady=(4, 16))
        self.txt_log = tk.Text(
            log_frame, bg="#0D101E", fg="#D8DEFF", font=("Consolas", 9),
            relief="flat", state="disabled", wrap="word", padx=10, pady=8
        )
        self.txt_log.pack(fill="both", expand=True)

        self._enqueue_log("Bienvenue dans PrismVR Studio PC !")
        self._enqueue_log(f"Adresse détectée : {self.lan_ip}:9876 (détection auto active dans l'app Android).")
        if dxcam is None and sys.platform.startswith("win"):
            self._enqueue_log("Conseil : cliquez sur '⚡ Installer Boost GPU' pour passer à 60–240 FPS fluides !")

    def _preset_btn(self, parent, text, cmd):
        return tk.Button(
            parent, text=text, command=cmd,
            bg="#1C223B", fg=self.TEXT, activebackground="#2A3359", activeforeground="white",
            font=("Segoe UI", 9), relief="flat", cursor="hand2", pady=8
        )

    def _apply_preset(self, fps: int, width: int, quality: int, bitrate: str, h264: bool):
        self.var_fps.set(fps)
        self.var_width.set(width)
        self.var_quality.set(quality)
        self.var_bitrate.set(bitrate)
        self.var_codec.set("H.264 Matériel (FFmpeg 240 FPS)" if h264 else "Turbo JPEG (Universel)")
        self._enqueue_log(f"Préréglage appliqué : {fps} FPS • {width}px • {'H.264 ' + bitrate if h264 else f'JPEG Q={quality}'}")

    def _toggle_server(self):
        if self.engine.running:
            self.engine.stop()
            self.btn_start.configure(text="▶  DÉMARRER LE SERVEUR", bg=self.ACCENT)
        else:
            use_h264 = "H.264" in self.var_codec.get()
            self.engine.start(
                port=9876,
                fps=int(self.var_fps.get()),
                width=int(self.var_width.get()),
                quality=int(self.var_quality.get()),
                use_h264=use_h264,
                bitrate=self.var_bitrate.get(),
                single_monitor=bool(self.var_single_mon.get()),
            )
            self.btn_start.configure(text="■  ARRÊTER LE SERVEUR", bg=self.RED)

    def _toggle_joycon_bridge(self):
        if self.var_joycon_bridge.get():
            self.jc_bridge.start()
        else:
            self.jc_bridge.stop()
            self._enqueue_log("[Joy-Con Pont PC] Arrêté.")

    def _install_gpu_boost(self):
        def worker():
            self._enqueue_log("1/2 Installation des modules essentiels (mss + pillow)...")
            try:
                res_base = subprocess.run([sys.executable, "-m", "pip", "install", "--upgrade", "mss", "pillow"], capture_output=True, text=True)
                if res_base.returncode == 0:
                    self._enqueue_log("Modules essentiels (mss + pillow) installés !")
                else:
                    self._enqueue_log(f"Avertissement pip base : {res_base.stderr.strip()[:160]}")
                self._enqueue_log("2/2 Installation des accélérateurs optionnels (numpy, simplejpeg, dxcam)...")
                for pkg in ("numpy", "simplejpeg", "dxcam"):
                    r = subprocess.run([sys.executable, "-m", "pip", "install", "--upgrade", pkg], capture_output=True, text=True)
                    status = "OK" if r.returncode == 0 else "ignoré (fallback actif)"
                    self._enqueue_log(f"  • {pkg} : {status}")
                self._enqueue_log("Terminé ! Relancez PrismVR_PC_App.py pour activer les nouveaux modules.")
            except Exception as exc:
                self._enqueue_log(f"Erreur pip : {exc}")

        threading.Thread(target=worker, daemon=True).start()

    def _open_windows_firewall(self):
        if not sys.platform.startswith("win"):
            self._enqueue_log("Pare-feu : autorisez TCP 9876 et UDP 9877 sur votre système.")
            return

        def worker():
            self._enqueue_log("Demande d'autorisation Pare-feu Windows pour PrismVR (TCP 9876 / UDP 9877)...")
            ps_cmd = (
                "netsh advfirewall firewall delete rule name='PrismVR TCP 9876' ; "
                "netsh advfirewall firewall add rule name='PrismVR TCP 9876' dir=in action=allow protocol=TCP localport=9876 ; "
                "netsh advfirewall firewall delete rule name='PrismVR UDP 9877' ; "
                "netsh advfirewall firewall add rule name='PrismVR UDP 9877' dir=in action=allow protocol=UDP localport=9877"
            )
            try:
                res = subprocess.run(
                    ["powershell", "-NoProfile", "-Command", f"Start-Process cmd -ArgumentList '/c {ps_cmd}' -Verb RunAs -Wait"],
                    capture_output=True, text=True
                )
                if res.returncode == 0:
                    self._enqueue_log("Pare-feu Windows configuré ! Port TCP 9876 ouvert pour votre téléphone.")
                else:
                    self._enqueue_log("Autorisation annulée ou refusée. Vous pouvez aussi désactiver temporairement le pare-feu sur votre Wi-Fi privé.")
            except Exception as exc:
                self._enqueue_log(f"Erreur pare-feu : {exc}")

        threading.Thread(target=worker, daemon=True).start()

    def _run_adb_reverse(self):
        adb_bin = shutil.which("adb")
        if not adb_bin:
            self._enqueue_log("ADB introuvable dans le PATH (branchez en Wi-Fi 5GHz ou installez Android Platform-Tools).")
            return

        def worker():
            res = subprocess.run([adb_bin, "reverse", "tcp:9876", "tcp:9876"], capture_output=True, text=True)
            if res.returncode == 0:
                self._enqueue_log("USB-C Gigabit activé ! Dans l'app Android, cliquez sur 'Liaison USB-C directe'.")
            else:
                self._enqueue_log(f"ADB erreur (activez Débogage USB sur le S23 Ultra) : {res.stderr.strip()}")

        threading.Thread(target=worker, daemon=True).start()

    def _enqueue_log(self, msg: str):
        ts = time.strftime("%H:%M:%S")
        self.log_queue.put(f"[{ts}] {msg}")

    def _on_engine_stats(self, status_text: str, fps_val: float, pipe_text: str):
        self.after(0, lambda: (
            self.var_status.set(status_text),
            self.var_fps_live.set(f"{fps_val:.1f} FPS"),
            self.var_pipe_live.set(pipe_text),
        ))

    def _poll_logs(self):
        try:
            while True:
                line = self.log_queue.get_nowait()
                self.txt_log.configure(state="normal")
                self.txt_log.insert("end", line + "\n")
                self.txt_log.see("end")
                self.txt_log.configure(state="disabled")
        except queue.Empty:
            pass
        self.after(120, self._poll_logs)

    def _on_close(self):
        self.jc_bridge.stop()
        self.engine.stop()
        disable_windows_high_res_timer()
        self.destroy()


if __name__ == "__main__":
    app = PrismVrDesktopApp()
    app.mainloop()
