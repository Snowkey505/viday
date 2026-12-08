#!/usr/bin/env python3
"""ЛР6 — генератор дашборда Grafana «Трассировка и логирование: сравнение ресурсов».

Дашборд строится по тем же таблицам PostgreSQL, что и дашборды ЛР4
(benchmark-db), и показывает ВСЕ прогоны матрицы ЛР6 без повторного запуска
тестов. Рамп-панели дашбордов ЛР4 не изменяются.

Верхние переключатели:
  • «Режим графиков» — сравнение конфигураций / детали прогона / все прогоны;
  • «Сценарий» — 6 значений: smoke, ramp, stress, soak, soak-10pct, soak-20pct
    (последние два хранятся в БД как scenario = soak-errors, но различаются
    config.profile, поэтому здесь разведены в отдельные варианты);
  • «Конфигурация» — off-default / on-default / off-extended / on-extended;
  • «Прогон» — конкретный run_id выбранного сценария и конфигурации.

Данные трассировки и мониторинга берутся из lt_app_samples (счётчики
viday_tracing_*), lt_lr6_monitoring_samples и lt_lr6_monitoring_summary
(импортируются scripts/import-lr6-monitoring.py).

Запуск:
  python3 scripts/generate-lr6-dashboard.py
"""
import json
import os

PG = {"type": "grafana-postgresql-datasource", "uid": "benchmark_pg"}
DASH_UID = "loadtest-lr6"

# Ключ сценария: в ЛР4 10%/20% — один scenario = soak-errors, в отчёте ЛР6
# это два самостоятельных сценария. Разводим их по config.profile.
SCENARIO_KEY = """(
  CASE WHEN COALESCE(r.config->>'profile', '') IN ('soak-10pct', 'soak-20pct')
       THEN r.config->>'profile'
       ELSE r.scenario END
)"""

# Ключ конфигурации ЛР6: tracing on/off × default/extended logging.
VARIANT_KEY = """(
  CASE WHEN COALESCE(r.config->'lr6'->>'tracing_enabled', 'false') = 'true'
       THEN 'on' ELSE 'off' END || '-' ||
  CASE WHEN COALESCE(r.config->'lr6'->>'logging_profile', '') LIKE '%extended%'
       THEN 'extended' ELSE 'default' END
)"""

# Restrict LR6 to its real profiles: LR4 also writes an lr6 object.
# Old final runs predate series metadata; keep them separate from v2 runs.
def series_key(alias):
    return f"""COALESCE(NULLIF({alias}.config->'lr6'->>'series', ''),
      CASE WHEN {alias}.run_id LIKE 'lr6-final-%' THEN 'lr6-final (legacy)'
           ELSE {alias}.run_id END)"""


def is_lr6(alias):
    return f"""{alias}.config->'lr6'->>'logging_profile' IN ('lr6-default', 'lr6-extended')
      AND COALESCE({alias}.config->>'workload', 'auth') = 'auth'
      AND {alias}.status = 'completed'"""


SERIES_LIST = f"""SELECT {series_key('x')} AS series, max(x.started_at) AS latest
  FROM lt_runs x WHERE {is_lr6('x')}
  GROUP BY 1"""
SERIES_FILTER = f"""{is_lr6('r')}
  AND {series_key('r')} = CASE WHEN '$series' = '__latest__'
    THEN (SELECT series FROM ({SERIES_LIST}) s ORDER BY latest DESC, series DESC LIMIT 1)
    ELSE '$series' END"""
FILTERS = f"""{SERIES_FILTER}
  AND ('$scenario' = '*' OR {SCENARIO_KEY} = '$scenario')
  AND ('$variant' = '*' OR {VARIANT_KEY} = '$variant')"""

# Only detail mode honors the explicitly selected run. Stale selections fall
# back to the newest run inside the SAME series/scenario/configuration.
RUN = f"""(SELECT COALESCE(
  (SELECT r.run_id FROM lt_runs r WHERE {FILTERS}
     AND '$mode' = 'detail' AND r.run_id = NULLIF('$run', '')),
  (SELECT r.run_id FROM lt_runs r WHERE {FILTERS}
     ORDER BY r.started_at DESC, r.run_id DESC LIMIT 1)))"""
RUN_SET = f"""(SELECT r.run_id FROM lt_runs r WHERE {FILTERS})"""


def target(sql, fmt="table"):
    return {
        "refId": "A", "datasource": PG, "editorMode": "code",
        "format": fmt, "rawQuery": True, "rawSql": sql.strip(), "maxDataPoints": 4000,
    }


def field_config(unit="short", decimals=1, axis="", log=False):
    return {
        "defaults": {
            "unit": unit, "decimals": decimals,
            "color": {"mode": "palette-classic"}, "mappings": [],
            "thresholds": {"mode": "absolute", "steps": [{"color": "green", "value": None}]},
            "custom": {
                "drawStyle": "line", "lineInterpolation": "linear", "lineWidth": 1,
                "fillOpacity": 10, "gradientMode": "none", "spanNulls": True,
                "showPoints": "never", "pointSize": 3,
                "stacking": {"mode": "none", "group": "A"},
                "axisPlacement": "auto", "axisLabel": axis, "axisColorMode": "text",
                "scaleDistribution": {"type": "log", "log": 10} if log else {"type": "linear"},
                "hideFrom": {"legend": False, "tooltip": False, "viz": False},
            },
        },
        "overrides": [],
    }


def panel(pid, ptype, title, grid, sql, fmt="table", fc=None, options=None):
    return {
        "id": pid, "type": ptype, "title": title, "gridPos": grid,
        "datasource": PG, "targets": [target(sql, fmt)],
        "fieldConfig": fc or {"defaults": {}, "overrides": []},
        "options": options or {},
    }


def row(pid, title, y):
    return {
        "id": pid, "type": "row", "title": title,
        "gridPos": {"h": 1, "w": 24, "x": 0, "y": y},
        "collapsed": False, "panels": [],
    }


def text_panel(pid, title, content, grid):
    return {
        "id": pid, "type": "text", "title": title, "gridPos": grid,
        "options": {"mode": "markdown", "code": {"language": "plaintext"}, "content": content},
        "fieldConfig": {"defaults": {}, "overrides": []},
    }


def table(pid, title, sql, y, h=8, w=24, x=0):
    return panel(pid, "table", title, {"h": h, "w": w, "x": x, "y": y}, sql,
                 fmt="table",
                 fc={"defaults": {"custom": {"align": "auto", "cellOptions": {"type": "auto"},
                                             "inspect": False}, "mappings": []}, "overrides": []},
                 options={"showHeader": True, "cellHeight": "sm",
                          "footer": {"show": False, "reducer": ["sum"],
                                     "countRows": False, "fields": ""}})


def stat(pid, title, sql, grid, unit="short", decimals=1):
    return panel(pid, "stat", title, grid, sql, fmt="table",
                 fc={"defaults": {"unit": unit, "decimals": decimals, "mappings": []},
                     "overrides": []},
                 options={"reduceOptions": {"values": False, "calcs": ["lastNotNull"],
                                            "fields": ""},
                          "orientation": "auto", "textMode": "auto", "colorMode": "value",
                          "graphMode": "area", "justifyMode": "auto"})


def timeseries(pid, title, sql, grid, unit="short", decimals=1, axis="", log=False):
    return panel(pid, "timeseries", title, grid, sql, "time_series",
                 field_config(unit, decimals, axis, log),
                 {"legend": {"showLegend": True, "displayMode": "table",
                             "placement": "bottom", "calcs": ["max", "mean", "lastNotNull"]},
                  "tooltip": {"mode": "multi", "sort": "none"}})


# ---------------------------------------------------------------------------
# Общие SQL-блоки
# ---------------------------------------------------------------------------
ALL_RUNS = f"""WITH runs AS (
  SELECT r.run_id, r.started_at, r.config,
         {SCENARIO_KEY} AS scenario_key,
         {VARIANT_KEY} AS variant_key
  FROM lt_runs r
  WHERE {FILTERS}
)"""

PERF = """perf AS (
  SELECT run_id,
         sum(requests)::bigint AS requests,
         sum(requests) / NULLIF(sum(duration_s), 0) AS rps,
         max(p95_ms) AS p95_ms,
         max(p99_ms) AS p99_ms,
         sum(errors_unexpected)::double precision
           / NULLIF(sum(requests), 0) * 100 AS fail_pct,
         sum(errors_injected)::double precision
           / NULLIF(sum(requests), 0) * 100 AS injected_pct
  FROM lt_scenario_summary
  WHERE scope = 'overall' AND operation = 'all'
  GROUP BY run_id
)"""

RES = """res AS (
  SELECT run_id,
         avg(cpu_median) AS cpu_med,
         avg(cpu_max) AS cpu_max,
         avg(ram_median / 1000000.0) AS ram_med_mb,
         avg(ram_max / 1000000.0) AS ram_max_mb
  FROM lt_resources WHERE component = 'api' GROUP BY run_id
)"""

TRACE = """tr AS (
  SELECT run_id,
         max(tracing_spans_total) AS spans,
         max(tracing_export_cpu_seconds) AS export_cpu_s,
         max(tracing_export_allocated_bytes) AS export_alloc_b,
         max(tracing_export_bytes) AS export_bytes
  FROM lt_app_samples GROUP BY run_id
)"""

MON = """mon AS (
  SELECT run_id,
         avg(cpu_mean) AS mon_cpu_mean,
         avg(ram_mean_mib * 1.048576) AS mon_ram_mb
  FROM lt_lr6_monitoring_summary GROUP BY run_id
)"""

ALL_RUNS_TABLE_SQL = f"""
{ALL_RUNS},
{PERF},
{RES},
{TRACE},
{MON}
SELECT runs.run_id AS "прогон",
       runs.scenario_key AS "сценарий",
       runs.variant_key AS "конфигурация",
       CASE WHEN COALESCE(runs.config->'lr6'->>'tracing_enabled','false') = 'true'
            THEN 'вкл' ELSE 'выкл' END AS "трассировка",
       COALESCE(runs.config->'lr6'->>'logging_profile','') AS "профиль логов",
       COALESCE(runs.config->>'api_cpus','-') AS "CPU",
       round((runs.config->>'api_ram_mb')::numeric * 1.048576, 1) AS "RAM MB",
       COALESCE(runs.config->>'coroutines','-') AS "корутины",
       p.requests AS "запросов",
       round(p.rps::numeric, 1) AS "RPS",
       round(p.p95_ms::numeric, 1) AS "p95, мс",
       round(p.fail_pct::numeric, 2) AS "отказы, %",
       round(p.injected_pct::numeric, 2) AS "инъекции, %",
       round(r.cpu_med::numeric, 2) AS "CPU API med, %",
       round(r.ram_med_mb::numeric, 1) AS "RAM API med, MB",
       t.spans::bigint AS "спанов",
       round(t.export_cpu_s::numeric, 3) AS "CPU экспорта, с",
       round((t.export_alloc_b / 1000000.0)::numeric, 1) AS "выделено экспортом, MB",
       round(m.mon_cpu_mean::numeric, 3) AS "мониторинг CPU, %",
       round(m.mon_ram_mb::numeric, 1) AS "мониторинг RAM, MB",
       to_char(runs.started_at, 'YYYY-MM-DD HH24:MI') AS "старт"
FROM runs
LEFT JOIN perf p ON p.run_id = runs.run_id
LEFT JOIN res r ON r.run_id = runs.run_id
LEFT JOIN tr t ON t.run_id = runs.run_id
LEFT JOIN mon m ON m.run_id = runs.run_id
ORDER BY runs.started_at DESC
"""

MATRIX_SQL = f"""
{ALL_RUNS},
{PERF},
{RES},
{TRACE},
base AS (
  SELECT runs.scenario_key, runs.variant_key,
         count(*)::int AS runs_cnt,
         string_agg(runs.run_id, ', ' ORDER BY runs.started_at DESC) AS run_ids,
         MAX(COALESCE(runs.config->>'api_cpus','-')) AS cpu,
         MAX(round((runs.config->>'api_ram_mb')::numeric * 1.048576, 1)) AS ram,
         MAX(COALESCE(runs.config->>'coroutines','-')) AS coroutines,
         MAX(round((runs.config->>'api_heap_mb')::numeric * 1.048576, 1)) AS heap,
         MAX(COALESCE(runs.config->>'dispatcher_threads','-')) AS threads,
         MAX(CASE WHEN runs.scenario_key = 'smoke'
                  THEN runs.config->>'smoke_duration' END) AS smoke_dur,
         MAX(CASE WHEN runs.scenario_key = 'ramp'
                  THEN runs.config->>'ramp_step_duration' END) AS ramp_dur,
         MAX(CASE WHEN runs.scenario_key = 'stress'
                  THEN runs.config->>'stress_overload_duration' END) AS stress_dur,
         MAX(CASE WHEN runs.scenario_key LIKE 'soak%'
                  THEN runs.config->>'soak_duration' END) AS soak_dur,
         MAX(COALESCE(runs.config->>'error_rate','0')) AS error_rate,
         avg(p.rps) AS rps, avg(p.p95_ms) AS p95, avg(p.fail_pct) AS fail_pct,
         avg(r.cpu_med) AS cpu_med, avg(r.ram_med_mb) AS ram_med,
         avg(t.spans) AS spans, avg(t.export_cpu_s) AS export_cpu
  FROM runs
  LEFT JOIN perf p ON p.run_id = runs.run_id
  LEFT JOIN res r ON r.run_id = runs.run_id
  LEFT JOIN tr t ON t.run_id = runs.run_id
  GROUP BY runs.scenario_key, runs.variant_key
),
baseline AS (
  SELECT scenario_key, avg(rps) AS rps, avg(p95) AS p95,
         avg(cpu_med) AS cpu_med, avg(ram_med) AS ram_med
  FROM base WHERE variant_key = 'off-default' GROUP BY scenario_key
)
SELECT base.scenario_key AS "сценарий",
       base.variant_key AS "конфигурация",
       base.runs_cnt AS "прогонов",
       base.run_ids AS "run_id",
       base.cpu AS "CPU", base.ram AS "RAM MB",
       base.coroutines AS "корутины", base.heap AS "heap MB",
       base.threads AS "потоки",
       COALESCE(base.smoke_dur, '—') AS "smoke",
       COALESCE(base.ramp_dur, '—') AS "ramp шаг",
       COALESCE(base.stress_dur, '—') AS "stress overload",
       COALESCE(base.soak_dur, '—') AS "soak",
       base.error_rate AS "цель ошибок",
       round(base.rps::numeric, 1) AS "RPS средний",
       round(base.p95::numeric, 1) AS "p95 средний, мс",
       round(base.fail_pct::numeric, 2) AS "отказы, %",
       round(base.cpu_med::numeric, 2) AS "CPU API med, %",
       round(base.ram_med::numeric, 1) AS "RAM API med, MB",
       round(base.spans::numeric, 0) AS "спанов среднее",
       round(base.export_cpu::numeric, 3) AS "CPU экспорта, с",
       round((base.rps - b.rps)::numeric, 1) AS "ΔRPS к off-default",
       round((base.p95 - b.p95)::numeric, 1) AS "Δp95 к off-default, мс",
       round((base.cpu_med - b.cpu_med)::numeric, 2) AS "ΔCPU к off-default, %",
       round((base.ram_med - b.ram_med)::numeric, 1) AS "ΔRAM к off-default, MB"
FROM base
LEFT JOIN baseline b ON b.scenario_key = base.scenario_key
ORDER BY CASE base.scenario_key
           WHEN 'smoke' THEN 1 WHEN 'ramp' THEN 2 WHEN 'stress' THEN 3
           WHEN 'soak' THEN 4 WHEN 'soak-10pct' THEN 5 WHEN 'soak-20pct' THEN 6
           ELSE 7 END, base.variant_key
"""

COUNT_SQL = f"""
{ALL_RUNS}
SELECT count(*)::int FROM runs
"""

TRACE_COUNT_SQL = f"""
{ALL_RUNS}
SELECT count(*) FILTER (WHERE COALESCE(runs.config->'lr6'->>'tracing_enabled','false') = 'true')::int
FROM runs
"""

COUNT_FINAL_SQL = f"""
SELECT count(*)::int FROM lt_runs r WHERE {SERIES_FILTER}
"""

MEDIAN_P95_SQL = f"""
{ALL_RUNS}, {PERF}
SELECT round(percentile_cont(0.5) WITHIN GROUP (ORDER BY p.p95_ms)::numeric, 1) FROM perf p
WHERE p.run_id IN (SELECT run_id FROM runs)
"""

# --------------------------- сравнение конфигураций ------------------------
COMPARE_CPU_SQL = f"""
WITH runs AS (
  SELECT r.run_id, r.started_at, {VARIANT_KEY} AS variant_key
  FROM lt_runs r WHERE {FILTERS}
)
SELECT runs.started_at AS "time",
       runs.variant_key AS "конфигурация",
       round(avg(x.cpu_median)::numeric, 2) AS "CPU API med, %"
FROM runs
JOIN lt_resources x ON x.run_id = runs.run_id AND x.component = 'api'
WHERE ('$mode' <> 'detail' OR runs.run_id = {RUN}) AND $__timeFilter(runs.started_at)
GROUP BY 1, 2 ORDER BY 1
"""

COMPARE_RAM_SQL = f"""
WITH runs AS (
  SELECT r.run_id, r.started_at, {VARIANT_KEY} AS variant_key
  FROM lt_runs r WHERE {FILTERS}
)
SELECT runs.started_at AS "time",
       runs.variant_key AS "конфигурация",
       round(avg(x.ram_median / 1000000.0)::numeric, 1) AS "RAM API med, MB"
FROM runs
JOIN lt_resources x ON x.run_id = runs.run_id AND x.component = 'api'
WHERE ('$mode' <> 'detail' OR runs.run_id = {RUN}) AND $__timeFilter(runs.started_at)
GROUP BY 1, 2 ORDER BY 1
"""

COMPARE_PERF_SQL = f"""
WITH runs AS (
  SELECT r.run_id, r.started_at, {VARIANT_KEY} AS variant_key
  FROM lt_runs r WHERE {FILTERS}
), agg AS (
  SELECT s.run_id,
         sum(s.requests) / NULLIF(sum(s.duration_s), 0) AS rps,
         max(s.p95_ms) AS p95_ms,
         sum(s.errors_unexpected)::double precision
           / NULLIF(sum(s.requests), 0) * 100 AS fail_pct
  FROM lt_scenario_summary s
  WHERE s.scope = 'overall' AND s.operation = 'all' GROUP BY s.run_id
)
SELECT runs.started_at AS "time",
       runs.variant_key AS "конфигурация",
       round(avg(a.rps)::numeric, 1) AS "RPS",
       round(max(a.p95_ms)::numeric, 1) AS "p95, мс",
       round(avg(a.fail_pct)::numeric, 2) AS "отказы, %"
FROM runs JOIN agg a ON a.run_id = runs.run_id
WHERE ('$mode' <> 'detail' OR runs.run_id = {RUN}) AND $__timeFilter(runs.started_at)
GROUP BY 1, 2 ORDER BY 1
"""

COMPARE_TRACE_SQL = f"""
WITH runs AS (
  SELECT r.run_id, r.started_at, {VARIANT_KEY} AS variant_key
  FROM lt_runs r WHERE {FILTERS}
), agg AS (
  SELECT run_id,
         max(tracing_spans_total) AS spans,
         max(tracing_export_cpu_seconds) AS cpu_s,
         max(tracing_export_allocated_bytes) AS alloc_b,
         max(tracing_export_bytes) AS out_b
  FROM lt_app_samples GROUP BY run_id
)
SELECT runs.started_at AS "time",
       runs.variant_key AS "конфигурация",
       a.spans::bigint AS "спанов",
       round(a.cpu_s::numeric, 3) AS "CPU экспорта, с",
       round((a.alloc_b / 1000000.0)::numeric, 1) AS "выделено, MB",
       round((a.out_b / 1000000.0)::numeric, 1) AS "записано, MB",
       round((a.cpu_s * 1000.0 / NULLIF(a.spans, 0))::numeric, 4) AS "CPU мс/спан",
       round((a.alloc_b / NULLIF(a.spans, 0))::numeric, 1) AS "байт/спан"
FROM runs JOIN agg a ON a.run_id = runs.run_id
WHERE ('$mode' <> 'detail' OR runs.run_id = {RUN}) AND $__timeFilter(runs.started_at)
GROUP BY 1, 2, a.spans, a.cpu_s, a.alloc_b, a.out_b ORDER BY 1
"""

COMPARE_MON_SQL = f"""
WITH runs AS (
  SELECT r.run_id, r.started_at, {VARIANT_KEY} AS variant_key
  FROM lt_runs r WHERE {FILTERS}
), agg AS (
  SELECT run_id, container, avg(cpu_mean) AS cpu, avg(ram_mean_mib * 1.048576) AS ram
  FROM lt_lr6_monitoring_summary GROUP BY run_id, container
)
SELECT runs.started_at AS "time",
       agg.container AS "контейнер",
       runs.variant_key AS "конфигурация",
       round(avg(agg.cpu)::numeric, 3) AS "CPU мониторинга, %",
       round(avg(agg.ram)::numeric, 1) AS "RAM мониторинга, MB"
FROM runs JOIN agg ON agg.run_id = runs.run_id
WHERE ('$mode' <> 'detail' OR runs.run_id = {RUN}) AND $__timeFilter(runs.started_at)
GROUP BY 1, 2, 3 ORDER BY 1
"""

# --------------------------- детали прогона --------------------------------
# Панели деталей НЕ скрываются режимом: они заполнены в любом режиме.
#   compare — детали самого свежего прогона выборки (RUN без $run);
#   detail  — детали выбранного «Прогон»;
#   all     — все прогоны выборки, ряд на каждый run_id.
def detail_scope(alias):
    return f"(('$mode' = 'all' AND {alias}.run_id IN {RUN_SET}) OR {alias}.run_id = {RUN})"


DETAIL_VU_RPS_SQL = f"""
SELECT t.bucket_ts AS "time",
       t.run_id AS "прогон",
       round(sum(t.rps)::numeric, 2) AS "RPS",
       round(avg(t.vus)::numeric, 1) AS "VU"
FROM lt_timeseries t
WHERE {detail_scope('t')} AND $__timeFilter(t.bucket_ts) AND t.operation = 'all'
GROUP BY 1, 2 ORDER BY 1
"""

DETAIL_LATENCY_SQL = f"""
SELECT t.bucket_ts AS "time",
       t.run_id AS "прогон",
       round(max(t.p50_ms)::numeric, 1) AS "p50, мс",
       round(max(t.p95_ms)::numeric, 1) AS "p95, мс",
       round(max(t.p99_ms)::numeric, 1) AS "p99, мс"
FROM lt_timeseries t
WHERE {detail_scope('t')} AND $__timeFilter(t.bucket_ts) AND t.operation = 'all'
GROUP BY 1, 2 ORDER BY 1
"""

DETAIL_ERRORS_SQL = f"""
SELECT t.bucket_ts AS "time",
       t.run_id AS "прогон",
       sum(t.errors_unexpected)::bigint AS "отказы 5xx/окно",
       sum(t.errors_injected)::bigint AS "инъекции 4xx/окно",
       sum(t.errors_business)::bigint AS "бизнес 4xx/окно"
FROM lt_timeseries t
WHERE {detail_scope('t')} AND $__timeFilter(t.bucket_ts) AND t.operation = 'all'
GROUP BY 1, 2 ORDER BY 1
"""

DETAIL_RESOURCE_SQL = f"""
SELECT s.ts AS "time",
       s.run_id AS "прогон",
       round(max(s.cpu_pct) FILTER (WHERE s.component = 'api')::numeric, 2) AS "CPU API, %",
       round((max(s.ram_bytes) FILTER (WHERE s.component = 'api') / 1000000.0)::numeric, 1)
         AS "RAM API, MB"
FROM lt_resource_samples s
WHERE {detail_scope('s')} AND $__timeFilter(s.ts)
GROUP BY 1, 2 ORDER BY 1
"""

DETAIL_TRACE_SQL = f"""
SELECT a.ts AS "time",
       a.run_id AS "прогон",
       max(a.tracing_spans_total)::bigint AS "спанов накоплено",
       round(max(a.tracing_export_cpu_seconds)::numeric, 3) AS "CPU экспорта, с накоплено",
       round((max(a.tracing_export_allocated_bytes) / 1000000.0)::numeric, 1)
         AS "выделено экспортом, MB",
       round((max(a.tracing_export_bytes) / 1000000.0)::numeric, 1)
         AS "записано, MB"
FROM lt_app_samples a
WHERE {detail_scope('a')} AND $__timeFilter(a.ts)
GROUP BY 1, 2 ORDER BY 1
"""

DETAIL_MON_SQL = f"""
SELECT m.ts AS "time",
       m.run_id AS "прогон",
       m.container AS "контейнер",
       round(m.cpu_percent::numeric, 3) AS "CPU, %",
       round((m.ram_bytes / 1000000.0)::numeric, 1) AS "RAM, MB"
FROM lt_lr6_monitoring_samples m
WHERE {detail_scope('m')} AND $__timeFilter(m.ts)
ORDER BY 1
"""

DETAIL_PHASES_SQL = f"""
WITH meta AS (
  SELECT scenario, config FROM lt_runs WHERE run_id = {RUN}
),
ramp_rows AS (
  SELECT c.target_vus::double precision AS ord,
         'ступень ' || c.target_vus || ' VU' AS "ступень / фаза",
         c.requests::bigint AS "запросов", round(c.rps::numeric, 1) AS "RPS",
         round(c.p95_ms::numeric, 1) AS "p95, мс", round(c.p99_ms::numeric, 1) AS "p99, мс",
         round(c.unexpected_error_rate_pct::numeric, 2) AS "отказы, %",
         CASE WHEN c.stable THEN 'да' ELSE 'нет' END AS "стабильно"
  FROM lt_ramp_curve c
  WHERE c.run_id = {RUN}
    AND (SELECT scenario FROM meta) = 'ramp'
),
phase_rows AS (
  SELECT EXTRACT(EPOCH FROM p.started_at) AS ord,
         p.phase AS "ступень / фаза",
         p.requests::bigint AS "запросов", round(p.rps::numeric, 1) AS "RPS",
         round(p.p95_ms::numeric, 1) AS "p95, мс", round(p.p99_ms::numeric, 1) AS "p99, мс",
         round(p.unexpected_error_rate_pct::numeric, 2) AS "отказы, %",
         COALESCE(round(p.recovery_s::numeric, 1)::text, '—') AS "стабильно"
  FROM lt_phases p
  WHERE p.run_id = {RUN}
    AND (SELECT scenario FROM meta) <> 'ramp'
), rows AS (
  SELECT * FROM ramp_rows UNION ALL SELECT * FROM phase_rows
)
SELECT "ступень / фаза", "запросов", "RPS", "p95, мс", "p99, мс", "отказы, %", "стабильно"
FROM rows ORDER BY ord
"""

DETAIL_CONFIG_SQL = f"""
SELECT 'lr6.' || e.key AS "параметр", e.value AS "значение"
FROM lt_runs r, LATERAL jsonb_each_text(COALESCE(r.config->'lr6', '{{}}'::jsonb)) e
WHERE r.run_id = {RUN}
UNION ALL
SELECT k.key AS "параметр",
       CASE WHEN k.key IN ('api_ram_mb','api_heap_mb','api_xms_mb')
            AND k.value ~ '^[0-9]+$'
            THEN round(k.value::numeric * 1.048576, 1)::text || ' MB'
            ELSE k.value END AS "значение"
FROM lt_runs r, LATERAL jsonb_each_text(r.config) k
WHERE r.run_id = {RUN} AND k.key <> 'lr6'
ORDER BY 1
"""

DETAIL_OPS_SQL = f"""
SELECT s.operation AS "операция",
       sum(s.requests)::bigint AS "запросов",
       round((sum(s.requests) / NULLIF(sum(s.duration_s), 0))::numeric, 1) AS "RPS",
       round(max(s.p50_ms)::numeric, 1) AS "p50, мс",
       round(max(s.p95_ms)::numeric, 1) AS "p95, мс",
       round(max(s.p99_ms)::numeric, 1) AS "p99, мс",
       round((sum(s.errors_unexpected)::double precision
              / NULLIF(sum(s.requests), 0) * 100)::numeric, 2) AS "отказы, %"
FROM lt_scenario_summary s
WHERE s.run_id = {RUN} AND s.scope = 'operation'
GROUP BY s.operation ORDER BY max(s.p95_ms) DESC
"""

TEXT = f"""## ЛР6 — трассировка и логирование: сравнение ресурсов

**Единицы памяти:** MB = 1 000 000 байт. Исходные данные в PostgreSQL не меняются.

**Тесты перезапускать не нужно:** здесь отображаются импортированные в PostgreSQL
прогоны, включая незавершённые серии; будущие прогоны попадают сюда автоматически
через `scripts/import-loadtest-to-db.sh` и `scripts/import-lr6-monitoring.py`.

### Переключатели сверху

| Переключатель | Что делает |
|---|---|
| **Серия** | `__latest__` — последняя доступная серия (включая неполную); `lr6-final (legacy)` — старые результаты; отдельные серии не смешиваются. |
| **Режим графиков** | `compare` — сравнение 4 конфигураций (детали внизу — по самому свежему прогону); `detail` — всё по выбранному «Прогон»; `all` — все прогоны выборки на одной оси, ряд на каждый `run_id` |
| **Сценарий** | Все **6 сценариев ЛР6**: smoke, ramp, stress, soak, soak-10pct, soak-20pct (в БД 10%/20% хранятся как `soak-errors`, здесь разведены по `config.profile`); `*` — все |
| **Конфигурация** | off-default, on-default, off-extended, on-extended — трассировка вкл/выкл × логирование default/extended; `*` — все |
| **Прогон** | конкретный `run_id`; в режиме `detail` переключает все графики, в `compare`/`all` источник — вся выборка |

### Что где смотреть

- **Все прогоны ЛР6** и **Матрица 6×4** — конфигурации, метрики и явные
  дельты `ΔRPS / Δp95 / ΔCPU / ΔRAM` относительно `off-default` того же сценария.
- **Сравнение конфигураций** — CPU, RAM, RPS, p95, отказы, счётчики трассировки и
  ресурсы мониторинга (Prometheus/Grafana/exporter/PostgreSQL) по 4 вариантам.
- **Внизу на всех режимах** — показательные графики из ЛР4 (VU/RPS, задержки,
  ошибки, ресурсы), ступени ramp или фазы stress/soak, операции, полный config и
  ресурсы мониторинга. В `all` они рисуют все прогоны сразу.

**Важно:** неполная серия не является итоговой матрицей. Старые результаты (legacy) получены по прежней методике. Для прогонов с трассировкой `CPU экспорта` и `выделено экспортом` —
это ресурсы непосредственно операций трассировки (`ThreadMXBean`). У прогонов
`off-*` эти счётчики нулевые — это и есть точка отсчёта для сравнения. Ресурсы
мониторинга изолированы на отдельных ядрах (cpuset 10/11) и не смешиваются с
CPU API.

Ссылки: [ЛР4 auth](/d/loadtest-lr4-auth) · [ЛР4 public](/d/loadtest-lr4-public) ·
[ЛР3](/d/benchmark-lr3) ·
[ Markdown-отчёт ЛР6](https://github.com/Snowkey505/viday/blob/main/vidayapi/docs/lr6-results/report.md)
"""


def build_panels():
    panels = []
    pid = 1
    y = 0

    panels.append(row(pid, "ЛР6: режим графиков, сценарий и конфигурация", y))
    pid += 1
    y += 1
    panels.append(text_panel(pid, "Как читать дашборд", TEXT, {"h": 9, "w": 24, "x": 0, "y": y}))
    pid += 1
    y += 9

    panels.append(row(pid, "Ключевые показатели выбранной выборки", y))
    pid += 1
    y += 1
    for i, (title, sql, unit) in enumerate([
        ("Прогонов в выборке", COUNT_SQL, "short"),
        ("Прогонов в серии (цель 24)", COUNT_FINAL_SQL, "short"),
        ("С трассировкой", TRACE_COUNT_SQL, "short"),
        ("Медиана p95, мс", MEDIAN_P95_SQL, "ms"),
    ]):
        panels.append(stat(pid, title, sql, {"h": 4, "w": 6, "x": i * 6, "y": y}, unit, 1))
        pid += 1
    y += 4

    panels.append(row(pid, "Все прогоны и матрица сценариев (всегда доступны)", y))
    pid += 1
    y += 1
    panels.append(table(pid, "Все прогоны ЛР6: 6 сценариев × 4 конфигурации", ALL_RUNS_TABLE_SQL,
                        y, h=13, w=24))
    pid += 1
    y += 13
    panels.append(table(pid, "Матрица 6×4: конфигурации и результаты по сценариям", MATRIX_SQL,
                        y, h=11, w=24))
    pid += 1
    y += 11

    panels.append(row(pid, "Режим «Сравнение конфигураций»: 4 варианта на одной оси", y))
    pid += 1
    y += 1
    panels.append(timeseries(pid, "CPU API: median по конфигурациям", COMPARE_CPU_SQL,
                             {"h": 8, "w": 12, "x": 0, "y": y}, "percent", "%"))
    pid += 1
    panels.append(timeseries(pid, "RAM API: median по конфигурациям", COMPARE_RAM_SQL,
                             {"h": 8, "w": 12, "x": 12, "y": y}, "suffix: MB", "MB"))
    pid += 1
    y += 8
    panels.append(timeseries(pid, "RPS и p95 по конфигурациям", COMPARE_PERF_SQL,
                             {"h": 8, "w": 12, "x": 0, "y": y}, "short", ""))
    pid += 1
    panels.append(timeseries(pid, "Счётчики трассировки: спаны, CPU, память", COMPARE_TRACE_SQL,
                             {"h": 8, "w": 12, "x": 12, "y": y}, "short", ""))
    pid += 1
    y += 8
    panels.append(timeseries(pid, "Ресурсы средств мониторинга по конфигурациям", COMPARE_MON_SQL,
                             {"h": 8, "w": 24, "x": 0, "y": y}, "short", "% / MB"))
    pid += 1
    y += 8

    panels.append(row(pid, "Показательные графики ЛР4: detail — выбранный прогон, all — все прогоны", y))
    pid += 1
    y += 1
    panels.append(timeseries(pid, "VU и RPS во времени", DETAIL_VU_RPS_SQL,
                             {"h": 8, "w": 12, "x": 0, "y": y}, "reqps", "RPS / VU"))
    pid += 1
    panels.append(timeseries(pid, "Перцентили p50/p95/p99 во времени", DETAIL_LATENCY_SQL,
                             {"h": 8, "w": 12, "x": 12, "y": y}, "ms", "мс", log=True))
    pid += 1
    y += 8
    panels.append(timeseries(pid, "Отказы, инъекции и бизнес-4xx", DETAIL_ERRORS_SQL,
                             {"h": 7, "w": 8, "x": 0, "y": y}, "short", ""))
    pid += 1
    panels.append(timeseries(pid, "CPU и RAM API", DETAIL_RESOURCE_SQL,
                             {"h": 7, "w": 8, "x": 8, "y": y}, "short", "% / MB"))
    pid += 1
    panels.append(timeseries(pid, "Трассировка: накопленные спаны и ресурсы экспорта", DETAIL_TRACE_SQL,
                             {"h": 7, "w": 8, "x": 16, "y": y}, "short", ""))
    pid += 1
    y += 7
    panels.append(table(pid, "Ступени ramp или фазы stress/soak", DETAIL_PHASES_SQL,
                        y, h=8, w=12))
    pid += 1
    panels.append(table(pid, "Операции выбранного прогона", DETAIL_OPS_SQL,
                        y, h=8, w=12, x=12))
    pid += 1
    y += 8
    panels.append(table(pid, "Полная конфигурация прогона (включая lr6.*)", DETAIL_CONFIG_SQL,
                        y, h=10, w=12))
    pid += 1
    panels.append(timeseries(pid, "Ресурсы мониторинга за прогон", DETAIL_MON_SQL,
                             {"h": 10, "w": 12, "x": 12, "y": y}, "short", "% / MB"))
    pid += 1
    y += 10

    # Mixed CPU/memory panels must not format memory as percent. Fixed decimal MB
    # suffix: SQL already converted the values; Grafana must not rescale them.
    for p in panels:
        if p.get("type") == "timeseries":
            p["fieldConfig"]["overrides"].extend([
                {"matcher": {"id": "byRegexp", "options": "/MB$/"},
                 "properties": [{"id": "unit", "value": "suffix: MB"}]},
                {"matcher": {"id": "byRegexp", "options": "/%$/"},
                 "properties": [{"id": "unit", "value": "percent"}]},
            ])
    return panels


def main():
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    out = os.path.join(root, "docker", "grafana", "provisioning", "dashboards", "lr6.json")
    os.makedirs(os.path.dirname(out), exist_ok=True)

    dashboard = {
        "id": None, "uid": DASH_UID,
        "title": "ЛР6: трассировка и логирование — выбор серии (6 × 4)",
        "tags": ["lr6", "tracing", "opentelemetry", "loadtest", "grafana"],
        "timezone": "browser", "editable": True, "graphTooltip": 1,
        "schemaVersion": 39, "refresh": "1m",
        # Архив прогонов ЛР6: без клика по «Весь архив» видны все 24 прогона.
        "time": {"from": "now-90d", "to": "now"},
        "timepicker": {"hidden": False},
        "templating": {"list": [
            {
                "type": "custom", "name": "mode", "label": "Режим графиков",
                # text == value намеренно: Grafana 11 при импорте из JSON может
                # подставлять в SQL текст option вместо значения. Одинаковые
                # строки делают подстановку однозначной.
                "query": "compare : compare, detail : detail, all : all",
                "current": {"selected": True, "text": "compare", "value": "compare"},
                "options": [
                    {"selected": True, "text": "compare", "value": "compare"},
                    {"selected": False, "text": "detail", "value": "detail"},
                    {"selected": False, "text": "all", "value": "all"},
                ],
                "includeAll": False, "multi": False, "hide": 0, "sort": 0,
                "description": "compare — сравнение 4 конфигураций; detail — графики ЛР4 для одного прогона; all — все прогоны",
            },
            # custom, а не query-переменная: «Все сценарии» должно подставляться
            # буквальным '*'. У query-переменной includeAll Grafana подставляет
            # регулярку `.*`, из-за чего все панели становились пустыми.
            {
                "type": "custom", "name": "scenario", "label": "Сценарий",
                "query": ("* : *, smoke : smoke, ramp : ramp, "
                          "stress : stress, soak : soak, "
                          "soak-10pct : soak-10pct, soak-20pct : soak-20pct"),
                "current": {"selected": True, "text": "*", "value": "*"},
                "options": [
                    {"selected": True, "text": "*", "value": "*"},
                    {"selected": False, "text": "smoke", "value": "smoke"},
                    {"selected": False, "text": "ramp", "value": "ramp"},
                    {"selected": False, "text": "stress", "value": "stress"},
                    {"selected": False, "text": "soak", "value": "soak"},
                    {"selected": False, "text": "soak-10pct", "value": "soak-10pct"},
                    {"selected": False, "text": "soak-20pct", "value": "soak-20pct"},
                ],
                "includeAll": False, "multi": False, "hide": 0, "sort": 0,
                "description": "6 сценариев ЛР6; soak-10pct/20pct разведены по config.profile",
            },
            {
                "type": "custom", "name": "variant", "label": "Конфигурация",
                "query": ("* : *, off-default : off-default, on-default : on-default, "
                          "off-extended : off-extended, on-extended : on-extended"),
                "current": {"selected": True, "text": "*", "value": "*"},
                "options": [
                    {"selected": True, "text": "*", "value": "*"},
                    {"selected": False, "text": "off-default", "value": "off-default"},
                    {"selected": False, "text": "on-default", "value": "on-default"},
                    {"selected": False, "text": "off-extended", "value": "off-extended"},
                    {"selected": False, "text": "on-extended", "value": "on-extended"},
                ],
                "includeAll": False, "multi": False, "hide": 0, "sort": 0,
                "description": "Трассировка вкл/выкл × логирование default/extended",
            },
            query_var("series", "Серия", f"""
SELECT series AS "__value", series AS "__text"
FROM (SELECT '__latest__'::text AS series, NULL::timestamptz AS latest, 0 AS priority
      UNION ALL SELECT series, latest, 1 FROM ({SERIES_LIST}) s) choices
ORDER BY priority, latest DESC, series DESC
""", description="__latest__ — последняя доступная серия; старые и новые серии не смешиваются", refresh=2),
            query_var("run", "Прогон", f"""
SELECT run_id AS "__value", run_id AS "__text"
FROM (SELECT '__auto__'::text AS run_id, NULL::timestamptz AS started_at, 0 AS priority
      UNION ALL SELECT r.run_id, r.started_at, 1 FROM lt_runs r WHERE {FILTERS}) choices
ORDER BY priority, started_at DESC, run_id DESC
""", description="__auto__ — последний подходящий прогон; явный выбор работает в detail", refresh=2),
        ]},
        "annotations": {"list": []},
        "links": [
            {"title": "ЛР4 auth", "url": "/d/loadtest-lr4-auth", "type": "link",
             "icon": "dashboard", "targetBlank": False, "includeVars": False},
            {"title": "ЛР4 public", "url": "/d/loadtest-lr4-public", "type": "link",
             "icon": "dashboard", "targetBlank": False, "includeVars": False},
            {"title": "ЛР3", "url": "/d/benchmark-lr3", "type": "link",
             "icon": "external link", "targetBlank": False, "includeVars": False},
        ],
        "panels": build_panels(),
    }

    # Safe PostgreSQL interpolation for arbitrary run IDs (including quotes).
    def interpolate(sql):
        for name in ("mode", "scenario", "variant", "series", "run"):
            sql = sql.replace("'$" + name + "'", "${" + name + ":sqlstring}")
        return sql
    for variable in dashboard["templating"]["list"]:
        if variable["type"] == "query":
            variable["query"] = interpolate(variable["query"])
            variable["definition"] = variable["query"]
            initial = "__latest__" if variable["name"] == "series" else "__auto__"
            variable["current"] = {"selected": True, "text": initial, "value": initial}
    for panel in dashboard["panels"]:
        for target in panel.get("targets", []):
            target["rawSql"] = interpolate(target["rawSql"])
    payload = {"dashboard": dashboard, "overwrite": True, "inputs": [], "folderId": 0}
    with open(out, "w", encoding="utf-8") as fh:
        json.dump(payload, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    print(f"OK: {out} ({len(dashboard['panels'])} панелей)")


def query_var(name, label, sql, include_all=False, all_value="all", description="", refresh=2):
    var = {
        "type": "query", "name": name, "label": label,
        "description": description, "datasource": PG,
        "query": sql.strip(), "definition": sql.strip(),
        "refresh": refresh, "sort": 0, "multi": False,
        "includeAll": include_all, "current": {}, "options": [],
        "skipUrlSync": False, "hide": 0,
    }
    if include_all:
        var["allValue"] = all_value
        var["current"] = {"selected": True, "text": "All", "value": all_value}
    return var


if __name__ == "__main__":
    main()
