#!/usr/bin/env python3
import json
import pathlib
from html import escape

ROOT = pathlib.Path(__file__).resolve().parents[1]
BASE = ROOT / "android-app/app/src/main/assets/avatar_source_base.json"
OUT_DIR = ROOT / "tools/avatar_pipeline_out"
OUT_DIR.mkdir(parents=True, exist_ok=True)
ANATOMY_JSON = OUT_DIR / "avatar_anatomy_report.json"
HTML_PATH = OUT_DIR / "anatomy_review.html"
MAP_PATH = ROOT / "tools/avatar_anatomy_map.json"
SUGGESTED_MAP_PATH = OUT_DIR / "avatar_anatomy_map.suggested.json"


def infer_part(name: str) -> str:
    n = name.lower()
    if "koltuk" in n or "fiskos" in n or "kolçak" in n or "kolã§ak" in n or "saat" in n:
        return "environment"
    if "göz kapa" in n or "gã¶z kapa" in n:
        return "eyelid"
    if "göz" in n or "gã¶z" in n or "pupil" in n:
        return "eye"
    if "ağız" in n or "aä" in n:
        return "mouth"
    if "kaş" in n or "kaå" in n:
        return "eyebrow"
    if "all" in n:
        return "cheek"
    if "saç" in n or "saã" in n:
        return "hair"
    if "yüz" in n or "yã¼z" in n:
        return "face"
    if "kol" in n:
        return "arm"
    if "boddy" in n or "body" in n:
        return "torso"
    if "ışık" in n or "ä±å" in n:
        return "highlight"
    return "unknown"


def first_vec(prop):
    if isinstance(prop, dict):
        if prop.get("a") == 0:
            return prop.get("k")
        if prop.get("a") == 1 and isinstance(prop.get("k"), list) and prop["k"]:
            first = prop["k"][0]
            if isinstance(first, dict):
                return first.get("s")
    return None


obj = json.loads(BASE.read_text(encoding="utf-8"))
layers = obj.get("layers", [])
rows = []
drop_layer_ids = []

for layer in layers:
    name = str(layer.get("nm", ""))
    part = infer_part(name)
    if part == "environment":
        drop_layer_ids.append(int(layer.get("ind")))
    ks = layer.get("ks", {}) if isinstance(layer.get("ks"), dict) else {}
    rows.append(
        {
            "id": int(layer.get("ind")),
            "name": name,
            "part_guess": part,
            "parent": layer.get("parent"),
            "ty": layer.get("ty"),
            "position_sample": first_vec(ks.get("p")),
            "scale_sample": first_vec(ks.get("s")),
            "opacity_sample": first_vec(ks.get("o")),
        }
    )

rows = sorted(rows, key=lambda x: x["id"])

report = {
    "source": str(BASE.relative_to(ROOT)),
    "summary": {
        "layer_count": len(rows),
        "drop_layer_ids_suggested": sorted(drop_layer_ids),
    },
    "layers": rows,
}
ANATOMY_JSON.write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")

part_groups = {}
for r in rows:
    part_groups.setdefault(r["part_guess"], []).append(r["id"])

suggested_map_payload = {
    "version": 1,
    "source": str(BASE.relative_to(ROOT)),
    "drop_layer_ids": sorted(drop_layer_ids),
    "part_groups": {k: sorted(v) for k, v in part_groups.items()},
}
SUGGESTED_MAP_PATH.write_text(json.dumps(suggested_map_payload, indent=2, ensure_ascii=False), encoding="utf-8")

rows_html = []
for r in rows:
    rows_html.append(
        "<tr>"
        f"<td>{r['id']}</td>"
        f"<td>{escape(str(r['name']))}</td>"
        f"<td>{escape(str(r['parent']))}</td>"
        f"<td>{escape(str(r['part_guess']))}</td>"
        f"<td><input class='label-input' data-id='{r['id']}' value='{escape(str(r['part_guess']))}' /></td>"
        f"<td><div class='thumb' id='iso-{r['id']}'></div></td>"
        f"<td><div class='thumb' id='ctx-{r['id']}'></div></td>"
        "</tr>"
    )

base_json_for_js = json.dumps(obj, ensure_ascii=False).replace("</", "<\\/")
report_json_for_js = json.dumps(report, ensure_ascii=False).replace("</", "<\\/")

html = f"""<!doctype html>
<html>
<head>
  <meta charset='utf-8'>
  <title>Avatar Anatomy Layer Atlas</title>
  <style>
    body {{ font-family: -apple-system,BlinkMacSystemFont,Segoe UI,sans-serif; margin: 20px; background:#f4f6fb; color:#111; }}
    .card {{ background:#fff; border-radius:12px; padding:16px; box-shadow:0 1px 8px rgba(0,0,0,.08); margin-bottom:16px; }}
    table {{ width:100%; border-collapse:collapse; font-size:12px; }}
    th,td {{ border-bottom:1px solid #e5e7eb; padding:8px; vertical-align:top; }}
    th {{ position:sticky; top:0; background:#f9fafb; z-index:1; }}
    .thumb {{ width:160px; height:160px; border:1px solid #d1d5db; border-radius:8px; background:#fff; overflow:hidden; }}
    .thumb img {{ width:100%; height:100%; object-fit:contain; display:block; }}
    .label-input {{ width:150px; padding:6px; border:1px solid #cbd5e1; border-radius:6px; }}
    .meta {{ color:#475569; font-size:13px; }}
    .actions {{ display:flex; gap:8px; flex-wrap:wrap; }}
    button {{ border:0; border-radius:8px; padding:8px 12px; background:#111827; color:#fff; cursor:pointer; }}
    code {{ background:#eef2ff; padding:2px 6px; border-radius:6px; }}
  </style>
</head>
<body>
  <div class='card'>
    <h2>Avatar Anatomy Layer Atlas</h2>
    <p class='meta'>Source: <code>{escape(str(BASE.relative_to(ROOT)))}</code></p>
    <p class='meta'>Each row renders two PNG previews: <b>isolated layer</b> and <b>layer + parent chain context</b>.</p>
    <p class='meta'>Edit labels in "Your Label" and click export to send me precise corrections.</p>
    <div class='actions'>
      <button onclick='exportLabels()'>Export Labels JSON</button>
      <button onclick='rerender()'>Re-render Previews</button>
    </div>
  </div>

  <div class='card'>
    <table>
      <thead>
        <tr>
          <th>ID</th>
          <th>Name</th>
          <th>Parent</th>
          <th>Guess</th>
          <th>Your Label</th>
          <th>Isolated PNG</th>
          <th>Context PNG</th>
        </tr>
      </thead>
      <tbody>
        {''.join(rows_html)}
      </tbody>
    </table>
  </div>

  <script src='https://cdnjs.cloudflare.com/ajax/libs/bodymovin/5.12.2/lottie.min.js'></script>
  <script>
    const BASE = {base_json_for_js};
    const REPORT = {report_json_for_js};

    function deepCopy(obj) {{ return JSON.parse(JSON.stringify(obj)); }}

    function keepSetForLayer(layerId, includeParents) {{
      const keep = new Set([layerId]);
      if (!includeParents) return keep;
      const byId = new Map((BASE.layers || []).map(l => [l.ind, l]));
      let current = byId.get(layerId);
      let guard = 0;
      while (current && current.parent != null && guard < 50) {{
        keep.add(current.parent);
        current = byId.get(current.parent);
        guard += 1;
      }}
      return keep;
    }}

    function variantForLayer(layerId, includeParents) {{
      const data = deepCopy(BASE);
      const keep = keepSetForLayer(layerId, includeParents);
      for (const layer of data.layers || []) {{
        if (!keep.has(layer.ind)) {{
          if (!layer.ks) layer.ks = {{}};
          layer.ks.o = {{ a: 0, k: 0 }};
          layer.hd = true;
        }}
      }}
      return data;
    }}

    function svgToPngDataUrl(svgEl, w, h) {{
      return new Promise((resolve) => {{
        const xml = new XMLSerializer().serializeToString(svgEl);
        const img = new Image();
        const svgBlob = new Blob([xml], {{type: 'image/svg+xml;charset=utf-8'}});
        const url = URL.createObjectURL(svgBlob);
        img.onload = () => {{
          const canvas = document.createElement('canvas');
          canvas.width = w;
          canvas.height = h;
          const ctx = canvas.getContext('2d');
          ctx.clearRect(0,0,w,h);
          ctx.drawImage(img, 0, 0, w, h);
          URL.revokeObjectURL(url);
          resolve(canvas.toDataURL('image/png'));
        }};
        img.onerror = () => {{
          URL.revokeObjectURL(url);
          resolve(null);
        }};
        img.src = url;
      }});
    }}

    async function renderOne(containerId, layerId, includeParents) {{
      const holder = document.getElementById(containerId);
      if (!holder) return;
      holder.innerHTML = '';
      const temp = document.createElement('div');
      temp.style.width = '160px';
      temp.style.height = '160px';
      holder.appendChild(temp);

      const anim = lottie.loadAnimation({{
        container: temp,
        renderer: 'svg',
        loop: false,
        autoplay: false,
        animationData: variantForLayer(layerId, includeParents),
      }});

      await new Promise((resolve) => setTimeout(resolve, 180));
      anim.goToAndStop(0, true);
      await new Promise((resolve) => setTimeout(resolve, 180));

      const svg = temp.querySelector('svg');
      if (!svg) return;
      const png = await svgToPngDataUrl(svg, 160, 160);
      holder.innerHTML = '';
      if (png) {{
        const img = document.createElement('img');
        img.src = png;
        holder.appendChild(img);
      }} else {{
        holder.textContent = 'render failed';
      }}
      anim.destroy();
    }}

    async function rerender() {{
      for (const row of REPORT.layers) {{
        await renderOne(`iso-${{row.id}}`, row.id, false);
        await renderOne(`ctx-${{row.id}}`, row.id, true);
      }}
    }}

    function exportLabels() {{
      const labels = {{}};
      document.querySelectorAll('.label-input').forEach((el) => {{
        labels[el.dataset.id] = el.value.trim();
      }});
      const payload = {{
        source: REPORT.source,
        labels_by_layer_id: labels,
      }};
      const blob = new Blob([JSON.stringify(payload, null, 2)], {{type: 'application/json'}});
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = 'avatar_layer_labels.json';
      a.click();
      URL.revokeObjectURL(url);
    }}

    rerender();
  </script>
</body>
</html>
"""

HTML_PATH.write_text(html, encoding="utf-8")
print(ANATOMY_JSON)
print(HTML_PATH)
print(SUGGESTED_MAP_PATH)
