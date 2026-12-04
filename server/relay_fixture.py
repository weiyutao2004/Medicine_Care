"""Ephemeral TLS fixture for the Android integration test."""
import secrets
import ssl
import sys
from pathlib import Path

from relay import Relay, serve

folder = Path(sys.argv[1])
code = secrets.token_urlsafe(32)
(folder / "code").write_text(code)
with serve(Relay(folder / "data", code), ("127.0.0.1", 0)) as server:
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.load_cert_chain(folder / "cert.pem", folder / "key.pem")
    server.socket = tls.wrap_socket(server.socket, server_side=True)
    (folder / "port").write_text(str(server.server_address[1]))
    server.serve_forever()
