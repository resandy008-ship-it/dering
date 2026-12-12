"""A small WebSocket client (RFC 6455) on the standard library, plus the server half the tests need."""
import base64, hashlib, os, socket, ssl, struct, urllib.parse

GUID = b"258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def connect(url, timeout=60):
    """ws:// or wss:// URL -> connected socket after the handshake."""
    u = urllib.parse.urlsplit(url)
    secure = u.scheme in ("wss", "https")
    sock = socket.create_connection((u.hostname, u.port or (443 if secure else 80)), timeout=timeout)
    if secure:
        sock = ssl.create_default_context().wrap_socket(sock, server_hostname=u.hostname)
    key = base64.b64encode(os.urandom(16)).decode()
    path = (u.path or "/") + (f"?{u.query}" if u.query else "")
    sock.sendall(f"GET {path} HTTP/1.1\r\nHost: {u.netloc}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                 f"Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\nUser-Agent: Dering\r\n\r\n".encode())
    head = _until(sock, b"\r\n\r\n")
    status = head.split(b"\r\n", 1)[0].decode("latin-1")
    want = base64.b64encode(hashlib.sha1(key.encode() + GUID).digest())
    if " 101 " not in status + " " or want not in head:
        sock.close()
        raise ConnectionError(f"websocket refused: {status}")
    return sock


def accept(sock):
    """Server side (tests): answer the handshake, return the request path."""
    head = _until(sock, b"\r\n\r\n").decode("latin-1")
    key = next(l.split(":", 1)[1].strip() for l in head.split("\r\n") if l.lower().startswith("sec-websocket-key:"))
    accept_key = base64.b64encode(hashlib.sha1(key.encode() + GUID).digest()).decode()
    sock.sendall(f"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                 f"Sec-WebSocket-Accept: {accept_key}\r\n\r\n".encode())
    return head.split(" ", 2)[1]


def send(sock, text, mask=True):
    """Clients must mask their frames; servers must not."""
    data = text.encode()
    n = len(data)
    head = bytes([0x81]) + (bytes([(0x80 if mask else 0) | n]) if n < 126 else
                            bytes([(0x80 if mask else 0) | 126]) + struct.pack(">H", n) if n < 65536 else
                            bytes([(0x80 if mask else 0) | 127]) + struct.pack(">Q", n))
    if mask:
        m = os.urandom(4)
        data = m + (int.from_bytes(data, "big") ^ int.from_bytes((m * (n // 4 + 1))[:n], "big")).to_bytes(n, "big")
    sock.sendall(head + data)


def recv(sock, mask_replies=True):
    """Next text message, or None when the connection closes. Answers pings; joins fragments."""
    parts = []
    while True:
        b0, b1 = _exact(sock, 2)
        op, n = b0 & 0x0F, b1 & 0x7F
        if n == 126:
            n = struct.unpack(">H", _exact(sock, 2))[0]
        elif n == 127:
            n = struct.unpack(">Q", _exact(sock, 8))[0]
        m = _exact(sock, 4) if b1 & 0x80 else None
        data = _exact(sock, n)
        if m:
            data = bytes(b ^ m[i % 4] for i, b in enumerate(data))
        if op == 8:
            return None
        if op == 9:  # ping -> pong
            sock.sendall(_pong(data, mask_replies))
            continue
        if op == 10:
            continue
        parts.append(data)
        if b0 & 0x80:
            return b"".join(parts).decode("utf-8", "replace")


def _pong(data, mask):
    if not mask:
        return bytes([0x8A, len(data)]) + data
    m = os.urandom(4)
    return bytes([0x8A, 0x80 | len(data)]) + m + bytes(b ^ m[i % 4] for i, b in enumerate(data))


def _exact(sock, n):
    buf = b""
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise ConnectionError("closed")
        buf += chunk
    return buf


def _until(sock, end):
    buf = b""
    while end not in buf:
        chunk = sock.recv(1)  # byte by byte: nothing after the headers may be swallowed
        if not chunk:
            raise ConnectionError("closed during handshake")
        buf += chunk
        if len(buf) > 16384:
            raise ConnectionError("handshake too long")
    return buf
