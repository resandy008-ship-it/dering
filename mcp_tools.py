"""The two tools Dering offers AI apps, shared by the relay connector (server.py) and mcp_stdio.py."""

TOOLS = [
    {"name": "call_owner",
     "description": "Phone the owner's mobile (Dering app) when you need a decision only they can make, or something "
                    "urgent they must hear. They answer by voice and talk it through with a voice assistant that has your "
                    "message. Returns at once with a call id: then use get_call_result to hear their answer.",
     "inputSchema": {"type": "object", "required": ["message"], "properties": {
         "message": {"type": "string", "description": "What happened and the one decision you need, short, in the owner's "
                                                       "language. It is spoken aloud: no links, IDs or markdown."}}}},
    {"name": "get_call_result",
     "description": "Wait (up to 45 s) for a call from call_owner to finish and return the owner's instructions and the "
                    "conversation. Call it again while the call is still going.",
     "inputSchema": {"type": "object", "required": ["call_id"], "properties": {"call_id": {"type": "string"}}}},
]
