"""Serve one user-selected MP3 over adb reverse. No directory listing."""
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from sys import argv

track = Path(argv[1])
if not track.is_file() or track.suffix.lower() != ".mp3":
    raise SystemExit("Pass the local MP3 path")

class Track(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path != "/track.mp3":
            return self.send_error(404)
        size = track.stat().st_size
        self.send_response(200)
        self.send_header("Content-Type", "audio/mpeg")
        self.send_header("Content-Length", str(size))
        self.end_headers()
        with track.open("rb") as stream:
            while block := stream.read(65536):
                self.wfile.write(block)
        print("Sent", size, flush=True)

with HTTPServer(("127.0.0.1", 18965), Track) as server:
    server.timeout = 180
    server.handle_request()
