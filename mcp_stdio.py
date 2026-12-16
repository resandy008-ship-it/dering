"""Dering as a local (stdio) MCP server, for AI apps that start their servers themselves (Claude Desktop, Cursor, ...).
It answers the handshake itself and forwards each tool call to your connector address, DERING_MCP_URL, the
https://<relay>/mcp/<room>/<secret> link on the /pair page. Standard library only."""
import json
import os
import sys
import urllib.request

from mcp_tools import TOOLS

URL = os.environ.get("DERING_MCP_URL", "").strip()


def answer(req):
    method, rid, params = req.get("method"), req.get("id"), req.get("params") or {}
    if method == "initialize":
        return {"jsonrpc": "2.0", "id": rid, "result": {
            "protocolVersion": params.get("protocolVersion") or "2025-06-18", "capabilities": {"tools": {}},
            "serverInfo": {"name": "dering", "version": "1.10"},
            "instructions": "Dering phones the owner for decisions only they can make. Use it sparingly."}}
    if method == "ping":
        return {"jsonrpc": "2.0", "id": rid, "result": {}}
    if method == "tools/list":
        return {"jsonrpc": "2.0", "id": rid, "result": {"tools": TOOLS}}
    if method == "tools/call":
        if not URL:
            text = "DERING_MCP_URL is not set: copy the connector address from Dering's /pair page into it."
            return {"jsonrpc": "2.0", "id": rid, "result": {"content": [{"type": "text", "text": text}], "isError": True}}
        try:  # get_call_result waits up to 45 s on the laptop
            post = urllib.request.Request(URL, json.dumps(req).encode(), {"Content-Type": "application/json",
                                          "User-Agent": "dering-mcp-stdio/1.10"})  # Cloudflare refuses Python-urllib (1010)
            with urllib.request.urlopen(post, timeout=70) as r:
                return json.loads(r.read())
        except Exception as e:
            text = f"Could not reach Dering through the connector address: {e}"
            return {"jsonrpc": "2.0", "id": rid, "result": {"content": [{"type": "text", "text": text}], "isError": True}}
    return {"jsonrpc": "2.0", "id": rid, "error": {"code": -32601, "message": f"unknown method {method}"}}


def main():
    for line in sys.stdin:
        try:
            req = json.loads(line)
        except ValueError:
            continue
        if not isinstance(req, dict) or req.get("id") is None:  # notifications need no answer
            continue
        sys.stdout.write(json.dumps(answer(req)) + "\n")
        sys.stdout.flush()


if __name__ == "__main__":
    main()
