"""Real loopback TLS through the same local relay; no live Tailscale or accounts."""
from contextlib import closing
import hashlib
import http.client
import ipaddress
import json
import socket
import ssl
import tempfile
import threading
import unittest
from pathlib import Path
from unittest.mock import patch

from lan import Direct, local_interfaces
from receiver import Inbox, Server
from test_receiver import Studio


class DirectTests(unittest.TestCase):
    def test_only_connected_private_adapters(self):
        adapters = [{"IPAddress": ip, "PrefixLength": prefix} for ip, prefix in (
            ("172.16.2.45", 24), ("127.0.0.1", 8), ("169.254.2.4", 16), ("192.168.4.8", 24),
            ("100.112.3.2", 24), ("192.168.1.10", 8), ("10.2.4.2", 32), ("203.0.113.2", 24))]
        with patch("lan.subprocess.run") as run:
            run.return_value.stdout = json.dumps(adapters).encode()
            self.assertEqual([str(x.ip) for x in local_interfaces()], ["172.16.2.45", "192.168.4.8"])
            run.return_value.stdout = b""
            self.assertEqual(local_interfaces(), [])
        with self.assertRaises(ValueError):
            Direct(ipaddress.ip_interface("192.168.4.8/24"), "203.0.113.9")
        with self.assertRaises(ValueError):
            Direct(ipaddress.ip_interface("203.0.113.9/24"), "100.64.0.2")

    def test_discovery_and_pinned_https(self):
        with tempfile.TemporaryDirectory() as temp:
            home = Path(temp)
            inbox = Inbox(home, Studio())
            server = Server(("127.0.0.1", 0), inbox)
            threading.Thread(target=server.serve_forever, daemon=True).start()
            relay = Direct.__new__(Direct)
            relay.start(ipaddress.ip_interface("127.0.0.1/24"), server.server_address, 0)
            try:
                self.assertFalse(relay.tcp.verify_request(None, ("127.0.1.2", 80)))
                self.assertFalse(relay.udp.verify_request(None, ("192.168.1.4", 5353)))
                with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as client:
                    client.settimeout(.5)
                    client.sendto(b"YJQ1 invalid", relay.udp.server_address)
                    with self.assertRaises(socket.timeout):
                        client.recv(100)
                    client.sendto(b"YJQ1 "+b"afd8"*8, relay.udp.server_address)
                    self.assertEqual(client.recv(100), b"YJA1 "+b"afd8"*8)

                ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
                ctx.check_hostname = False
                ctx.load_verify_locations(cafile=str(home / "receiver.pem"))
                phone = inbox.pair(inbox.rotate_ticket())["token"]
                data = b"synthetic data" * 32000
                job = hashlib.sha256(data).hexdigest()
                path = "/v1/jobs/"+job

                def request(address, token, method="GET", body=b"", offset=0):
                    with closing(http.client.HTTPSConnection(*address, context=ctx, timeout=5)) as c:
                        c.connect()
                        self.assertEqual(hashlib.sha256(c.sock.getpeercert(True)).hexdigest(), server.pin)
                        c.request(method, path, body, {"Authorization": "Bearer "+token,
                                  "X-Total": str(len(data)), "X-Offset": str(offset)})
                        response = c.getresponse()
                        return response.status, json.loads(response.read())

                self.assertEqual(request(relay.tcp.server_address, "x"*43)[0], 401)
                self.assertEqual(request(server.server_address, phone, "PUT", data[:100])[1]["offset"], 100)
                self.assertEqual(request(relay.tcp.server_address, phone)[1]["offset"], 100)
                state = request(relay.tcp.server_address, phone, "PUT", data[100:], 100)[1]
                self.assertEqual(state["state"], "queued")
                self.assertEqual(state["offset"], len(data))
                self.assertEqual((inbox.folder(job)/"upload.part").read_bytes(), data)
                self.assertEqual(inbox.adapter.calls, [])
            finally:
                relay.close()
                server.shutdown()
                server.server_close()
                inbox.db.close()
