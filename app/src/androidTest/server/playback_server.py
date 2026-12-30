"""The other side of PlaybackDeviceCheck: an IPTV server that misbehaves on request.

    python app/src/androidTest/server/playback_server.py <folder for clips>

Makes the clips with ffmpeg if they are missing. short, cut and notable are movies of 20 seconds. Streams are on port 8090. Port 8091 takes orders:
/set?key=K&refuse=2&silent=6&novideo=6&blind=6&close=6   how streams of channel K behave, each one once
/set?key=K&fast=1                                sends as fast as it can be taken
/down?seconds=20                                 nothing listens on 8090 for a while
/log                                             every stream: key, opened, closed, headers
/clear                                           forgets the orders and the log
"""
import json, os, re, select, socket, subprocess, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

FOLDER = os.path.abspath(sys.argv[1])
SECONDS = 120
SHORT_SECONDS = 20
PACKET = 188
VIDEO_PID = 0x100
SLICE = re.compile(rb"\x00\x00\x01[\x01\x21\x41\x61\x25\x45\x65]")
AUTH = "Basic ZGVtbzpzZWNyZXQ="  # demo:secret

PICTURE = ["-f", "lavfi", "-i", f"testsrc2=size=320x180:rate=25:duration={SECONDS}"]
SOUND = ["-f", "lavfi", "-i", f"sine=frequency=440:sample_rate=48000:duration={SECONDS}"]
H264 = ["-c:v", "libx264", "-preset", "veryfast", "-b:v", "400k", "-g", "25", "-pix_fmt", "yuv420p"]
TS = ["-muxrate", "1500k", "-f", "mpegts"]
UHD_PICTURE = ["-f", "lavfi", "-i", f"testsrc2=size=3840x2160:rate=25:duration={SECONDS}"]
UHD = ["-c:v", "libx264", "-preset", "ultrafast", "-b:v", "24M", "-minrate", "24M", "-maxrate", "24M", "-bufsize", "24M",
       "-x264-params", "nal-hrd=cbr", "-g", "25", "-pix_fmt", "yuv420p", "-c:a", "aac", "-ac", "2", "-f", "mpegts"]
CLIPS = {
    "aac.ts": H264 + ["-c:a", "aac", "-ac", "2"] + TS,
    "ac3.ts": H264 + ["-c:a", "ac3", "-ac", "2"] + TS,
    "eac3.ts": H264 + ["-c:a", "eac3", "-ac", "2"] + TS,
    "dts.ts": H264 + ["-c:a", "dca", "-strict", "-2", "-ac", "2", "-b:a", "768k"] + TS,
    "mpeg2.ts": ["-c:v", "mpeg2video", "-b:v", "400k", "-g", "25", "-c:a", "aac", "-ac", "2"] + TS,
    "languages.ts": ["-map", "0:v", "-map", "1:a", "-map", "1:a", "-metadata:s:a:0", "language=eng",
                     "-metadata:s:a:1", "language=srp"] + H264 + ["-c:a", "aac", "-ac", "2"] + TS,
    "movie.mkv": H264 + ["-c:a", "eac3", "-ac", "2"],
}

CLUSTER, SEEK_TABLE = b"\x1f\x43\xb6\x75", b"\x1c\x53\xbb\x6b"

behavior, streams, lock = {}, [], threading.Lock()
started = time.time()


def make_clips():
    os.makedirs(FOLDER, exist_ok=True)
    for name, options in CLIPS.items():
        path = os.path.join(FOLDER, name)
        if not os.path.exists(path):
            subprocess.run(["ffmpeg", "-v", "error", "-y", *PICTURE, *SOUND, *options, path], check=True)
    uhd = os.path.join(FOLDER, "uhd.ts")
    if not os.path.exists(uhd):
        subprocess.run(["ffmpeg", "-v", "error", "-y", *UHD_PICTURE, *SOUND, *UHD, uhd], check=True)
    make_short_movies()
    make_parts("aac.ts", "part", 2)
    make_parts("uhd.ts", "partuhd", 10)


def make_short_movies():
    """A whole movie, one that ends between two clusters, and one that only lacks the seek table behind them."""
    short = os.path.join(FOLDER, "short.mkv")
    if not os.path.exists(short):
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", os.path.join(FOLDER, "movie.mkv"), "-t", str(SHORT_SECONDS),
                        "-c", "copy", "-cluster_time_limit", "1000", short], check=True)
    with open(short, "rb") as whole:
        data = whole.read()
    clusters = [found.start() for found in re.finditer(re.escape(CLUSTER), data)]
    table = data.rindex(SEEK_TABLE)
    for name, end in (("cut.mkv", clusters[len(clusters) // 2]), ("notable.mkv", table)):
        with open(os.path.join(FOLDER, name), "wb") as part:
            part.write(data[:end])


def make_parts(clip, name, seconds):
    if os.path.exists(os.path.join(FOLDER, name + "0.ts")):
        return
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", os.path.join(FOLDER, clip), "-c", "copy", "-f", "hls",
                    "-hls_time", str(seconds), "-hls_list_size", "0", "-hls_segment_filename",
                    os.path.join(FOLDER, name + "%d.ts"), os.path.join(FOLDER, name + ".m3u8")], check=True)


def take(key, what):
    """What was ordered for a channel, once."""
    with lock:
        orders = behavior.get(key, {})
        if what not in orders:
            return None
        value = orders[what]
        if what == "refuse" and value > 1:
            orders[what] = value - 1
        else:
            del orders[what]
        return value


def is_video(packet):
    return ((packet[1] & 0x1F) << 8 | packet[2]) == VIDEO_PID


def without_video(data):
    packets = (data[i:i + PACKET] for i in range(0, len(data), PACKET))
    return b"".join(p for p in packets if not is_video(p))


def blinded(data):
    """The video still arrives, but every picture in it is marked as padding, so none can be decoded."""
    packets = (data[i:i + PACKET] for i in range(0, len(data), PACKET))
    return b"".join(SLICE.sub(b"\x00\x00\x01\x0c", p) if is_video(p) else p for p in packets)


def gone(connection):
    """Whether the player closed its side."""
    if not select.select([connection], [], [], 0)[0]:
        return False
    try:
        return connection.recv(1) == b""
    except OSError:
        return True


class Streams(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def do_GET(self):
        self.close_connection = True
        path = urlsplit(self.path).path
        name = path.rsplit("/", 1)[-1]
        key = name.split(".")[0]
        entry = {"key": key, "opened": time.time(), "closed": None, "agent": self.headers.get("User-Agent"),
                 "range": self.headers.get("Range"), "status": 200, "path": path}
        with lock:
            streams.append(entry)
        try:
            self.answer(path, name, key, entry)
        except OSError:
            pass
        finally:
            entry["closed"] = time.time()

    def refuse(self, code, entry):
        entry["status"] = code
        self.send_response(code)
        self.send_header("Content-Length", "0")
        self.send_header("Connection", "close")
        self.end_headers()

    def answer(self, path, name, key, entry):
        if path.startswith("/login/"):
            if self.headers.get("Authorization") != AUTH:
                return self.refuse(401, entry)
        elif "/demo/secret/" not in path:
            return self.refuse(404, entry)
        if take(key, "refuse"):
            return self.refuse(403, entry)
        if name.startswith("part"):
            return self.file(os.path.join(FOLDER, name), entry)
        if key in ("hls", "bare"):
            return self.playlist("part", 2)
        if key == "uhdhls":
            return self.playlist("partuhd", 10)
        if name.endswith(".mkv"):
            path = os.path.join(FOLDER, name)
            return self.file(path if os.path.exists(path) else os.path.join(FOLDER, "movie.mkv"), entry)
        self.live(key)

    def file(self, path, entry):
        size = os.path.getsize(path)
        asked = self.headers.get("Range")
        start = int((asked or "bytes=0-")[6:].split("-")[0])
        if start >= size:
            return self.refuse(416, entry)
        entry["status"] = 206 if asked else 200
        self.send_response(entry["status"])
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(size - start))
        if asked:
            self.send_header("Content-Range", f"bytes {start}-{size - 1}/{size}")
        self.send_header("Connection", "close")
        self.end_headers()
        with open(path, "rb") as clip:
            clip.seek(start)
            while data := clip.read(65536):
                self.connection.sendall(data)

    def playlist(self, name, seconds):
        # Six parts that move on with the clock, until the clip ends.
        first = min(int((time.time() - started) / seconds), SECONDS // seconds - 6)
        lines = ["#EXTM3U", "#EXT-X-VERSION:3", f"#EXT-X-TARGETDURATION:{seconds}", f"#EXT-X-MEDIA-SEQUENCE:{first}"]
        for i in range(first, first + 6):
            lines += [f"#EXTINF:{seconds}.0,", f"{name}{i}.ts"]
        body = ("\n".join(lines) + "\n").encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)

    def live(self, key):
        silent, no_video, close = take(key, "silent"), take(key, "novideo"), take(key, "close")
        blind, fast = take(key, "blind"), take(key, "fast")
        clip = key if os.path.exists(os.path.join(FOLDER, key + ".ts")) else "aac"
        self.send_response(200)
        self.send_header("Content-Type", "video/mp2t")
        self.send_header("Connection", "close")
        self.end_headers()
        self.connection.settimeout(60)
        begin, sent = time.time(), 0
        path = os.path.join(FOLDER, clip + ".ts")
        rate = os.path.getsize(path) / SECONDS
        with open(path, "rb") as source:
            while not gone(self.connection):
                passed = time.time() - begin
                if close is not None and passed >= close:
                    return
                if silent is not None and passed >= silent:
                    time.sleep(0.01)
                    continue
                # Two seconds at once, then as fast as it plays, as many servers do.
                if not fast and sent > (passed + 2) * rate:
                    time.sleep(0.01)
                    continue
                data = source.read(PACKET * 40)
                if not data:
                    return
                sent += len(data)
                if no_video is not None and passed >= no_video:
                    data = without_video(data)
                if blind is not None and passed >= blind:
                    data = blinded(data)
                self.connection.sendall(data)


class StreamServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True
    request_queue_size = 50

    def handle_error(self, request, client_address):
        pass


class Gate:
    def __init__(self):
        self.up()

    def up(self):
        self.server = StreamServer(("0.0.0.0", 8090), Streams)
        threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True).start()

    def down(self, seconds):
        self.server.shutdown()
        self.server.server_close()
        threading.Timer(seconds, self.up).start()


class Orders(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        global started
        url = urlsplit(self.path)
        query = {k: v[0] for k, v in parse_qs(url.query).items()}
        answer = "ok"
        if url.path == "/set":
            key = query.pop("key")
            with lock:
                behavior[key] = {k: float(v) for k, v in query.items()}
        elif url.path == "/down":
            gate.down(float(query["seconds"]))
        elif url.path == "/clear":
            with lock:
                behavior.clear()
                streams.clear()
            started = time.time()
        elif url.path == "/log":
            with lock:
                answer = json.dumps(streams)
        body = answer.encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


make_clips()
gate = Gate()
print("ready", flush=True)
ThreadingHTTPServer(("0.0.0.0", 8091), Orders).serve_forever()
