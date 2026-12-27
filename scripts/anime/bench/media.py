"""Local media experiments. FFmpeg is a decoder proxy, not the Mirror UI."""
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import shutil
import subprocess
import tempfile
from threading import Thread
from time import perf_counter_ns, sleep
from urllib.request import urlopen


def ff(*args):
    return subprocess.check_output(["ffmpeg", "-nostdin", "-loglevel", "error", *args])


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        name = self.path.lstrip("/")
        data = assets.get(name)
        if data is None:
            self.send_error(404)
            return
        if name not in warm:
            sleep(0.06 + len(data) / (5 * 1024 * 1024))
        self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Content-Type", "application/vnd.apple.mpegurl" if name.endswith("m3u8") else "video/mp2t")
        self.end_headers()
        try:
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            pass


def measure(label, initial, action):
    for i in range(8):
        for cached in ([False, True] if i % 2 == 0 else [True, False]):
            warm.clear()
            if cached:
                for name in initial:
                    with urlopen(base + name, timeout=5) as response:
                        assert response.read() == assets[name]
                    warm.add(name)
            start = perf_counter_ns()
            output = action(cached)
            us = (perf_counter_ns() - start) // 1000
            assert output
            digest = hashlib.sha256(output).digest()
            if i == 0 and not cached:
                reference = digest
            assert reference == digest
            if i:
                print(f"trial,{label},{i},{int(cached)},{us}", flush=True)


with tempfile.TemporaryDirectory() as tmp:
    folder = Path(tmp)
    playlist = folder / "video.m3u8"
    ff("-f", "lavfi", "-i", "testsrc2=size=1280x720:rate=24", "-t", "16",
       "-c:v", "libx264", "-threads", "3", "-preset", "veryfast", "-g", "48",
       "-sc_threshold", "0", "-f", "hls", "-hls_time", "2", "-hls_list_size", "0", str(playlist))
    assets = {p.name: p.read_bytes() for p in folder.iterdir()}
    warm = set()
    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    Thread(target=server.serve_forever, daemon=True).start()
    base = f"http://127.0.0.1:{server.server_port}/"
    print("fixture_bytes", sum(map(len, assets.values())))
    for label, second, names in [
        ("manifest", 0, ["video.m3u8"]),
        ("preload", 0, ["video.m3u8", "video0.ts", "video1.ts"]),
        ("seek", 8, list(assets)),
    ]:
        measure(label, names, lambda _: ff("-threads", "2", "-ss", str(second), "-i",
                base + "video.m3u8", "-frames:v", "1", "-f", "rawvideo", "pipe:1"))
    def download(_):
        with urlopen(base + "video.m3u8", timeout=5) as response:
            names = response.read().decode().splitlines()
        buf = bytearray()
        for name in names:
            if name.endswith(".ts"):
                with urlopen(base + name, timeout=5) as response:
                    buf.extend(response.read())
        return buf
    measure("reuse-four-of-eight", ["video%d.ts" % i for i in range(4)], download)
    server.shutdown()
    server.server_close()

    def publish(direct):
        final = folder / "published.mp4"
        temp = folder / "staged.mp4"
        ff("-y", "-i", str(playlist), "-c", "copy", str(final if direct else temp))
        if not direct:
            shutil.copyfile(temp, final)
            temp.unlink()
        data = final.read_bytes()
        final.unlink()
        return data

    measure("publish", [], publish)
