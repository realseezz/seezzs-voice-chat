# seezz's Voice Chat

Client-side serverless P2P proximity voice chat mod for **Minecraft Java Edition 26.4.1 (Fabric, Java 25)**.  
Works on Realms and vanilla servers without installing any server-side mod or external voice program.

## Features

- **Serverless P2P Networking:** Built-in STUN discovery, UDP hole punching, fixed port (`24455`) + UUID-derived room code, and automatic full-mesh peer gossip.
- **Named & Password-Protected Rooms:** Create rooms with a custom name and optional password (verified via SHA-256 hash).
- **Same-LAN Room List:** Automatically discovers open rooms on the same local network.
- **Low-Latency 3D Audio:** Dedicated capture/playback threads, 20 ms / 24 kHz IMA-ADPCM packets (pure Java, no native dependencies), high-pass filter, noise gate, limiter, 24-block proximity falloff, and yaw-based stereo panning.
- **Name Tag Speaking Indicator:** Small square next to connected players' physical name tags (green when speaking, gray when silent).
- **Sound Physics Remastered Compatibility (Optional):** Adds raycast block occlusion muffling and light cave reverb when Sound Physics Remastered is installed.
- **In-Game Settings & Keybinds:** Device selection (left-click next / right-click previous), gain/volume/noise-gate sliders, live mic meter, tooltips, and in-menu keybind rebinding with yellow conflict highlighting.

## Default Keybinds

- `V` — Push to Talk
- `M` — Toggle Mute
- `N` — Toggle Deafen
- `B` — Open Voice Settings

## Notes

- Because networking is serverless P2P, connections between two players who are both behind strict symmetric NAT / CGNAT may not succeed directly without a relay.

## License

All Rights Reserved — see [LICENSE](LICENSE).
