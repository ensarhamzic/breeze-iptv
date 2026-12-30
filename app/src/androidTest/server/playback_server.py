"""The other side of PlaybackDeviceCheck: an IPTV server that misbehaves on request.

    python app/src/androidTest/server/playback_server.py <folder for clips>

Makes the clips with ffmpeg if they are missing. short, cut and notable are movies of 20 seconds, and slowindex.mp4 has its index at the end. Streams are on port 8090. Port 8091 takes orders:
/set?key=K&refuse=2&silent=6&novideo=6&blind=6&close=6   how streams of channel K behave, each one once
/set?key=K&fast=1                                sends as fast as it can be taken
/set?key=K&slow=25                               an mp4 sends its index, at the end of the file, over so many seconds
/set?key=K&busy=10                               an archive of K refuses for so long, from the next request on
/set?key=K&behind=600                            the archive of K has nothing after so many seconds ago, until the next order
/drop?key=K                                      cuts every open stream of K
/down?seconds=20                                 nothing listens on 8090 for a while
/log                                             every stream: key, opened, closed, headers
/clear                                           forgets the orders and the log

Ports 8092 and 8093 are whole Xtream servers (demo, secret) with archives, both with clocks in Bogota. 8092 sends any
part of an archive and knows only /timeshift/. 8093 always sends all of it and knows only timeshift.php. Channel 1 has
an archive of 3 days, 2 of one day, 3 of 4 days that the guide says nothing about, 4 refuses it, and 5 has none.
/get.php is the same as a list of links, with several kinds of archives. No archive has
anything after now. The picture shows the minute of the hour it is from.
"""
import base64, json, os, re, select, socket, subprocess, sys, threading, time
from datetime import datetime, timedelta, timezone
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
    "slowindex.mp4": H264 + ["-c:a", "aac", "-ac", "2"],
}

RANGES, NO_RANGES = 8092, 8093
# It has no summer time, so this needs no time zone data.
SERVER_ZONE = timezone(timedelta(hours=-5), "America/Bogota")
HOUR = 3600
ARCHIVE_DAYS = {"1": 3, "2": "1", "3": 4, "4": 2, "5": 0}

CLUSTER, SEEK_TABLE = b"\x1f\x43\xb6\x75", b"\x1c\x53\xbb\x6b"

behavior, streams, lock = {}, [], threading.Lock()
busy_until, sockets = {}, []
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
    archive = os.path.join(FOLDER, "archive.ts")
    if not os.path.exists(archive):
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"testsrc2=size=320x180:rate=10:duration={HOUR}",
                        "-f", "lavfi", "-i", f"sine=frequency=330:sample_rate=48000:duration={HOUR}", "-c:v", "libx264",
                        "-preset", "ultrafast", "-b:v", "150k", "-maxrate", "150k", "-bufsize", "150k", "-g", "10",
                        "-pix_fmt", "yuv420p", "-c:a", "aac", "-ac", "2", "-b:a", "64k", "-muxrate", "400k", "-f", "mpegts",
                        archive], check=True)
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


def is_busy(key):
    """Whether the server still counts a connection that was closed."""
    seconds = take(key, "busy")
    with lock:
        if seconds:
            busy_until[key] = time.time() + seconds
        return time.time() < busy_until.get(key, 0)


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
            sockets.append((entry, self.connection))
        try:
            self.answer(path, name, key, entry)
        except OSError:
            pass
        finally:
            entry["closed"] = time.time()
            with lock:
                sockets[:] = [pair for pair in sockets if pair[0] is not entry]

    def refuse(self, code, entry):
        entry["status"] = code
        self.send_response(code)
        self.send_header("Content-Length", "0")
        self.send_header("Connection", "close")
        self.end_headers()

    def answer(self, path, name, key, entry):
        if self.server.server_port in (RANGES, NO_RANGES):
            return self.xtream(path, name, key, entry)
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
        if name.endswith(".mp4"):
            return self.file(os.path.join(FOLDER, name), entry, behavior.get(key, {}).get("slow"))
        if name.endswith(".mkv"):
            path = os.path.join(FOLDER, name)
            return self.file(path if os.path.exists(path) else os.path.join(FOLDER, "movie.mkv"), entry)
        self.live(key)

    def file(self, path, entry, index_seconds=None):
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
            piece, pause = 65536, 0
            if index_seconds and start >= clip.read().rindex(b"moov") - 4:
                piece, pause = (size - start) // 100 + 1, index_seconds / 100
            clip.seek(start)
            while data := clip.read(piece):
                self.connection.sendall(data)
                time.sleep(pause)

    def xtream(self, path, name, key, entry):
        query = {k: v[0] for k, v in parse_qs(urlsplit(self.path).query).items()}
        has_ranges = self.server.server_port == RANGES
        if path in ("/player_api.php", "/xmltv.php", "/get.php"):
            entry["key"] = "api"
            if (query.get("username"), query.get("password")) != ("demo", "secret"):
                return self.refuse(403, entry)
            return self.text(self.guide() if path == "/xmltv.php" else self.links() if path == "/get.php" else self.api(query))
        entry["asked"] = self.path
        if has_ranges and path.startswith("/timeshift/demo/secret/"):
            minutes, start = path.split("/")[4:6]
        elif not has_ranges and path == "/streaming/timeshift.php" and query["username"] == "demo" and query["password"] == "secret":
            minutes, start = query["duration"], query["start"]
            entry["key"] = key = query["stream"]
        elif "/demo/secret/" in path and "timeshift" not in path:
            if "utc" in query:
                if is_busy(key):
                    return self.refuse(403, entry)
                return self.archive(int(query["utc"]), HOUR, entry)
            return self.refuse(403, entry) if take(key, "refuse") else self.live(key)
        else:
            return self.refuse(404, entry)
        if key == "4" or take(key, "refuse") or is_busy(key):
            return self.refuse(403, entry)
        at = datetime.strptime(start, "%Y-%m-%d:%H-%M").replace(tzinfo=SERVER_ZONE).timestamp()
        self.archive(int(at), int(minutes) * 60, entry)

    def archive(self, start, seconds, entry):
        """What was sent from [start] on, which is the clip from that second of the hour."""
        with lock:
            last = behavior.get(entry["key"], {}).get("last", time.time())
        seconds = max(0, min(seconds, int(last) - start))
        entry["start"] = datetime.fromtimestamp(start, timezone.utc).strftime("%Y-%m-%d %H:%M:%S UTC")
        path = os.path.join(FOLDER, "archive.ts")
        packets = os.path.getsize(path) // PACKET
        first = packets * (start % HOUR) // HOUR
        count = min(packets - first, packets * seconds // HOUR)
        has_ranges = self.server.server_port == RANGES
        asked = self.headers.get("Range") if has_ranges else None
        skip = int((asked or "bytes=0-")[6:].split("-")[0])
        size = count * PACKET
        if skip >= size and has_ranges:
            return self.refuse(416, entry)
        entry["status"] = 206 if asked else 200
        self.send_response(entry["status"])
        self.send_header("Content-Type", "video/mp2t")
        if has_ranges:
            self.send_header("Content-Length", str(size - skip))
        if asked:
            self.send_header("Content-Range", f"bytes {skip}-{size - 1}/{size}")
        self.send_header("Connection", "close")
        self.end_headers()
        with open(path, "rb") as clip:
            clip.seek(first * PACKET + skip)
            left = size - skip
            while left > 0 and (data := clip.read(min(65536, left))):
                self.connection.sendall(data)
                left -= len(data)

    def text(self, body):
        data = body.encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(data)

    def hours(self, days):
        """The programs of a channel, an hour each: the number of days before today and the time in UTC."""
        now = int(time.time()) // HOUR * HOUR
        return [(at, at + HOUR, datetime.fromtimestamp(at, timezone.utc).strftime("Show of %d %b %H:00 UTC"))
                for at in range(now - days * 24 * HOUR, now + 24 * HOUR, HOUR)]

    def api(self, query):
        action = query.get("action")
        if action is None:
            now = datetime.now(SERVER_ZONE)
            return json.dumps({
                "user_info": {"auth": 1, "status": "Active", "max_connections": "1", "allowed_output_formats": ["ts"]},
                "server_info": {"timezone": SERVER_ZONE.tzname(None), "timestamp_now": int(now.timestamp()),
                                "time_now": now.strftime("%Y-%m-%d %H:%M:%S")}})
        if action == "get_live_categories":
            return json.dumps([{"category_id": "1", "category_name": "Archive"}])
        if action == "get_live_streams":
            return json.dumps([
                {"stream_id": int(key), "name": f"Channel {key}", "category_id": "1",
                 "epg_channel_id": None if key == "3" else f"channel{key}",
                 "tv_archive": 1 if days else 0, "tv_archive_duration": days} for key, days in ARCHIVE_DAYS.items()])
        if action in ("get_simple_data_table", "get_short_epg"):
            found = self.hours(5) if action == "get_simple_data_table" else [p for p in self.hours(0)][:4]
            return json.dumps({"epg_listings": [
                {"title": base64.b64encode(title.encode()).decode(), "start_timestamp": str(at), "stop_timestamp": str(end)}
                for at, end, title in found]})
        return "[]"

    def guide(self):
        clock = lambda at: datetime.fromtimestamp(at, timezone.utc).strftime("%Y%m%d%H%M%S +0000")
        return "<?xml version=\"1.0\"?><tv>" + "".join(
            f'<programme start="{clock(at)}" stop="{clock(end)}" channel="channel{key}"><title>{title}</title></programme>'
            for key in ("1", "2", "4", "5") for at, end, title in self.hours(5)) + "</tv>"

    def links(self):
        host = self.headers.get("Host")
        append = 'catchup="append" catchup-days="2" catchup-source="?utc={utc}&lutc={lutc}"'
        kinds = [("Append", append), ("Shift", 'catchup="shift" catchup-days="1"'), ("Codes", 'catchup="xc" catchup-days="3"'),
                 ("None", ""), ("Unknown", 'catchup="strange" catchup-days="3"')]
        return f'#EXTM3U url-tvg="http://{host}/xmltv.php?username=demo&password=secret"\n' + "".join(
            f'#EXTINF:-1 tvg-id="channel{1 if i == 3 else i}" group-title="Links" {how},{name}\nhttp://{host}/demo/secret/{i}.ts\n'
            for i, (name, how) in enumerate(kinds, 1))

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
                if "behind" in query:
                    behavior[key]["last"] = time.time() - behavior[key].pop("behind")
        elif url.path == "/drop":
            with lock:
                for entry, connection in sockets:
                    if entry["key"] == query["key"]:
                        connection.shutdown(socket.SHUT_RDWR)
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
for port in (RANGES, NO_RANGES):
    threading.Thread(target=StreamServer(("0.0.0.0", port), Streams).serve_forever, daemon=True).start()
print("ready", flush=True)
ThreadingHTTPServer(("0.0.0.0", 8091), Orders).serve_forever()
