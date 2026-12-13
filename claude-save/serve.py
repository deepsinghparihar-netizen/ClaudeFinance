# Local test server: python3 serve.py  (handles the POST /share like a real host)
import http.server, socketserver
class H(http.server.SimpleHTTPRequestHandler):
    def do_POST(self):
        self.send_response(303); self.send_header('Location','/index.html'); self.end_headers()
socketserver.TCPServer(("",8080),H).serve_forever()
