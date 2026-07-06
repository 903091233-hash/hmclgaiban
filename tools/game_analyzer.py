#!/usr/bin/env python3
"""
GameEventAnalyzer — Rule-based game event detection from PacketInterceptor JSON stream.
"""
import json, re, time
from dataclasses import dataclass, field
from typing import Optional, List
from collections import defaultdict

@dataclass
class GameEvent:
    event_type: str
    description: str
    data: dict = field(default_factory=dict)
    timestamp: str = ""
    def __str__(self): return f"[{self.event_type}] {self.description}"

class GameEventRule:
    def __init__(self, event_type, description_template, packet_types=None, field_matchers=None, cooldown_seconds=0):
        self.event_type = event_type
        self.description_template = description_template
        self.packet_types = packet_types or []
        self.field_matchers = field_matchers or {}
        self.cooldown = cooldown_seconds
        self._last_fired = 0

    def match(self, packet, current_time):
        ptype = packet.get("type", "")
        if self.packet_types and not any(t in ptype for t in self.packet_types):
            return None
        data = {}
        for field, pattern in self.field_matchers.items():
            value = packet.get(field)
            if value is None:
                if "." in field:
                    parts = field.split(".")
                    val = packet
                    for p in parts:
                        if isinstance(val, dict): val = val.get(p)
                        else: val = None; break
                    value = str(val) if val else None
                else:
                    continue
            if value is None: return None
            if callable(pattern):
                if not pattern(value): return None
            else:
                m = re.search(pattern, str(value))
                if not m: return None
                data.update(m.groupdict())
        if self.cooldown > 0:
            if current_time - self._last_fired < self.cooldown: return None
            self._last_fired = current_time
        data.update(packet)
        desc = self.description_template.format(**data) if data else self.description_template
        return GameEvent(self.event_type, desc, data)

class GameEventAnalyzer:
    def __init__(self):
        self.rules = self._build_rules()
        self.events = []
        self.entity_types = {}
        self.player_pos = (0, 0, 0)
        self.player_id = None
        self.player_health = 20
        self.total_events = 0
        self._ctx_time = time.time

    def _build_rules(self):
        return [
            GameEventRule("PLAYER_LOGIN", "Player joined the world", packet_types=["AddEntity"], cooldown_seconds=10),
            GameEventRule("PLAYER_DEATH", "Player died!", packet_types=["ClientboundDamageEventPacket", "SetHealth"],
                          field_matchers={"Health": lambda v: float(str(v).split()[0]) <= 0 if v else False}),
            GameEventRule("ENTITY_SPAWN", "Entity spawned: type={entity_type}", packet_types=["AddEntity"],
                          field_matchers={"entityType": r"minecraft:(\w+)"}),
            GameEventRule("ENTITY_MOVING", "Entity moving", packet_types=["MoveEntity", "EntityPositionSync"], field_matchers={}),
            GameEventRule("ZOMBIE_NEARBY", "Zombie nearby at ~{values}", packet_types=["EntityPositionSync"],
                          field_matchers={"values._str": r"zombie"}),
            GameEventRule("CREEPER_NEARBY", "Creeper nearby!", packet_types=["EntityPositionSync"],
                          field_matchers={"values._str": r"creeper"}),
            GameEventRule("PLAYER_HURT", "Player took damage! Health={Health}", packet_types=["SetHealth"],
                          field_matchers={"Health": lambda v: True}),
            GameEventRule("PLAYER_LOW_HEALTH", "⚠️ LOW HEALTH!", packet_types=["SetHealth"],
                          field_matchers={"Health": lambda v: float(str(v).split()[0]) <= 6 if v else False}, cooldown_seconds=5),
            GameEventRule("ENTITY_HURT", "Entity damaged", packet_types=["DamageEvent", "HurtAnimation"], field_matchers={}),
            GameEventRule("TIME_CHANGE", "Time changed", packet_types=["SetTime"], field_matchers={}),
            GameEventRule("WEATHER_CHANGE", "Weather changed", packet_types=["GameEvent"], field_matchers={}),
            GameEventRule("BLOCK_UPDATE", "Block updated", packet_types=["BlockUpdate"], field_matchers={}),
            GameEventRule("ITEM_RECEIVED", "Item received", packet_types=["ContainerSetContent", "SetSlot"], field_matchers={}),
            GameEventRule("LAG_SPIKE", "Lag detected", packet_types=["ClientTickEnd"],
                          field_matchers={"values._str": r"running behind|Can't keep up"}),
            GameEventRule("PLAYER_GROUNDED", "Player touched ground", packet_types=["EntityPositionSync", "Pos", "PosRot"],
                          field_matchers={"onGround": lambda v: v == True or str(v).lower() == "true"}),
            GameEventRule("PLAYER_AIRBORNE", "Player is in the air", packet_types=["EntityPositionSync", "Pos"],
                          field_matchers={"onGround": lambda v: v == False}, cooldown_seconds=1),
        ]

    def analyze(self, packet):
        results = []
        for rule in self.rules:
            event = rule.match(packet, self._ctx_time())
            if event:
                event.timestamp = packet.get("timestamp", "")
                self.events.append(event)
                self.total_events += 1
                results.append(event)
                if event.event_type == "ENTITY_SPAWN" and "entityType" in event.data:
                    eid = packet.get("entityId") or packet.get("id")
                    if eid: self.entity_types[eid] = event.data.get("entityType", "?")
                if event.event_type == "PLAYER_HURT" and "Health" in event.data:
                    try: self.player_health = float(str(event.data["Health"]).split()[0])
                    except: pass
        return results

    def get_recent_events(self, n=20): return self.events[-n:]
    def get_summary(self):
        lines = [f"Player: 3pileo (ID {self.player_id or '?'})",
                 f"Position: {self.player_pos}", f"Health: {self.player_health:.0f}/20",
                 f"Nearby entities: {len(self.entity_types)}", f"Total events: {self.total_events}"]
        recent = self.get_recent_events(5)
        if recent:
            lines.append("\n--- Recent Events ---")
            for e in recent: lines.append(f"  {e}")
        return "\n".join(lines)

if __name__ == "__main__":
    analyzer = GameEventAnalyzer()
    for pkt in [
        {"type": "AddEntity", "entityType": "minecraft:zombie", "entityId": 42},
        {"type": "MoveEntity_PosRot", "entityId": 42, "xa": 100, "ya": 0, "za": 50},
        {"type": "ClientboundSetEntityMotionPacket", "id": 42, "movement": "(0.1, 0, 0.2)"},
        {"type": "DamageEvent", "entityId": 0},
        {"type": "SetHealth", "Health": "14.0"},
        {"type": "EntityPositionSync", "id": 10, "values": {"_str": "position=(-9.79, 75.0, 159.63)"}, "onGround": True},
    ]:
        for ev in analyzer.analyze(pkt):
            print(ev)
    print("\n" + analyzer.get_summary())
