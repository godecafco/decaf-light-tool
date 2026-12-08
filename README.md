# Decaf for the Light Phone III

Read and reply to your iMessage conversations on a Light Phone III, through your own Mac
running [Decaf](https://godecaf.co). The tool needs that Mac; it does nothing by itself.

## What leaves the phone

- Your reply, and which conversation it is for. It goes to your own Mac, encrypted so that
  only your Mac can read it.
- Requests for your conversation list, messages, searches and the last day's sign-in
  codes, to your own Mac, encrypted the same way.
- When pairing, one request to Decaf's license server for a pass to use the relay. It
  contains a random-looking room name and nothing else.

There are no analytics, no tracking and no account. Nothing is saved on the phone except
the pairing with your Mac. The tool sends no notifications and does nothing while closed.

The phone reaches your Mac through a relay run by Human3, Decaf's maker, on Cloudflare.
The relay passes encrypted bytes, has no key and stores nothing.

## Code

Decaf's code is in [`tool/`](tool/), with a description of the connection in
[`tool/README.md`](tool/README.md). The rest of this repository is the
[Light SDK](https://github.com/lightphone/light-sdk), which the tool is built against
(see [LIGHT_SDK.md](LIGHT_SDK.md)). MIT licensed.
