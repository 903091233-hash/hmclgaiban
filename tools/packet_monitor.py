#!/usr/bin/env python3
"""
HMCL Packet Monitor v3 — Real-time X-Ray (矿透) + Entity Dashboard.
Parses chunk/block packets for ore locations, shows 2D minimap.
"""
import json, socket, threading, tkinter as tk, re, math, time
from tkinter import ttk
from collections import defaultdict
from datetime import datetime
from game_analyzer import GameEventAnalyzer

ENTITY_TYPES = {
    "zombie": "🧟 Zombie", "skeleton": "💀 Skeleton", "spider": "🕷 Spider",
    "creeper": "💣 Creeper", "enderman": "🔮 Enderman", "witch": "🧙 Witch",
    "pig": "🐷 Pig", "cow": "🐮 Cow", "sheep": "🐑 Sheep", "chicken": "🐔 Chicken",
    "horse": "🐴 Horse", "wolf": "🐺 Wolf", "cat": "🐱 Cat",
    "villager": "👤 Villager", "iron_golem": "🤖 Iron Golem",
    "bat": "🦇 Bat", "squid": "🦑 Squid", "rabbit": "🐰 Rabbit",
    "player": "👤 Player", "item": "📦 Item", "xp_orb": "✨ XP Orb",
    "arrow": "🏹 Arrow", "boat": "⛵ Boat", "minecart": "🚂 Minecart",
}

ORE_COLORS = {
    "diamond_ore": "#00ffff", "deepslate_diamond_ore": "#00ffff",
    "emerald_ore": "#00ff00", "deepslate_emerald_ore": "#00ff00",
    "gold_ore": "#ffff00", "deepslate_gold_ore": "#ffff00",
    "nether_gold_ore": "#ffaa00",
    "iron_ore": "#ffcc88", "deepslate_iron_ore": "#ffcc88",
    "copper_ore": "#ff8844", "deepslate_copper_ore": "#ff8844",
    "lapis_ore": "#4444ff", "deepslate_lapis_ore": "#4444ff",
    "redstone_ore": "#ff0000", "deepslate_redstone_ore": "#ff0000",
    "coal_ore": "#444444", "deepslate_coal_ore": "#444444",
    "nether_quartz_ore": "#eeeeff",
    "ancient_debris": "#994400",
}

ORE_LABELS = {
    "diamond_ore": "💎 Diamond", "deepslate_diamond_ore": "💎 Deep Diamond",
    "emerald_ore": "💚 Emerald", "deepslate_emerald_ore": "💚 Deep Emerald",
    "gold_ore": "🟡 Gold", "deepslate_gold_ore": "🟡 Deep Gold",
    "nether_gold_ore": "🟠 N.Gold",
    "iron_ore": "⚙ Iron", "deepslate_iron_ore": "⚙ Deep Iron",
    "copper_ore": "🟤 Copper", "deepslate_copper_ore": "🟤 Deep Copper",
    "lapis_ore": "🔵 Lapis", "deepslate_lapis_ore": "🔵 Deep Lapis",
    "redstone_ore": "🔴 Redstone", "deepslate_redstone_ore": "🔴 Deep Red",
    "coal_ore": "⚫ Coal", "deepslate_coal_ore": "⚫ Deep Coal",
    "nether_quartz_ore": "⬜ Quartz",
    "ancient_debris": "🟫 Debris",
}

def friendly_entity(raw):
    raw = str(raw).lower()
    for key, name in ENTITY_TYPES.items():
        if key in raw: return name
    m = re.search(r'minecraft:(\w+)', raw)
    if m:
        t = m.group(1)
        return ENTITY_TYPES.get(t, f"? {t.replace('_',' ').title()}")
    return str(raw)[:40]

class OreTracker:
    def __init__(self, cell_size=16):
        self.cell_size = cell_size
        self.cells = defaultdict(list)
        self.total = 0
        self.by_type = defaultdict(int)
        self.player_x = 0
        self.player_y = 64
        self.player_z = 0
        self.player_yaw = 0
        self.player_pitch = 0

    def add(self, x, y, z, ore, tier="high"):
        cx, cz = x // self.cell_size, z // self.cell_size
        self.cells[(cx, cz)].append((x, y, z, ore, tier))
        self.total += 1
        self.by_type[ore] += 1

    def set_player(self, x, y, z, yaw, pitch):
        self.player_x, self.player_y, self.player_z = x, y, z
        self.player_yaw, self.player_pitch = yaw, pitch

    def get_all_sorted(self):
        px, py, pz = self.player_x, self.player_y, self.player_z
        result = []
        for entries in self.cells.values():
            for entry in entries:
                dx, dy, dz = entry[0] - px, entry[1] - py, entry[2] - pz
                dist = math.sqrt(dx*dx + dy*dy + dz*dz)
                result.append((dist, dx, dz, entry))
        result.sort(key=lambda r: r[0])
        return result

    def get_nearby(self, radius=48):
        cx = int(self.player_x) // self.cell_size
        cz = int(self.player_z) // self.cell_size
        cr = radius // self.cell_size + 1
        px, py, pz = self.player_x, self.player_y, self.player_z
        result = []
        for dcx in range(-cr, cr + 1):
            for dcz in range(-cr, cr + 1):
                for entry in self.cells.get((cx + dcx, cz + dcz), []):
                    dx, dy, dz = entry[0] - px, entry[1] - py, entry[2] - pz
                    dist = math.sqrt(dx*dx + dy*dy + dz*dz)
                    if dist <= radius:
                        result.append((dist, dx, dz, entry))
        result.sort(key=lambda r: r[0])
        return result

class PacketClient:
    def __init__(self, host="127.0.0.1", port=25580):
        self.host, self.port = host, port
        self.sock = None
        self.running = False
        self.callback = None
        self.entities = {}
        self.known_types = {}
        self.packet_count = 0
        self.last_time = None
        self.connected = False
        self.disconnected_reason = ""
        self.analyzer = GameEventAnalyzer()
        self.recent_events = []
        self.ores = OreTracker()

    def connect(self, callback=None):
        self.callback = callback
        try:
            self.sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
            self.sock.settimeout(5)
            self.sock.connect((self.host, self.port))
            self.sock.settimeout(1.0)
            self.running = True
            self.connected = True
            self.disconnected_reason = ""
            threading.Thread(target=self._read, daemon=True).start()
            return True
        except Exception as e:
            self.connected = False
            self.disconnected_reason = f"Connect failed: {e}"
            return False

    def disconnect(self):
        self.running = False; self.connected = False
        try:
            if self.sock: self.sock.close()
        except: pass

    def _read(self):
        buf = b""
        while self.running:
            try:
                d = self.sock.recv(8192)
                if not d:
                    self.disconnected_reason = "Server closed connection"
                    break
                buf += d
                while b"\n" in buf:
                    line, buf = buf.split(b"\n", 1)
                    self._proc(line.decode("utf-8", errors="replace"))
            except socket.timeout:
                continue
            except (ConnectionResetError, ConnectionAbortedError, BrokenPipeError) as e:
                self.disconnected_reason = f"Connection lost: {e}"
                break
            except OSError as e:
                self.disconnected_reason = f"Socket error: {e}"
                break
            except Exception as e:
                self.disconnected_reason = f"Read error: {e}"
                break
        self.connected = False

    def _proc(self, line):
        line = line.strip()
        if not line.startswith("{"): return
        try: data = json.loads(line)
        except: return
        self.packet_count += 1
        self.last_time = datetime.now()
        ptype = data.get("type", "")

        if ptype == "Ore":
            try:
                self.ores.add(int(data["x"]), int(data["y"]), int(data["z"]),
                    data.get("ore", "?"), data.get("tier", "high"))
            except: pass
            return

        if ptype == "EntityPos":
            try:
                eid = int(data.get("id", 0))
                x, y, z = float(data.get("x", 0)), float(data.get("y", 64)), float(data.get("z", 0))
                yaw, pitch = float(data.get("yaw", 0)), float(data.get("pitch", 0))
                self.entities[eid] = self.entities.get(eid, {})
                self.entities[eid].update({"x": x, "y": y, "z": z, "yaw": yaw, "pitch": pitch})
                self.ores.set_player(x, y, z, yaw, pitch)
            except: pass
            return

        if ptype == "PlayerPos":
            try:
                self.ores.set_player(float(data.get("x", 0)), float(data.get("y", 64)),
                    float(data.get("z", 0)), float(data.get("yaw", 0)), float(data.get("pitch", 0)))
            except: pass
            return

        for event in self.analyzer.analyze(data):
            self.recent_events.append(str(event))
            if len(self.recent_events) > 100:
                self.recent_events = self.recent_events[-50:]

        for key in ("entityType", "type"):
            if key in data:
                eid = None
                for k2 in ("entityId", "id"):
                    if k2 in data:
                        try: eid = int(data[k2])
                        except: pass
                if eid is not None:
                    self.known_types[eid] = friendly_entity(data[key])

        eid = None
        for k in ("entityId", "id"):
            if k in data:
                try: eid = int(data[k])
                except: pass
        if eid is None: return

        if eid not in self.entities:
            self.entities[eid] = {}
        e = self.entities[eid]
        vals = str(data.get("values", ""))
        m = re.search(r'position=\(([\d.-]+),\s*([\d.-]+),\s*([\d.-]+)', vals)
        if m:
            e["x"], e["y"], e["z"] = float(m.group(1)), float(m.group(2)), float(m.group(3))
        if "xa" in data:
            e["dx"], e["dy"], e["dz"] = data.get("xa", 0), data.get("ya", 0), data.get("za", 0)
        if "onGround" in data: e["ground"] = data["onGround"]
        if "movement" in data: e["vel"] = str(data["movement"])[:60]
        if self.callback: self.callback()

class App:
    def __init__(self, root):
        self.root = root
        self.root.title("HMCL Packet Monitor v3 — X-Ray")
        self.root.geometry("1100x750")
        self.root.configure(bg="#1a1a2e")
        self.client = PacketClient()
        self.connected = False
        self._reconnect_delay = 1
        self._reconnect_after = 0
        self._view_radius = 48
        self._show_low_value = tk.BooleanVar(value=True)
        self._build()
        self.root.after(1000, self._auto_connect)
        self.root.after(500, self._refresh)

    def _build(self):
        top = tk.Frame(self.root, bg="#16213e", height=40)
        top.pack(fill=tk.X); top.pack_propagate(False)
        self.status_lbl = tk.Label(top, text="🟡 Auto-connecting...", fg="#ffd93d",
                                   bg="#16213e", font=("Consolas", 12, "bold"))
        self.status_lbl.pack(side=tk.LEFT, padx=10)
        self.reason_lbl = tk.Label(top, text="", fg="#ff6b6b",
                                   bg="#16213e", font=("Consolas", 9))
        self.reason_lbl.pack(side=tk.LEFT, padx=5)
        tk.Label(top, text="Range:", fg="#aaa", bg="#16213e",
                 font=("Consolas", 9)).pack(side=tk.RIGHT, padx=(10, 2))
        self.radius_var = tk.IntVar(value=48)
        tk.Scale(top, from_=16, to=128, orient=tk.HORIZONTAL,
                 variable=self.radius_var, bg="#16213e", fg="#e94560",
                 highlightthickness=0, length=100,
                 command=lambda v: setattr(self, '_view_radius', int(v))).pack(side=tk.RIGHT, padx=2)
        tk.Checkbutton(top, text="Low", variable=self._show_low_value,
                       bg="#16213e", fg="#aaa", selectcolor="#16213e",
                       font=("Consolas", 8)).pack(side=tk.RIGHT, padx=5)
        tk.Button(top, text="Reconnect", bg="#0f3460", fg="white",
                  font=("Consolas", 9), command=self._reconnect).pack(side=tk.RIGHT, padx=10)

        main = tk.Frame(self.root, bg="#1a1a2e")
        main.pack(fill=tk.BOTH, expand=True, padx=5, pady=5)

        map_frame = tk.LabelFrame(main, text="X-Ray Minimap (Top-Down)", fg="#e94560",
                                  bg="#16213e", font=("Consolas", 10, "bold"))
        map_frame.pack(side=tk.LEFT, fill=tk.BOTH, expand=True, padx=2)
        self.canvas = tk.Canvas(map_frame, bg="#0a0a1e", width=500, height=500, highlightthickness=0)
        self.canvas.pack(fill=tk.BOTH, expand=True, padx=3, pady=3)

        right = tk.Frame(main, bg="#16213e", width=420)
        right.pack(side=tk.RIGHT, fill=tk.BOTH)
        right.pack_propagate(False)

        ore_frame = tk.LabelFrame(right, text="Nearby Ores", fg="#e94560",
                                  bg="#16213e", font=("Consolas", 10, "bold"))
        ore_frame.pack(fill=tk.BOTH, expand=True, padx=3, pady=2)
        ore_cols = ("Dist", "Ore", "X", "Y", "Z")
        self.ore_tree = ttk.Treeview(ore_frame, columns=ore_cols, show="headings", height=12)
        for c, w in zip(ore_cols, [50, 130, 45, 45, 45]):
            self.ore_tree.heading(c, text=c); self.ore_tree.column(c, width=w, anchor=tk.CENTER)
        self.ore_tree.pack(fill=tk.BOTH, expand=True, padx=3, pady=2)
        self.ore_count_lbl = tk.Label(ore_frame, text="Ores: 0", fg="#00ff88",
                                      bg="#16213e", font=("Consolas", 9))
        self.ore_count_lbl.pack(anchor=tk.W, padx=5)

        ent_frame = tk.LabelFrame(right, text="Entities", fg="#e94560",
                                  bg="#16213e", font=("Consolas", 10, "bold"))
        ent_frame.pack(fill=tk.BOTH, expand=True, padx=3, pady=2)
        cols = ("ID", "Type", "Position", "State")
        self.tree = ttk.Treeview(ent_frame, columns=cols, show="headings", height=10)
        for c, w in zip(cols, [40, 140, 140, 60]):
            self.tree.heading(c, text=c); self.tree.column(c, width=w)
        self.tree.pack(fill=tk.BOTH, expand=True, padx=3, pady=2)

        self.stats = self._panel(right, "Stats", 3)
        self.events_panel = self._panel(right, "Game Events", 5)

        # ── Command bar (bottom) ──
        cmd_frame = tk.Frame(self.root, bg="#0f3460", height=32)
        cmd_frame.pack(fill=tk.X, side=tk.BOTTOM)
        cmd_frame.pack_propagate(False)
        tk.Label(cmd_frame, text=">", fg="#e94560", bg="#0f3460",
                 font=("Consolas", 12, "bold")).pack(side=tk.LEFT, padx=(8, 2))
        self.cmd_entry = tk.Entry(cmd_frame, bg="#16213e", fg="#00ff88",
                                  font=("Consolas", 11), insertbackground="#00ff88",
                                  relief=tk.FLAT, highlightthickness=0)
        self.cmd_entry.pack(side=tk.LEFT, fill=tk.X, expand=True, padx=(0, 5), pady=2)
        self.cmd_entry.bind("<Return>", self._send_command)
        tk.Button(cmd_frame, text="Send", bg="#e94560", fg="white",
                  font=("Consolas", 9, "bold"), command=self._send_command,
                  relief=tk.FLAT, padx=10).pack(side=tk.RIGHT, padx=(0, 8))

    def _send_command(self, event=None):
        cmd = self.cmd_entry.get().strip()
        if not cmd:
            return
        self.cmd_entry.delete(0, tk.END)
        if self.client.connected:
            try:
                # Send JSON command via the same TCP connection
                payload = '{"type":"Command","command":"' + cmd.replace('\\', '\\\\').replace('"', '\\"') + '"}\n'
                self.client.sock.sendall(payload.encode("utf-8"))
            except Exception as e:
                self.reason_lbl.config(text=f"(Send failed: {e})")

    def _panel(self, parent, title, h):
        f = tk.LabelFrame(parent, text=title, fg="#e94560", bg="#16213e",
                          font=("Consolas", 10, "bold"))
        f.pack(fill=tk.X, padx=3, pady=2)
        t = tk.Text(f, height=h, bg="#0f3460", fg="#00ff88",
                    font=("Consolas", 9), state=tk.DISABLED)
        t.pack(fill=tk.X, padx=3, pady=2)
        return t

    def _auto_connect(self):
        now = datetime.now().timestamp()
        if not self.connected and now >= self._reconnect_after:
            if self.client.connect(callback=None):
                self.connected = True
                self._reconnect_delay = 1
                self.status_lbl.config(text="🟢 Connected", fg="#00ff88")
                self.reason_lbl.config(text="")
            else:
                reason = self.client.disconnected_reason or "Connection refused"
                self.status_lbl.config(text="🟡 Retrying...", fg="#ffd93d")
                self.reason_lbl.config(text=f"({reason})")
                self._reconnect_after = now + self._reconnect_delay
                self._reconnect_delay = min(self._reconnect_delay * 2, 30)
        self.root.after(1000, self._auto_connect)

    def _reconnect(self):
        self.client.disconnect()
        self.connected = False
        self._reconnect_delay = 1
        self._reconnect_after = 0
        self.client.entities.clear()
        self.client.known_types.clear()
        self.client.ores = OreTracker()
        for i in self.tree.get_children(): self.tree.delete(i)
        for i in self.ore_tree.get_children(): self.ore_tree.delete(i)

    def _refresh(self):
        c = self.client
        if self.connected and not c.connected:
            self.connected = False
            self.status_lbl.config(text="🔴 Disconnected", fg="#ff6b6b")
            self.reason_lbl.config(text=f"({c.disconnected_reason})" if c.disconnected_reason else "")
        cur = set(self.tree.get_children())
        for eid in sorted(c.entities.keys()):
            sid = str(eid)
            e = c.entities[eid]
            et = c.known_types.get(eid, "❓ Unknown")
            x = e.get("x", e.get("dx", "-"))
            y = e.get("y", e.get("dy", "-"))
            z = e.get("z", e.get("dz", "-"))
            pos = f"{x:.1f}/{y:.1f}/{z:.1f}" if isinstance(x, float) else str(x)
            g = "🟢" if e.get("ground") else "🔵"
            if e.get("vel") and "0.0" not in e.get("vel", ""): g += " M"
            vals = (sid, et[:30], pos, g)
            if sid in cur:
                self.tree.item(sid, values=vals); cur.discard(sid)
            else:
                self.tree.insert("", tk.END, iid=sid, values=vals)
        for old in cur: self.tree.delete(old)
        self._update_ore_list()
        self._draw_minimap()
        self._set(self.stats,
            f"Host: {c.host}:{c.port}  Packets: {c.packet_count:,}  "
            f"Entities: {len(c.entities)}  "
            f"Ores(total): {c.ores.total}")
        events_text = "\n".join(c.recent_events[-10:]) if c.recent_events else "  No events yet..."
        self._set(self.events_panel, events_text)
        self.root.after(500, self._refresh)

    def _update_ore_list(self):
        nearby = self.client.ores.get_all_sorted()
        show_low = self._show_low_value.get()
        items = self.ore_tree.get_children()
        existing = {}
        for i in items:
            try:
                vals = self.ore_tree.item(i, "values")
                if len(vals) >= 5:
                    existing[vals[1] + str(vals[2]) + str(vals[3]) + str(vals[4])] = i
            except: pass
        keep = set()
        display_count = 0
        max_display = 200
        for dist, dx, dz, (x, y, z, ore, tier) in nearby:
            if not show_low and tier == "low": continue
            if display_count >= max_display: break
            label = ORE_LABELS.get(ore, ore)
            vals = (f"{dist:.0f}m", label[:15], str(x), str(y), str(z))
            key = label + str(x) + str(y) + str(z)
            keep.add(key)
            if key in existing:
                self.ore_tree.item(existing[key], values=vals)
            else:
                iid = self.ore_tree.insert("", tk.END, values=vals)
                color = ORE_COLORS.get(ore, "#ffffff")
                self.ore_tree.tag_configure(f"c{ore}", foreground=color)
                self.ore_tree.item(iid, tags=(f"c{ore}",))
            display_count += 1
        for key, iid in existing.items():
            if key not in keep: self.ore_tree.delete(iid)
        all_items = self.ore_tree.get_children()
        if len(all_items) > max_display:
            for iid in all_items[max_display:]: self.ore_tree.delete(iid)
        total_vis = sum(1 for d, dx, dz, e in nearby if show_low or e[4] != "low")
        self.ore_count_lbl.config(text=f"Ores shown: {min(total_vis, max_display)}  |  Total: {self.client.ores.total}")

    def _draw_minimap(self):
        c = self.canvas
        c.delete("all")
        ores = self.client.ores
        w, h = c.winfo_width(), c.winfo_height()
        if w < 10 or h < 10: return
        radius = self._view_radius
        cx, cz = ores.player_x, ores.player_z
        yaw_rad = math.radians(ores.player_yaw)
        show_low = self._show_low_value.get()
        scale = min(w, h) / (radius * 2)
        mid_x, mid_y = w / 2, h / 2
        def world_to_canvas(wx, wz):
            dx, dz = wx - cx, wz - cz
            rx = dx * math.cos(yaw_rad) - dz * math.sin(yaw_rad)
            rz = dx * math.sin(yaw_rad) + dz * math.cos(yaw_rad)
            return mid_x + rx * scale, mid_y - rz * scale
        c.create_rectangle(0, 0, w, h, fill="#0a0a1e", outline="")
        grid = 16
        for gx in range(-radius, radius + 1, grid):
            for gz in range(-radius, radius + 1, grid):
                px, py = world_to_canvas(cx + gx, cz + gz)
                if 0 <= px <= w and 0 <= py <= h:
                    c.create_line(px - 2, py, px + 2, py, fill="#1a1a3a")
                    c.create_line(px, py - 2, px, py + 2, fill="#1a1a3a")
        nearby = ores.get_nearby(radius)
        ore_dots = {}
        for dist, dx, dz, (x, y, z, ore, tier) in nearby:
            if not show_low and tier == "low": continue
            px, py = world_to_canvas(x, z)
            if 0 <= px <= w and 0 <= py <= h:
                key = (int(px), int(py))
                if key not in ore_dots: ore_dots[key] = []
                ore_dots[key].append((ore, dist, y))
        for (px, py), entries in ore_dots.items():
            best = entries[0]
            for e in entries:
                if ORE_COLORS.get(e[0], "#fff") > ORE_COLORS.get(best[0], "#000"):
                    best = e
            color = ORE_COLORS.get(best[0], "#ffffff")
            sz = 3 if best[1] < 16 else 2
            c.create_oval(px - sz, py - sz, px + sz, py + sz, fill=color, outline="")
        c.create_oval(mid_x - 5, mid_y - 5, mid_x + 5, mid_y + 5, fill="#fff", outline="#e94560", width=2)
        ax = mid_x + 14 * math.sin(-yaw_rad)
        ay = mid_y - 14 * math.cos(-yaw_rad)
        c.create_line(mid_x, mid_y, ax, ay, fill="#e94560", width=3, arrow=tk.LAST)
        ly = 8
        for ore in ["diamond_ore", "emerald_ore", "gold_ore", "iron_ore", "ancient_debris", "lapis_ore", "redstone_ore"]:
            lbl = ORE_LABELS.get(ore, ore)[:2]
            clr = ORE_COLORS.get(ore, "#fff")
            c.create_oval(8, ly, 16, ly + 8, fill=clr, outline="")
            c.create_text(22, ly + 4, text=lbl, fill="#aaa", font=("Consolas", 8), anchor=tk.W)
            ly += 14
        c.create_text(w - 8, 8, text=f"Y:{ores.player_y:.0f} P:{ores.player_pitch:.0f}°", fill="#888", font=("Consolas", 8), anchor=tk.NE)
        c.create_text(w - 8, 20, text=f"Range:{radius}", fill="#666", font=("Consolas", 8), anchor=tk.NE)

    def _set(self, w, txt):
        w.config(state=tk.NORMAL); w.delete(1.0, tk.END); w.insert(tk.END, txt); w.config(state=tk.DISABLED)

if __name__ == "__main__":
    App(tk.Tk()).root.mainloop()
