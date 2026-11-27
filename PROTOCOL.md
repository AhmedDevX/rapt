# Rabt protocol v1

The phone is always the client; the laptop never connects to the phone. Everything is HTTP+JSON
on port 45455. Discovery: UDP broadcast "RABT?" to port 45454, reply `{"app":"rabt","name","port"}`.

Auth: `Authorization: Bearer <token>` (or `?t=<token>` for media/downloads). Token comes from
`POST /api/pair {code,name}`; the code is shown on the laptop, valid 5 minutes, single use, 5 tries.

| Endpoint | Purpose |
|---|---|
| GET /api/ping | no auth, identifies a Rabt host |
| GET/POST /api/clip | `?since=seq&wait=25` long poll; POST `{text}` sets the laptop clipboard |
| GET/POST /api/sync | notes+tasks; `?since=rev&wait=25`; POST `{items:[{id,kind,title,body,done,deleted,updated}]}`; last write wins by `updated` |
| GET /api/fs/roots, /api/fs/list?path= | shared folders only (virtual path `Root/sub/dir`) |
| GET /api/fs/get?path= | download, HTTP Range supported (used for streaming and seeking) |
| POST /api/fs/put?path=dir&name=file | raw body upload, never overwrites |
| GET /api/media?q= | video/audio files in shared folders |
| POST /api/rc | `{action: move/click/double_click/scroll/text/vol_up/vol_down/mute/play_pause/next/prev/left/right/f5/esc/enter...}` |

## Adding internet mode later (not in v1)
The Android app only knows `Cfg.baseUrl` + token. Internet mode = put the same API behind a relay or tunnel
(for example a free Cloudflare Tunnel or Tailscale address) and store that URL instead of `http://LAN-IP:45455`.
Required before that: TLS with certificate pinning (v1 is plain HTTP on the home network), rate limiting on
`/api/pair`, and an always-on laptop. No API changes are needed.

## v2 additions
- `GET /api/fs/roots` also returns `"full": bool`. When true, roots are the drives and any path is allowed.
- UDP 45456 remote control: `token|m|dx|dy` (move), `token|s|dy` (scroll). Bad token is dropped silently.
