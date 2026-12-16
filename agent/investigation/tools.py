from uuid import uuid4

import httpx


class ReadTools:
    """Read-only JSON-RPC client. The task's delegation is never written to a graph checkpoint."""

    def __init__(self, delegation):
        self.headers = {"Authorization": "Bearer " + delegation}

    def request(self, method, params):
        message = {
            "jsonrpc": "2.0",
            "id": str(uuid4()),
            "method": method,
            "params": params,
        }
        with httpx.Client(timeout=8, trust_env=False) as c:
            r = c.post(
                "http://127.0.0.1:18740/internal/mcp",
                headers=self.headers,
                json=message,
            )
            r.raise_for_status()
        result = r.json()
        if "error" in result:
            raise ValueError("工具不可用")
        return result["result"]

    def available(self):
        return [t["name"] for t in self.request("tools/list", {})["tools"]]

    def call(self, name):
        return self.request("tools/call", {"name": name, "arguments": {}})[
            "structuredContent"
        ]
