# How the tool talks to your Mac

1. **Pairing.** The Mac shows a QR code holding a one-time code. The phone and the Mac
   each make a key pair, exchange public keys through the relay, and prove to each other
   that they both hold the one-time code. They derive a shared 32-byte key. The code is
   then spent.
2. **Each request** opens one WebSocket stream through the relay. Inside it the phone and
   the Mac run TLS 1.2 with the shared key (`TLS_ECDHE_PSK_WITH_CHACHA20_POLY1305_SHA256`),
   which gives forward secrecy. Inside that, the phone makes one HTTP request.
3. **The Mac lets a paired phone make these requests and nothing else:**

| Request | What it is |
|---|---|
| `GET /light/threads?view=important\|unread\|all` | the conversation list |
| `GET /light/thread?g=…` | one conversation's messages |
| `GET /light/find?q=…` | conversations, contacts and messages that match |
| `POST /light/send` | a reply into a conversation |
| `POST /light/new` | a new message to a person |
| `POST /light/done` | mark a conversation done |
| `GET /light/sent?nonce=…` | whether a send went through |

Build and test: `./gradlew :tool:check :tool:testDebugUnitTest :tool:assembleDebug`
