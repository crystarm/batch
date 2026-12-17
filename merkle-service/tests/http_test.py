import csv
import os
import subprocess
import sys
from http.client import HTTPConnection


BINARY = "application/octet-stream"


def check_requests(port, vectors):
    client = HTTPConnection("127.0.0.1", port, timeout=10)

    def request(body, status, content_type=BINARY, method="POST", path="/root"):
        client.request(method, path, body, {"Content-Type": content_type})
        response = client.getresponse()
        data = response.read()
        if response.status != status:
            raise AssertionError(f"{method} {path}, {len(body)} bytes: expected {status}, got {response.status}")
        if status == 200 and (response.getheader("Content-Type") != BINARY or len(data) != 32):
            raise AssertionError("Expected a 32-byte application/octet-stream response")
        return data

    try:
        for size in (0, 1, 23, 25, 47):
            request(bytes(size), 400)
        request(bytes(24), 415, content_type="text/plain")
        request(b"", 405, method="GET")
        request(bytes(24), 404, path="/other")

        # An oversized Content-Length must be rejected before the body is sent.
        client.request("POST", "/root", headers={"Content-Type": BINARY, "Content-Length": "24000024"})
        with client.getresponse() as response:
            if response.status != 413:
                raise AssertionError(f"Expected 413 for oversized body, got {response.status}")

        body = b""
        for row in vectors:
            body += bytes.fromhex(row["transfer_hex"])
            if request(body, 200).hex() != row["prefix_root_sha256"]:
                raise AssertionError(f"Wrong root for {len(body) // 24} transfers")
    finally:
        client.close()


def main(executable, vector_file):
    with open(vector_file, encoding="utf-8", newline="") as source:
        vectors = list(csv.DictReader(source, delimiter="\t"))
    if len(vectors) != 5:
        raise AssertionError("Expected five Merkle test vectors")

    env = dict(os.environ, MERKLE_HOST="127.0.0.1", MERKLE_PORT="0")
    with subprocess.Popen([executable], env=env, stdout=subprocess.PIPE, text=True) as server:
        try:
            address = server.stdout.readline().strip()
            if not address.startswith("Listening on 127.0.0.1:"):
                raise AssertionError(f"Server did not start: {address}")
            check_requests(int(address.rsplit(":", 1)[1]), vectors)
        finally:
            server.terminate()


if __name__ == "__main__":
    main(*sys.argv[1:])
