/**
 * PC Remote zero-trust E2EE WebSocket relay (Cloudflare Worker + Durable Object).
 *
 * All PR2 packets and stream frames are already AES-256-GCM encrypted between phone and PC.
 * This relay only routes opaque binary frames by room ID (pcId) and 2-byte phone slot:
 *   Phone -> DO: [type(1B) | payload...]
 *   DO -> PC:    [slot(2B LE) | type(1B) | payload...]
 *   PC -> DO:    [slot(2B LE) | type(1B) | payload...]
 *   DO -> Phone: [type(1B) | payload...]
 *   DO -> PC on phone disconnect: [slot(2B LE) | 0x03]
 */

export class RelayRoom {
  constructor(state, env) {
    this.state = state;
    this.pc = null;
    this.phones = new Map(); // slot (u16) -> WebSocket
    this.nextSlot = 1;
  }

  allocSlot() {
    for (let i = 0; i < 65000; i++) {
      const s = this.nextSlot;
      this.nextSlot = (this.nextSlot % 65000) + 1;
      if (!this.phones.has(s)) return s;
    }
    return 0;
  }

  async fetch(request) {
    if ((request.headers.get("Upgrade") || "").toLowerCase() !== "websocket") {
      return new Response("Expected WebSocket", { status: 426 });
    }
    const url = new URL(request.url);
    const role = url.searchParams.get("role");
    if (role !== "pc" && role !== "phone") {
      return new Response("Invalid role", { status: 400 });
    }

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    server.accept();

    if (role === "pc") {
      if (this.pc) {
        try { this.pc.close(1000, "Replaced"); } catch {}
      }
      this.pc = server;
      server.addEventListener("message", (ev) => {
        if (!(ev.data instanceof ArrayBuffer) || ev.data.byteLength < 3) return;
        const buf = new Uint8Array(ev.data);
        const slot = buf[0] | (buf[1] << 8);
        const phone = this.phones.get(slot);
        if (phone) {
          try { phone.send(buf.subarray(2)); } catch {}
        }
      });
      server.addEventListener("close", () => {
        if (this.pc !== server) return;
        this.pc = null;
        for (const p of this.phones.values()) {
          try { p.close(1001, "PC offline"); } catch {}
        }
        this.phones.clear();
      });
      server.addEventListener("error", () => {
        if (this.pc === server) this.pc = null;
      });
    } else {
      if (!this.pc) {
        server.close(1001, "PC offline");
        return new Response(null, { status: 101, webSocket: client });
      }
      const slot = this.allocSlot();
      if (!slot) {
        server.close(1013, "Room full");
        return new Response(null, { status: 101, webSocket: client });
      }
      this.phones.set(slot, server);
      server.addEventListener("message", (ev) => {
        if (!this.pc || !(ev.data instanceof ArrayBuffer) || ev.data.byteLength < 1) return;
        const src = new Uint8Array(ev.data);
        const out = new Uint8Array(2 + src.byteLength);
        out[0] = slot & 0xff;
        out[1] = (slot >> 8) & 0xff;
        out.set(src, 2);
        try { this.pc.send(out); } catch {}
      });
      const cleanup = () => {
        if (!this.phones.delete(slot)) return;
        if (this.pc) {
          const bye = new Uint8Array([slot & 0xff, (slot >> 8) & 0xff, 0x03]);
          try { this.pc.send(bye); } catch {}
        }
      };
      server.addEventListener("close", cleanup);
      server.addEventListener("error", cleanup);
    }

    return new Response(null, { status: 101, webSocket: client });
  }
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const m = url.pathname.match(/^\/room\/([A-Za-z0-9_-]{8,64})$/);
    if (!m) {
      return new Response("PC Remote Relay", { status: 200 });
    }
    const id = env.RELAY_ROOM.idFromName(m[1]);
    return env.RELAY_ROOM.get(id).fetch(request);
  },
};
