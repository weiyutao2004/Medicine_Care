import concurrent.futures
import hashlib
import http.client
import json
import secrets
import socket
import tempfile
import threading
import time
import unittest
from pathlib import Path

from relay import Relay, serve


class RelayTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.code = secrets.token_urlsafe(32)
        self.relay = Relay(self.temp.name, self.code)
        self.server = serve(self.relay, ("127.0.0.1", 0))
        self.worker = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.worker.start()
        self.port = self.server.server_address[1]
        reply, owner = self.request("POST", "/v1/shares", token=self.code)
        self.assertEqual(200, reply)
        self.owner = owner["ownerToken"]
        self.share = "/v1/shares/" + owner["shareId"]

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.worker.join()
        self.temp.cleanup()

    def request(self, verb, route, token=None, payload=None, raw=None, headers=None):
        client = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            headers = dict(headers or {})
            if token:
                headers["Authorization"] = "Bearer " + token
            if payload is not None:
                headers["Content-Type"] = "application/json"
                raw = json.dumps(payload).encode()
            client.request(verb, route, body=raw, headers=headers)
            response = client.getresponse()
            data = response.read()
            if response.getheader("Content-Type") == "application/json":
                data = json.loads(data)
            return response.status, data
        finally:
            client.close()

    def invitation(self, epoch=1):
        status, response = self.request("POST", self.share + "/invites", self.owner, {"epoch": epoch})
        self.assertEqual(200, status)
        return response["invite"]

    def join(self, invite, label="接收手机"):
        return self.request("POST", self.share + "/join", payload={"invite": invite, "deviceName": label})

    def reader(self, epoch=1):
        status, result = self.join(self.invitation(epoch))
        self.assertEqual(200, status)
        self.assertEqual(epoch, result["epoch"])
        return result["readerToken"]

    def upload(self, revision, content, epoch=1, digest=None):
        return self.request("PUT", self.share + f"/archives/{revision}", self.owner,
                            raw=content, headers={"X-Care-Epoch": str(epoch),
                                                  "X-Content-SHA256": digest or hashlib.sha256(content).hexdigest()})

    def test_invitation_is_single_use_and_expiry_and_scope_are_enforced(self):
        self.assertEqual(401, self.request("POST", "/v1/shares", secrets.token_urlsafe(32))[0])
        single = self.invitation()
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(self.join, [single, single]))
        self.assertEqual([200, 403], sorted(result[0] for result in results))
        device = next(result[1] for result in results if result[0] == 200)
        _, outsider = self.request("POST", "/v1/shares", self.code)
        other = "/v1/shares/" + outsider["shareId"]
        self.assertEqual(401, self.request("GET", other + "/latest", device["readerToken"])[0])
        self.assertEqual(401, self.request("GET", self.share + "/devices", device["readerToken"])[0])
        expiring = self.invitation()
        with self.relay.transaction(write=True) as db:
            db.execute("UPDATE invites SET expires=?", (int(time.time()) - 1,))
        self.assertEqual(403, self.join(expiring)[0])

    def test_atomic_archive_preserves_last_version_after_failure_and_reordering(self):
        reader = self.reader()
        self.assertEqual((200, {"archive": None}), self.request("GET", self.share + "/latest", reader))
        first = b"MCARE\x02:first-encrypted-test-file"
        second = b"MCARE\x02:second-encrypted-test-file"
        expected = b"MCARE\x02:newest-encrypted-test-file"
        self.assertEqual(200, self.upload(1, first)[0])
        self.assertEqual(422, self.upload(2, second, digest="f" * 64)[0])
        # Disconnect during a real HTTP upload with fewer bytes than advertised.
        with socket.create_connection(("127.0.0.1", self.port), timeout=5) as interrupted:
            headers = (
                f"PUT {self.share}/archives/2 HTTP/1.0\r\nAuthorization: Bearer {self.owner}\r\n"
                f"Content-Length: 3000\r\nX-Care-Epoch: 1\r\nX-Content-SHA256: {'a'*64}\r\n\r\n"
            )
            interrupted.sendall(headers.encode() + second)
            interrupted.shutdown(socket.SHUT_WR)
            self.assertIn(b"422", interrupted.recv(1024).split(b"\r\n")[0])
        self.assertEqual((200, first), self.request("GET", self.share + "/archives/1", reader))
        self.assertEqual(200, self.upload(3, expected)[0])
        self.assertEqual(409, self.upload(2, second)[0])
        self.assertEqual(404, self.request("GET", self.share + "/archives/1", reader)[0])
        self.assertEqual((200, expected), self.request("GET", self.share + "/archives/3", reader))
        _, latest = self.request("GET", self.share + "/latest", reader)
        self.assertEqual({"epoch": 1, "revision": 3, "sizeBytes": len(expected),
                          "sha256": hashlib.sha256(expected).hexdigest()}, latest["archive"])
        self.assertEqual(1, len(list(Path(self.temp.name).glob("*.bin"))))

    def test_revocation_and_retryable_key_rotation(self):
        victim = self.reader()
        other = self.reader()
        _, devices = self.request("GET", self.share + "/devices", self.owner)
        self.assertEqual(2, len(devices["devices"]))
        with self.relay.transaction() as db:
            from relay import hash_token
            victim_id = db.execute("SELECT id FROM readers WHERE token=?", (hash_token(victim),)).fetchone()["id"]
        self.assertEqual(200, self.request("DELETE", self.share + "/devices/" + victim_id, self.owner)[0])
        self.assertEqual(401, self.request("GET", self.share + "/latest", victim)[0])
        self.assertEqual(200, self.request("GET", self.share + "/latest", other)[0])
        unused = self.invitation()
        data = b"MCARE\x02:rotation-test"
        self.assertEqual(200, self.upload(1, data)[0])
        for _ in range(2):
            self.assertEqual((200, {"epoch": 2}), self.request("POST", self.share + "/rotate", self.owner, {"epoch": 2}))
        self.assertEqual(403, self.join(unused)[0])
        self.assertEqual(401, self.request("GET", self.share + "/latest", other)[0])
        self.assertEqual(409, self.upload(2, data)[0])
        new_reader = self.reader(epoch=2)
        self.assertEqual((200, {"archive": None}), self.request("GET", self.share + "/latest", new_reader))
        self.assertEqual(200, self.upload(2, data, epoch=2)[0])
        self.assertEqual((200, data), self.request("GET", self.share + "/archives/2", new_reader))

    def test_owner_can_end_share_and_retry_without_leaving_downloads(self):
        old_reader = self.reader()
        unused_invite = self.invitation()
        body = b"MCARE\x02:archive-to-delete"
        self.assertEqual(200, self.upload(1, body)[0])
        self.assertEqual(401, self.request("DELETE", self.share, old_reader)[0])
        self.assertEqual(200, self.request("GET", self.share + "/latest", old_reader)[0])
        for _ in range(2):
            self.assertEqual((200, {}), self.request("DELETE", self.share, self.owner))
        self.assertEqual(401, self.request("DELETE", self.share, secrets.token_urlsafe(32))[0])
        self.assertEqual(401, self.request("GET", self.share + "/latest", old_reader)[0])
        self.assertEqual(401, self.request("GET", self.share + "/archives/1", old_reader)[0])
        self.assertEqual(401, self.upload(2, body)[0])
        self.assertEqual(403, self.join(unused_invite)[0])
        self.assertEqual([], list(Path(self.temp.name).glob("*.bin")))
