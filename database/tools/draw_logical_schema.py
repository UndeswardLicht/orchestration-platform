"""Draws database/logical-schema.svg: the tables of the Flyway migrations, grouped and coloured by area.

The layout is placed by hand (column x, table y, edge routes). After a migration adds or changes a
table, update T (and E for a new foreign key), then run from the repository root:

    python database/tools/draw_logical_schema.py database/logical-schema.svg

Columns are listed keys first (PK, then FK), so foreign-key lines leave from the column they belong to.
"""
import sys
from xml.sax.saxutils import escape

OUT = sys.argv[1]

W = 260
HEAD = 28
ROW = 18
C = {1: 40, 2: 380, 3: 760, 4: 1100, 5: 1440}

AREAS = {
    "access": ("Users and settings", "#2563eb", "#eff6ff", "#bfdbfe"),
    "scen": ("Scenarios", "#15803d", "#f0fdf4", "#bbf7d0"),
    "exec": ("Runs and execution", "#c2410c", "#fff7ed", "#fed7aa"),
    "metrics": ("Metrics (raw → aggregated → mart)", "#7c3aed", "#f5f3ff", "#ddd6fe"),
    "audit": ("Audit", "#475569", "#f8fafc", "#cbd5e1"),
    "verdict": ("Verdicts", "#be123c", "#fff1f2", "#fecdd3"),
}

# (name, type, key, nullable)
T = {}
def table(name, area, col, top, rows, note=""):
    T[name] = dict(area=area, x=C[col], y=top, rows=rows, note=note)

N = True  # nullable
table("users", "access", 2, 125, [
    ("id", "bigint", "PK", 0), ("login", "varchar(64)", "UK", 0), ("email", "varchar(254)", "", N),
    ("password_hash", "varchar(255)", "", 0), ("role", "varchar(16)", "", 0),
    ("created_at", "timestamptz", "", 0), ("deleted_at", "timestamptz", "", N)])
table("settings", "access", 1, 125, [
    ("key", "varchar(64)", "PK", 0), ("updated_by", "bigint", "FK", N), ("value", "varchar(255)", "", 0),
    ("updated_at", "timestamptz", "", 0)], "reference data")
table("api_tokens", "access", 1, 250, [
    ("id", "bigint", "PK", 0), ("user_id", "bigint", "FK", 0), ("token_hash", "varchar(64)", "UK", 0),
    ("name", "varchar(100)", "", 0), ("prefix", "varchar(12)", "", 0), ("created_at", "timestamptz", "", 0),
    ("expires_at", "timestamptz", "", N), ("last_used_at", "timestamptz", "", N),
    ("revoked_at", "timestamptz", "", N)], "hash only")
table("audit_log", "audit", 1, 512, [
    ("id", "bigint", "PK", 0), ("at", "timestamptz", "", 0), ("action", "varchar(64)", "", 0),
    ("actor_kind", "varchar(16)", "", 0), ("actor", "varchar(100)", "", N), ("ip", "varchar(45)", "", N),
    ("details", "json", "", 0)], "append-only")
table("scenarios", "scen", 2, 355, [
    ("id", "bigint", "PK", 0), ("created_by", "bigint", "FK", 0), ("name", "varchar(200)", "UK", 0),
    ("description", "varchar(2000)", "", N), ("created_at", "timestamptz", "", 0)])
table("scenario_versions", "scen", 2, 521, [
    ("id", "bigint", "PK", 0), ("scenario_id", "bigint", "FK UK", 0), ("created_by", "bigint", "FK", 0),
    ("version", "int", "UK", 0), ("script", "text", "", 0), ("sha256", "varchar(64)", "", 0),
    ("created_at", "timestamptz", "", 0)], "immutable")
table("baselines", "scen", 2, 720, [
    ("id", "bigint", "PK", 0), ("scenario_id", "bigint", "FK", 0), ("run_id", "bigint", "FK", 0),
    ("set_by", "bigint", "FK", 0), ("active", "bool", "", 0), ("set_at", "timestamptz", "", 0),
    ("replaced_at", "timestamptz", "", N)], "one active")
table("rules", "scen", 1, 800, [
    ("id", "bigint", "PK", 0), ("scenario_id", "bigint", "FK UK", 0), ("created_by", "bigint", "FK", 0),
    ("updated_by", "bigint", "FK", N), ("metric", "varchar(16)", "UK", 0), ("operator", "varchar(8)", "UK", 0),
    ("tolerance_type", "varchar(16)", "", 0), ("tolerance", "float8", "", 0), ("confirm_runs", "smallint", "", 0),
    ("created_at", "timestamptz", "", 0), ("updated_at", "timestamptz", "", N)], "≥ 1 with a baseline")
table("runs", "exec", 3, 125, [
    ("id", "bigint", "PK", 0), ("started_by", "bigint", "FK", 0), ("cancelled_by", "bigint", "FK", N),
    ("scenario_version_id", "bigint", "FK", 0), ("target_id", "bigint", "FK", N), ("target_url", "varchar(2048)", "", 0),
    ("target_host", "varchar(253)", "", 0), ("profile_type", "varchar(32)", "", 0), ("vus", "int", "", N),
    ("rate", "int", "", N), ("pre_allocated_vus", "int", "", N), ("max_vus", "int", "", N),
    ("duration_sec", "int", "", 0), ("worker_count", "int", "", 0), ("rps_limit", "int", "", N),
    ("k6_cpus", "numeric(4,2)", "", N), ("k6_mem_mb", "int", "", N), ("warmup_sec", "int", "", N),
    ("status", "varchar(16)", "", 0), ("failure_reason", "varchar(1000)", "", N), ("k6_errors", "varchar(4000)", "", N), ("verdict", "varchar(16)", "", N),
    ("source", "varchar(8)", "", 0),
    ("created_at", "timestamptz", "", 0), ("started_at", "timestamptz", "", N), ("finished_at", "timestamptz", "", N),
    ("cancel_requested_at", "timestamptz", "", N), ("reassigned", "bool", "", 0), ("version", "bigint", "", 0)])
table("run_segments", "exec", 4, 125, [
    ("id", "bigint", "PK", 0), ("run_id", "bigint", "FK UK", 0), ("worker_id", "bigint", "FK", 0),
    ("idx", "int", "UK", 0), ("segment", "varchar(64)", "", 0), ("sequence", "varchar(4096)", "", 0),
    ("attempt", "int", "", 0), ("status", "varchar(16)", "", 0), ("assigned_at", "timestamptz", "", 0),
    ("started_at", "timestamptz", "", N), ("finished_at", "timestamptz", "", N), ("exit_code", "int", "", N)])
table("workers", "exec", 5, 125, [
    ("id", "bigint", "PK", 0), ("name", "varchar(100)", "UK", 0), ("status", "varchar(16)", "", 0),
    ("cpus", "float8", "", 0), ("mem_mb", "int", "", 0), ("version", "varchar(64)", "", 0),
    ("secret_hash", "varchar(255)", "", 0), ("last_heartbeat_at", "timestamptz", "", 0),
    ("registered_at", "timestamptz", "", 0)])
table("run_segment_attempts", "exec", 5, 383, [
    ("run_segment_id", "bigint", "PK FK", 0), ("attempt", "int", "PK", 0), ("worker_id", "bigint", "FK", 0),
    ("assigned_at", "timestamptz", "", 0), ("started_at", "timestamptz", "", N), ("ended_at", "timestamptz", "", 0),
    ("ended_because", "varchar(16)", "", 0)])
table("targets", "exec", 4, 410, [
    ("id", "bigint", "PK", 0), ("created_by", "bigint", "FK", 0), ("deleted_by", "bigint", "FK", N),
    ("host", "varchar(253)", "UK", 0), ("token", "varchar(43)", "UK", 0), ("created_at", "timestamptz", "", 0),
    ("verified_at", "timestamptz", "", N), ("verified_by_method", "varchar(8)", "", N),
    ("last_check_at", "timestamptz", "", N), ("last_error", "varchar(500)", "", N),
    ("deleted_at", "timestamptz", "", N)], "soft delete")
table("metric_points", "metrics", 4, 955, [
    ("run_segment_id", "bigint", "PK FK", 0), ("attempt", "int", "PK", 0), ("second", "timestamptz", "PK", 0),
    ("run_id", "bigint", "FK", 0), ("digest", "bytea", "", 0), ("reqs", "bigint", "", 0), ("failed", "bigint", "", 0),
    ("vus", "int", "", 0), ("received_at", "timestamptz", "", 0)], "raw")
table("run_metrics", "metrics", 3, 955, [
    ("run_id", "bigint", "PK FK", 0), ("second", "timestamptz", "PK", 0), ("workers", "int", "", 0),
    ("reqs", "bigint", "", 0), ("failed", "bigint", "", 0), ("vus", "int", "", 0), ("p50", "float8", "", N),
    ("p95", "float8", "", N), ("p99", "float8", "", N), ("mean", "float8", "", N), ("digest", "bytea", "", 0),
    ("updated_at", "timestamptz", "", 0)], "aggregated")
table("run_summary", "metrics", 2, 955, [
    ("run_id", "bigint", "PK FK", 0), ("window_from", "timestamptz", "", 0), ("window_to", "timestamptz", "", 0),
    ("seconds", "int", "", 0), ("warmup_left_out", "bool", "", 0), ("gap_seconds", "int", "", 0),
    ("reqs", "bigint", "", 0), ("failed", "bigint", "", 0), ("rps", "float8", "", 0), ("error_rate", "float8", "", 0),
    ("p50", "float8", "", N), ("p95", "float8", "", N), ("p99", "float8", "", N), ("mean", "float8", "", N),
    ("max", "float8", "", N), ("digest", "bytea", "", 0), ("partial", "bool", "", 0), ("points", "int", "", 0),
    ("computed_at", "timestamptz", "", 0)], "mart")
table("verdicts", "verdict", 5, 770, [
    ("run_id", "bigint", "PK FK", 0), ("baseline_id", "bigint", "FK", N), ("verdict", "varchar(16)", "", 0),
    ("reason", "varchar(1000)", "", N), ("last_report_at", "timestamptz", "", N),
    ("computed_at", "timestamptz", "", 0)], "insert-only")
table("verdict_rule_results", "verdict", 5, 960, [
    ("id", "bigint", "PK", 0), ("run_id", "bigint", "FK UK", 0), ("rule_id", "bigint", "", 0),
    ("metric", "varchar(16)", "UK", 0), ("operator", "varchar(8)", "UK", 0), ("tolerance_type", "varchar(16)", "", 0),
    ("tolerance", "float8", "", 0), ("baseline_value", "float8", "", 0), ("actual_value", "float8", "", 0),
    ("limit_value", "float8", "", 0), ("diff_pct", "float8", "", N), ("status", "varchar(8)", "", 0),
    ("confirm_runs", "smallint", "", 0), ("in_a_row", "smallint", "", 0)], "insert-only")

def h(t): return HEAD + 4 + len(T[t]["rows"]) * ROW + 4
def top(t): return T[t]["y"]
def bottom(t): return T[t]["y"] + h(t)
def left(t): return T[t]["x"]
def right(t): return T[t]["x"] + W
def ry(t, col):
    for i, r in enumerate(T[t]["rows"]):
        if r[0] == col:
            return T[t]["y"] + HEAD + 4 + i * ROW + ROW / 2
    raise KeyError(col)

# Edges: (points from child to parent, child end, parent end)
E = []
def edge(points, child, parent):
    E.append((points, child, parent))

edge([(right("settings"), ry("settings", "updated_by")), (left("users"), ry("settings", "updated_by"))], "zero-many", "zero-one")
# The owner of an API token: up beside the table, into users above the scenario lines
y = ry("api_tokens", "user_id")
edge([(right("api_tokens"), y), (325, y), (325, 240), (left("users"), 240)], "zero-many", "one")
y = ry("scenarios", "created_by")
edge([(left("scenarios"), y), (350, y), (350, 268), (left("users"), 268)], "zero-many", "one")
y = ry("scenario_versions", "created_by")
edge([(left("scenario_versions"), y), (335, y), (335, 250), (left("users"), 250)], "zero-many", "one")
edge([(510, top("scenario_versions")), (510, bottom("scenarios"))], "one-many", "one")
for col, kind in (("started_by", "one"), ("cancelled_by", "zero-one")):
    y = ry("runs", col)
    edge([(left("runs"), y), (right("users"), y)], "zero-many", kind)
y = ry("runs", "scenario_version_id")
edge([(left("runs"), y), (700, y), (700, ry("scenario_versions", "id")), (right("scenario_versions"), ry("scenario_versions", "id"))], "zero-many", "one")
y = ry("run_segments", "run_id")
edge([(left("run_segments"), y), (right("runs"), y)], "one-many", "one")
y = ry("run_segments", "worker_id")
edge([(right("run_segments"), y), (left("workers"), y)], "zero-many", "one")
y = ry("run_segment_attempts", "run_segment_id")
edge([(left("run_segment_attempts"), y), (1400, y), (1400, 340), (right("run_segments"), 340)], "zero-many", "one")
edge([(1640, top("run_segment_attempts")), (1640, bottom("workers"))], "zero-many", "one")
edge([(1340, top("metric_points")), (1340, 712), (1390, 712), (1390, 360), (right("run_segments"), 360)], "zero-many", "one")
# A run's verified target, and who added and deleted a target (round the bottom of runs to users)
y = ry("runs", "target_id")
edge([(right("runs"), y), (1060, y), (1060, ry("targets", "id")), (left("targets"), ry("targets", "id"))], "zero-many", "zero-one")
y = ry("targets", "created_by")
edge([(left("targets"), y), (1068, y), (1068, 706), (725, 706), (725, 262), (right("users"), 262)], "zero-many", "one")
y = ry("targets", "deleted_by")
edge([(left("targets"), y), (1076, y), (1076, 714), (715, 714), (715, 276), (right("users"), 276)], "zero-many", "zero-one")
y = ry("metric_points", "run_id")
edge([(left("metric_points"), y), (1060, y), (1060, 600), (right("runs"), 600)], "zero-many", "one")
edge([(890, top("run_metrics")), (890, bottom("runs"))], "zero-many", "one")
y = ry("run_summary", "run_id")
edge([(right("run_summary"), y), (710, y), (710, 630), (left("runs"), 630)], "zero-one", "one")
# A scenario's baselines (US-11): up beside the scenario's versions, into runs above the summary's line,
# and down the left to who set them
y = ry("baselines", "scenario_id")
edge([(right("baselines"), y), (666, y), (666, 450), (right("scenarios"), 450)], "zero-many", "one")
y = ry("baselines", "run_id")
edge([(right("baselines"), y), (688, y), (688, 590), (left("runs"), 590)], "zero-many", "one")
y = ry("baselines", "set_by")
edge([(left("baselines"), y), (342, y), (342, 262), (left("users"), 262)], "zero-many", "one")

# Threshold rules (US-12): right through the gap into the scenario, and up two lanes to who wrote them
y = ry("rules", "scenario_id")
edge([(right("rules"), y), (358, y), (358, 470), (left("scenarios"), 470)], "zero-many", "one")
y = ry("rules", "created_by")
edge([(right("rules"), y), (330, y), (330, 274), (left("users"), 274)], "zero-many", "one")
y = ry("rules", "updated_by")
edge([(right("rules"), y), (346, y), (346, 280), (left("users"), 280)], "zero-many", "zero-one")

# Verdicts (US-13): from the top into runs below the targets, left straight into the baseline, and the rule
# results up into their verdict
edge([(1500, top("verdicts")), (1500, 655), (right("runs"), 655)], "zero-one", "one")
y = ry("verdicts", "baseline_id")
edge([(left("verdicts"), y), (right("baselines"), y)], "zero-many", "zero-one")
edge([(1640, top("verdict_rule_results")), (1640, bottom("verdicts"))], "zero-many", "one")

REGIONS = [
    # Users and settings is an L: both columns at the top, the left one down to the API tokens
    ("access", [(25, 90), (655, 90), (655, 312), (315, 312), (315, 465), (25, 465)]),
    ("audit", 25, 480, 315, 750),
    # Scenarios is an L too: the column of versions and baselines, and the rules below the audit log
    ("scen", [(365, 320), (655, 320), (655, 900), (345, 900), (345, 1060), (25, 1060), (25, 765), (365, 765)]),
    ("exec", 745, 90, 1715, 700),
    ("metrics", 365, 920, 1375, 1350),
    ("verdict", 1400, 730, 1715, 1350),
]

SANS = "Segoe UI, Helvetica, Arial, sans-serif"
MONO = "Consolas, Menlo, 'DejaVu Sans Mono', monospace"
LINE = "#475569"
out = []
WIDTH, HEIGHT = 1740, 1370
out.append(f'<svg xmlns="http://www.w3.org/2000/svg" width="{WIDTH}" height="{HEIGHT}" viewBox="0 0 {WIDTH} {HEIGHT}" font-family="{SANS}">')
out.append(f'<rect width="{WIDTH}" height="{HEIGHT}" fill="#ffffff"/>')
out.append(f'<text x="25" y="36" font-size="22" font-weight="700" fill="#0f172a">LTP — logical database schema</text>')
out.append(f'<text x="25" y="60" font-size="13" fill="#475569">PostgreSQL 18 · 18 tables · Flyway migrations V1–V18 · keys are listed first in each table; italic = nullable</text>')

# Legend: notation (top right)
lx = 1000
def glyph(x, y, dx, dy, kind):
    """Draws an end glyph for an end point (x, y); (dx, dy) points from the line into the box."""
    px, py = -dy, dx
    s = []
    def bar(d):
        cx, cy = x - dx * d, y - dy * d
        s.append(f'<line x1="{cx + px * 6}" y1="{cy + py * 6}" x2="{cx - px * 6}" y2="{cy - py * 6}" stroke="{LINE}" stroke-width="1.4"/>')
    def circle(d):
        cx, cy = x - dx * d, y - dy * d
        s.append(f'<circle cx="{cx}" cy="{cy}" r="4" fill="#ffffff" stroke="{LINE}" stroke-width="1.4"/>')
    def crow():
        ax, ay = x - dx * 12, y - dy * 12
        for k in (-1, 0, 1):
            s.append(f'<line x1="{ax}" y1="{ay}" x2="{x + px * 7 * k}" y2="{y + py * 7 * k}" stroke="{LINE}" stroke-width="1.4"/>')
    if kind == "one":
        bar(6); bar(11)
    elif kind == "zero-one":
        bar(6); circle(16)
    elif kind == "zero-many":
        crow(); circle(18)
    elif kind == "one-many":
        crow(); bar(16)
    return "".join(s)

items = [("one", "exactly one"), ("zero-one", "zero or one"), ("zero-many", "zero or many"), ("one-many", "one or many")]
x0 = 1010
for i, (kind, label) in enumerate(items):
    bx = x0 + i * 180
    out.append(f'<line x1="{bx}" y1="48" x2="{bx + 40}" y2="48" stroke="{LINE}" stroke-width="1.4"/>')
    out.append(glyph(bx + 40, 48, 1, 0, kind))
    out.append(f'<text x="{bx + 50}" y="52" font-size="12" fill="#334155">{label}</text>')
out.append(f'<text x="{x0}" y="26" font-size="12" font-weight="600" fill="#334155">Relationship ends (crow’s foot; the end at a table says how many rows of it take part)</text>')

for area, *box in REGIONS:
    label, strong, fill, stroke = AREAS[area]
    if len(box) == 1:
        corners = box[0]
        x1, y1 = corners[0]
        d = " ".join(("M" if i == 0 else "L") + f"{x},{y}" for i, (x, y) in enumerate(corners)) + " Z"
        out.append(f'<path d="{d}" fill="{fill}" stroke="{stroke}" stroke-width="1.5" stroke-linejoin="round"/>')
    else:
        x1, y1, x2, y2 = box
        out.append(f'<rect x="{x1}" y="{y1}" width="{x2 - x1}" height="{y2 - y1}" rx="10" fill="{fill}" stroke="{stroke}" stroke-width="1.5"/>')
    out.append(f'<text x="{x1 + 12}" y="{y1 + 22}" font-size="14" font-weight="700" fill="{strong}">{escape(label)}</text>')

# Edges under the boxes
for points, child, parent in E:
    d = " ".join(("M" if i == 0 else "L") + f"{x},{y}" for i, (x, y) in enumerate(points))
    out.append(f'<path d="{d}" fill="none" stroke="{LINE}" stroke-width="1.4"/>')

KEY_COLORS = {"PK": "#b45309", "FK": "#1d4ed8", "UK": "#0f766e"}
for name, t in T.items():
    label, strong, fill, stroke = AREAS[t["area"]]
    x, y, hh = t["x"], t["y"], h(name)
    out.append(f'<rect x="{x}" y="{y}" width="{W}" height="{hh}" rx="6" fill="#ffffff" stroke="{strong}" stroke-width="1.5"/>')
    out.append(f'<path d="M{x},{y + HEAD} L{x},{y + 6} Q{x},{y} {x + 6},{y} L{x + W - 6},{y} Q{x + W},{y} {x + W},{y + 6} L{x + W},{y + HEAD} Z" fill="{strong}"/>')
    out.append(f'<text x="{x + 10}" y="{y + 19}" font-size="13" font-weight="700" fill="#ffffff" font-family="{MONO}">{name}</text>')
    if t["note"]:
        out.append(f'<text x="{x + W - 10}" y="{y + 19}" font-size="11" fill="#ffffff" text-anchor="end" font-style="italic">{escape(t["note"])}</text>')
    for i, (col, typ, key, nullable) in enumerate(t["rows"]):
        cy = y + HEAD + 4 + i * ROW + ROW / 2
        if i % 2 == 1:
            out.append(f'<rect x="{x + 1}" y="{cy - ROW / 2}" width="{W - 2}" height="{ROW}" fill="#f8fafc"/>')
        kx = x + 8
        for part in key.split():
            out.append(f'<text x="{kx}" y="{cy + 4}" font-size="9.5" font-weight="700" fill="{KEY_COLORS[part]}">{part}</text>')
            kx += 17
        style = ' font-style="italic"' if nullable else ''
        weight = ' font-weight="700"' if "PK" in key else ''
        out.append(f'<text x="{x + 44}" y="{cy + 4}" font-size="11.5" fill="{"#64748b" if nullable else "#0f172a"}" font-family="{MONO}"{style}{weight}>{col}</text>')
        out.append(f'<text x="{x + W - 8}" y="{cy + 4}" font-size="10.5" fill="#64748b" text-anchor="end" font-family="{MONO}">{escape(typ)}</text>')

# End glyphs on top of the lines
for points, child, parent in E:
    (x1, y1), (x2, y2) = points[0], points[1]
    dx, dy = (x1 - x2), (y1 - y2)
    n = abs(dx) + abs(dy)
    out.append(glyph(x1, y1, dx / n, dy / n, child))
    (x1, y1), (x2, y2) = points[-1], points[-2]
    dx, dy = (x1 - x2), (y1 - y2)
    n = abs(dx) + abs(dy)
    out.append(glyph(x1, y1, dx / n, dy / n, parent))

# Notes
out.append(f'<text x="40" y="697" font-size="11" fill="#475569">No foreign keys on purpose: entries keep</text>')
out.append(f'<text x="40" y="712" font-size="11" fill="#475569">their meaning after a user is renamed or</text>')
out.append(f'<text x="40" y="727" font-size="11" fill="#475569">deleted; failed sign-ins name unknown logins.</text>')
out.append(f'<text x="1100" y="1190" font-size="11" fill="#475569">Each layer is built only from the one before it;</text>')
out.append(f'<text x="1100" y="1205" font-size="11" fill="#475569">run_metrics and run_summary can always be</text>')
out.append(f'<text x="1100" y="1220" font-size="11" fill="#475569">rebuilt from metric_points.</text>')
out.append('</svg>')

with open(OUT, "w", encoding="utf-8", newline="\n") as f:
    f.write("\n".join(out) + "\n")
