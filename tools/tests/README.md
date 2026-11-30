# Offline protocol checks

Run `tools/tests/test-protocol.ps1` from PowerShell. The script discovers the
existing local JDK and writes compiled classes only under ignored `build/`.

`TuyaClientTest` uses temporary loopback sockets, a synthetic device identifier
and a synthetic AES key. It never discovers or connects to a charger.
Incoming frame builders use Java's JCE directly, independently of the production
crypto helpers. Cases cover valid 3.3/3.4/3.5 replies, CRC/HMAC/GCM corruption,
invalid lengths/prefixes/footers, negative acknowledgements, incomplete frames,
idle timeouts, coalesced packets and the 3.4/3.5 write prohibition.

Frame envelope semantics were cross-checked against the primary implementation
[TinyTuya message helper](https://github.com/jasonacox/tinytuya/blob/master/tinytuya/core/message_helper.py).
Passing these fixtures does not establish interoperability with a live 3.4/3.5
device or validate any physical charger control.
