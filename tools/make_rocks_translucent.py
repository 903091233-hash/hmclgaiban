#!/usr/bin/env python3
"""Replace rock block models & blockstates with translucent (glass-style) versions."""
import json, shutil, tempfile, os, zipfile

jar = r"F:\HMCL\.minecraft\versions\26.2\26.2.jar"
rocks = [
    "stone", "gravel", "cobblestone", "mossy_cobblestone",
    "andesite", "diorite", "granite",
    "deepslate", "tuff", "calcite", "dripstone_block",
    "basalt", "blackstone",
    "sandstone", "red_sandstone",
    "netherrack", "end_stone",
    "obsidian", "crying_obsidian", "bedrock",
    "prismarine",
    "stone_bricks", "mossy_stone_bricks",
    "deepslate_bricks", "deepslate_tiles",
    "tuff_bricks", "end_stone_bricks",
    "prismarine_bricks", "bricks",
]

translucent_model = {
    "parent": "minecraft:block/cube_all",
    "textures": {
        "all": {
            "force_translucent": True,
            "sprite": None  # placeholder
        }
    }
}

blockstate = {
    "variants": {
        "": {
            "model": None  # placeholder
        }
    }
}

tmp = tempfile.mktemp(suffix=".jar")
# Read all original entries
with zipfile.ZipFile(jar, 'r') as zin:
    entries = {e.filename: (e, zin.read(e.filename)) for e in zin.infolist()}

# Determine which paths to replace
replace_paths = set()
for r in rocks:
    replace_paths.add(f"assets/minecraft/models/block/{r}.json")
    replace_paths.add(f"assets/minecraft/blockstates/{r}.json")

# Write new jar (copy all non-replaced entries, add new ones)
with zipfile.ZipFile(tmp, 'w', zipfile.ZIP_DEFLATED) as z:
    for r in rocks:
        model_path = f"assets/minecraft/models/block/{r}.json"
        state_path = f"assets/minecraft/blockstates/{r}.json"

        # Build model JSON
        m = dict(translucent_model)
        m["textures"]["all"]["sprite"] = f"minecraft:block/{r}"
        model_bytes = json.dumps(m, indent=2).encode('utf-8')

        # Build blockstate JSON
        s = dict(blockstate)
        s["variants"][""]["model"] = f"minecraft:block/{r}"
        state_bytes = json.dumps(s, indent=2).encode('utf-8')

        # Write new entries (overrides old in the fresh archive)
        z.writestr(model_path, model_bytes)
        z.writestr(state_path, state_bytes)
        print(f"  ✅ {r}: model + blockstate")

    # Copy all other original entries (skip replaced ones)
    for name, (info, data) in entries.items():
        if name not in replace_paths and not name.startswith("META-INF/"):
            z.writestr(info, data)

shutil.move(tmp, jar)
print(f"\n✅ All {len(rocks)} rocks updated with force_translucent=true")
