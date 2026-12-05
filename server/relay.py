"""Self-hosted relay for opaque Medicine Care archives, behind an HTTPS proxy."""

import argparse
import contextlib
import hashlib
import json
import logging
import os
import re
import secrets
import sqlite3
import tempfile
import time
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

MAX_ARCHIVE = 260 * 1024 * 1024
TOKEN = re.compile(r"[A-Za-z0-9_-]{43}")
ID = r"([0-9a-f]{32})"
SHARE = re.compile(r"/v1/shares/" + ID)
REVISION = r"([1-9][0-9]{0,18})"
ROUTE = re.compile(r"/v1/shares/" + ID + r"/(invites|join|devices|latest|rotate|devices/" + ID +
                   r"|archives/" + REVISION + r")")
MAX_LONG = (1 << 63) - 1


class ApiError(Exception):
    def __init__(self, status, code):
        super().__init__(code)
        self.status = status
        self.code = code


def hash_token(token):
    return hashlib.sha256(token.encode("ascii")).hexdigest()


def mint_token():
    raw = secrets.token_urlsafe(32)
    return raw, hash_token(raw)


class Relay:
    def __init__(self, directory, publish_code):
        if not TOKEN.fullmatch(publish_code):
            raise ValueError("The publish code must be a 43-character URL-safe random token.")
        self.directory = Path(directory)
        self.directory.mkdir(mode=0o700, parents=True, exist_ok=True)
        self.database = self.directory / "relay.sqlite"
        self.publish_code = publish_code
        with self.transaction() as db:
            db.execute("PRAGMA journal_mode=WAL")
            db.executescript("""
                CREATE TABLE IF NOT EXISTS shares (
                    id TEXT PRIMARY KEY, owner TEXT NOT NULL, epoch INTEGER NOT NULL DEFAULT 1,
                    revision INTEGER NOT NULL DEFAULT 0, filename TEXT, size INTEGER, digest TEXT
                );
                CREATE TABLE IF NOT EXISTS closed_shares (
                    id TEXT PRIMARY KEY, owner TEXT NOT NULL, filename TEXT
                );
                CREATE TABLE IF NOT EXISTS invites (
                    token TEXT PRIMARY KEY, share_id TEXT NOT NULL REFERENCES shares(id),
                    epoch INTEGER NOT NULL, expires INTEGER NOT NULL
                );
                CREATE TABLE IF NOT EXISTS readers (
                    id TEXT PRIMARY KEY, share_id TEXT NOT NULL REFERENCES shares(id), epoch INTEGER NOT NULL,
                    token TEXT NOT NULL UNIQUE, label TEXT NOT NULL, paired_at INTEGER NOT NULL
                );
                CREATE INDEX IF NOT EXISTS shares_readers ON readers(share_id);
                CREATE INDEX IF NOT EXISTS shares_invites ON invites(share_id);
            """)
        # The service runs as a single process. Clean up staging files from a previous crash.
        with self.transaction(write=True) as db:
            saved = {row[0] for row in db.execute("SELECT filename FROM shares WHERE filename IS NOT NULL")}
            for path in self.directory.iterdir():
                if path.name.startswith("upload-") or (path.suffix == ".bin" and path.name not in saved):
                    path.unlink(missing_ok=True)

    @contextlib.contextmanager
    def transaction(self, write=False):
        connection = sqlite3.connect(self.database, timeout=15)
        connection.row_factory = sqlite3.Row
        try:
            connection.execute("PRAGMA foreign_keys=ON")
            if write:
                connection.execute("BEGIN IMMEDIATE")
            yield connection
            connection.commit()
        finally:
            connection.close()

    def create(self, code):
        if not TOKEN.fullmatch(code) or not secrets.compare_digest(code, self.publish_code):
            raise ApiError(401, "invalid_publish_code")
        raw, owner = mint_token()
        with self.transaction(write=True) as db:
            while True:
                share_id = secrets.token_hex(16)
                if db.execute("SELECT 1 FROM closed_shares WHERE id=?", (share_id,)).fetchone():
                    continue
                if db.execute("INSERT OR IGNORE INTO shares (id,owner) VALUES (?,?)", (share_id, owner)).rowcount:
                    break
        return {"shareId": share_id, "ownerToken": raw, "epoch": 1}

    def owned(self, db, share_id, token):
        if not TOKEN.fullmatch(token):
            raise ApiError(401, "unauthorized")
        row = db.execute("SELECT * FROM shares WHERE id=?", (share_id,)).fetchone()
        if not row or not secrets.compare_digest(row["owner"], hash_token(token)):
            raise ApiError(401, "unauthorized")
        return row

    def readable(self, db, share_id, token):
        if not TOKEN.fullmatch(token):
            raise ApiError(401, "unauthorized")
        row = db.execute("""
            SELECT shares.* FROM shares JOIN readers ON readers.share_id=shares.id
            WHERE shares.id=? AND readers.token=? AND readers.epoch=shares.epoch
        """, (share_id, hash_token(token))).fetchone()
        if not row:
            raise ApiError(401, "unauthorized")
        return row

    def invite(self, share_id, owner, epoch):
        with self.transaction(write=True) as db:
            row = self.owned(db, share_id, owner)
            if epoch != row["epoch"]:
                raise ApiError(409, "epoch_changed")
            now = int(time.time())
            expires = now + 600
            db.execute("DELETE FROM invites WHERE expires<=?", (now,))
            raw, hashed = mint_token()
            db.execute("INSERT INTO invites VALUES (?,?,?,?)", (hashed, share_id, epoch, expires))
        return {"invite": raw, "expiresAt": expires}

    def join(self, share_id, invite, label):
        if not isinstance(invite, str) or not TOKEN.fullmatch(invite):
            raise ApiError(403, "invalid_invite")
        if not isinstance(label, str) or not 1 <= len(label.strip()) <= 40 or not label.isprintable():
            raise ApiError(400, "invalid_device_name")
        with self.transaction(write=True) as db:
            row = db.execute("""
                SELECT invites.epoch FROM invites JOIN shares ON invites.share_id=shares.id
                WHERE invites.token=? AND shares.id=? AND invites.expires>? AND invites.epoch=shares.epoch
            """, (hash_token(invite), share_id, int(time.time()))).fetchone()
            if not row:
                raise ApiError(403, "invalid_invite")
            db.execute("DELETE FROM invites WHERE token=?", (hash_token(invite),))
            raw, reader = mint_token()
            db.execute("INSERT INTO readers VALUES (?,?,?,?,?,?)",
                       (secrets.token_hex(16), share_id, row["epoch"], reader, label.strip(), int(time.time())))
        return {"readerToken": raw, "epoch": row["epoch"]}

    def devices(self, share_id, owner):
        with self.transaction() as db:
            self.owned(db, share_id, owner)
            rows = db.execute("""
                SELECT id,label,paired_at AS pairedAt FROM readers WHERE share_id=? ORDER BY paired_at
            """, (share_id,))
            return {"devices": [dict(row) for row in rows]}

    def revoke(self, share_id, owner, device_id):
        with self.transaction(write=True) as db:
            self.owned(db, share_id, owner)
            db.execute("DELETE FROM readers WHERE share_id=? AND id=?", (share_id, device_id))

    def close_share(self, share_id, owner):
        if not TOKEN.fullmatch(owner):
            raise ApiError(401, "unauthorized")
        # Keep the credential hash to authorize retries after a lost response.
        with self.transaction(write=True) as db:
            row = db.execute("SELECT * FROM closed_shares WHERE id=?", (share_id,)).fetchone()
            if row is None:
                row = self.owned(db, share_id, owner)
                db.execute("INSERT INTO closed_shares VALUES (?,?,?)", (share_id, row["owner"], row["filename"]))
                db.execute("DELETE FROM readers WHERE share_id=?", (share_id,))
                db.execute("DELETE FROM invites WHERE share_id=?", (share_id,))
                db.execute("DELETE FROM shares WHERE id=?", (share_id,))
            elif not secrets.compare_digest(row["owner"], hash_token(owner)):
                raise ApiError(401, "unauthorized")
            filename = row["filename"]
        if filename:
            (self.directory / filename).unlink(missing_ok=True)
            with self.transaction(write=True) as db:
                db.execute("UPDATE closed_shares SET filename=NULL WHERE id=?", (share_id,))

    def rotate(self, share_id, owner, epoch):
        old = None
        with self.transaction(write=True) as db:
            row = self.owned(db, share_id, owner)
            if type(epoch) is not int or not row["epoch"] <= epoch <= row["epoch"] + 1 or epoch > MAX_LONG:
                raise ApiError(409, "epoch_changed")
            if epoch > row["epoch"]:
                old = row["filename"]
                db.execute("DELETE FROM readers WHERE share_id=?", (share_id,))
                db.execute("DELETE FROM invites WHERE share_id=?", (share_id,))
                db.execute("UPDATE shares SET epoch=?,filename=NULL,size=NULL,digest=NULL WHERE id=?", (epoch, share_id))
        self.remove_file(old)
        return {"epoch": epoch}

    def remove_file(self, name):
        if name:
            try:
                (self.directory / name).unlink(missing_ok=True)
            except OSError:
                logging.warning("An unreferenced archive will be cleaned up on restart.")

    def check_upload(self, db, share_id, owner, epoch, revision):
        row = self.owned(db, share_id, owner)
        if epoch != row["epoch"]:
            raise ApiError(409, "epoch_changed")
        if revision <= row["revision"] or revision > MAX_LONG:
            raise ApiError(409, "old_revision")
        return row

    def upload(self, share_id, owner, epoch, revision, size, digest, stream):
        with self.transaction() as db:
            self.check_upload(db, share_id, owner, epoch, revision)
        if not 8 <= size <= MAX_ARCHIVE:
            raise ApiError(413, "archive_size")
        if not re.fullmatch("[0-9a-f]{64}", digest):
            raise ApiError(400, "invalid_digest")
        old = None
        candidate = None
        with tempfile.NamedTemporaryFile(dir=self.directory, prefix="upload-", delete=False) as output:
            staged = Path(output.name)
            checksum = hashlib.sha256()
            try:
                left = size
                prefix = stream.read(6)
                if prefix != b"MCARE\x02":
                    raise ApiError(422, "invalid_archive")
                output.write(prefix)
                checksum.update(prefix)
                left -= len(prefix)
                while left:
                    chunk = stream.read(min(65536, left))
                    if not chunk:
                        raise ApiError(422, "incomplete_archive")
                    output.write(chunk)
                    checksum.update(chunk)
                    left -= len(chunk)
                if not secrets.compare_digest(checksum.hexdigest(), digest):
                    raise ApiError(422, "invalid_digest")
                output.flush()
                os.fsync(output.fileno())
                output.close()
                with self.transaction(write=True) as db:
                    row = self.check_upload(db, share_id, owner, epoch, revision)
                    old = row["filename"]
                    candidate = self.directory / (secrets.token_hex(32) + ".bin")
                    os.replace(staged, candidate)
                    directory_fd = os.open(self.directory, os.O_RDONLY)
                    try:
                        os.fsync(directory_fd)
                    finally:
                        os.close(directory_fd)
                    db.execute("UPDATE shares SET revision=?,filename=?,size=?,digest=? WHERE id=?",
                               (revision, candidate.name, size, digest, share_id))
                candidate = None
            finally:
                self.remove_file(staged.name)
                if candidate:
                    self.remove_file(candidate.name)
        self.remove_file(old)
        return {"epoch": epoch, "revision": revision, "sizeBytes": size, "sha256": digest}

    def latest(self, share_id, reader):
        with self.transaction() as db:
            row = self.readable(db, share_id, reader)
            return {"archive": {"epoch": row["epoch"], "revision": row["revision"], "sizeBytes": row["size"],
                                "sha256": row["digest"]} if row["filename"] else None}

    def download(self, share_id, reader, revision):
        # Open the file under the same lock used for version switches. An open file
        # remains readable if a newer upload removes its directory entry.
        with self.transaction(write=True) as db:
            row = self.readable(db, share_id, reader)
            if not row["filename"] or row["revision"] != revision:
                raise ApiError(404, "version_unavailable")
            return (self.directory / row["filename"]).open("rb"), row["size"]


class Handler(BaseHTTPRequestHandler):
    def setup(self):
        self.request.settimeout(30)
        super().setup()

    def log_message(self, *_):
        # Request paths, headers and credentials are deliberately absent from logs.
        pass

    def document(self):
        size = self.length()
        if not 1 <= size <= 8192:
            raise ApiError(413, "request_size")
        try:
            value = json.loads(self.rfile.read(size))
        except (ValueError, RecursionError):
            raise ApiError(400, "invalid_json") from None
        if not isinstance(value, dict):
            raise ApiError(400, "invalid_json")
        return value

    def length(self):
        values = self.headers.get_all("Content-Length", [])
        if self.headers.get("Transfer-Encoding") or len(values) != 1 or not re.fullmatch("[0-9]{1,10}", values[0]):
            raise ApiError(411, "content_length_required")
        return int(values[0])

    def bearer(self):
        auth = self.headers.get("Authorization", "")
        return auth.removeprefix("Bearer ") if auth.startswith("Bearer ") else ""

    def json_response(self, payload, status=200):
        encoded = json.dumps(payload, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(encoded)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(encoded)

    def dispatch(self):
        if not self.path.startswith("/") or self.path.startswith("//"):
            raise ApiError(404, "not_found")
        route = urlsplit(self.path)
        if route.query or route.fragment:
            raise ApiError(404, "not_found")
        if route.path == "/health" and self.command == "GET":
            return {"service": "medicine-care-relay", "version": 1}
        relay = self.server.relay
        token = self.bearer()
        if route.path == "/v1/shares" and self.command == "POST":
            return relay.create(token)
        share_resource = SHARE.fullmatch(route.path)
        if share_resource and self.command == "DELETE":
            relay.close_share(share_resource[1], token)
            return {}
        match = ROUTE.fullmatch(route.path)
        if not match:
            raise ApiError(404, "not_found")
        share, action, device, revision = match.groups()
        if self.command == "POST":
            data = self.document()
            if action == "invites":
                return relay.invite(share, token, data.get("epoch"))
            if action == "join":
                return relay.join(share, data.get("invite"), data.get("deviceName"))
            if action == "rotate":
                return relay.rotate(share, token, data.get("epoch"))
        if self.command == "DELETE" and device:
            relay.revoke(share, token, device)
            return {}
        if self.command == "PUT" and revision:
            epoch = self.headers.get("X-Care-Epoch", "")
            if not re.fullmatch(REVISION, epoch):
                raise ApiError(400, "invalid_epoch")
            return relay.upload(share, token, int(epoch), int(revision), self.length(),
                                self.headers.get("X-Content-SHA256", ""), self.rfile)
        if self.command == "GET":
            if action == "devices":
                return relay.devices(share, token)
            if action == "latest":
                return relay.latest(share, token)
            if revision:
                download, size = relay.download(share, token, int(revision))
                with download:
                    self.send_response(200)
                    self.send_header("Content-Type", "application/octet-stream")
                    self.send_header("Content-Length", str(size))
                    self.send_header("Cache-Control", "no-store")
                    self.end_headers()
                    while (chunk := download.read(65536)):
                        self.wfile.write(chunk)
                return None
        raise ApiError(405, "method_not_allowed")

    def handle_api(self):
        try:
            payload = self.dispatch()
            if payload is not None:
                self.json_response(payload)
        except ApiError as issue:
            self.json_response({"error": issue.code}, issue.status)
        except (ConnectionError, TimeoutError):
            self.close_connection = True
        except (OSError, sqlite3.Error):
            logging.error("Relay storage or I/O operation failed.")
            self.json_response({"error": "unavailable"}, HTTPStatus.SERVICE_UNAVAILABLE)

    do_GET = do_POST = do_PUT = do_DELETE = handle_api


def serve(relay, address):
    server = ThreadingHTTPServer(address, Handler)
    server.relay = relay
    return server


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", default=8080, type=int)
    parser.add_argument("--data", default="./data")
    parser.add_argument("--publish-code-file", default=os.environ.get("MEDICINE_PUBLISH_CODE_FILE"))
    options = parser.parse_args()
    code = (Path(options.publish_code_file).read_text().strip() if options.publish_code_file
            else os.environ.get("MEDICINE_PUBLISH_CODE", ""))
    with serve(Relay(options.data, code), (options.bind, options.port)) as server:
        server.serve_forever()


if __name__ == "__main__":
    main()
