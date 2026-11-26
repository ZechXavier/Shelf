-- Shelf / ColorOS: run locally in Perfetto UI (Query) or Trace Processor.
-- Output contains only aggregate counts, no layer, PID, application list, or raw timestamps.
-- Offsets are from trace start. Use a narrow action window, not a session-wide average.
-- Optional verified Perfetto UPIDs (not Android PIDs) handle missing process names.
-- Optional layer_like narrows Launcher to its main window and excludes auxiliary surfaces.
-- Expected-end delta is not a dropped-frame rate. Use the separate platform jank flags.
WITH
params(start_ms, end_ms, launcher_upid, sf_upid, layer_like) AS (VALUES (0.0, NULL, NULL, NULL, NULL)),
window_bounds AS (
  SELECT trace_start() + CAST(start_ms * 1000000 AS INT) AS lo,
    COALESCE(trace_start() + CAST(end_ms * 1000000 AS INT), trace_end()) AS hi
  FROM params
),
launcher_actual AS (
  SELECT f.upid, f.surface_frame_token AS token, f.display_frame_token AS display_token,
    f.ts, f.dur, f.on_time_finish, f.present_type, f.prediction_type, f.jank_type
  FROM actual_frame_timeline_slice f
  JOIN process p USING (upid)
  CROSS JOIN window_bounds b
  CROSS JOIN params k
  WHERE ((k.launcher_upid IS NULL AND p.name = 'com.android.launcher') OR f.upid = k.launcher_upid)
    AND (k.layer_like IS NULL OR f.layer_name LIKE k.layer_like) AND f.surface_frame_token > 0
    AND f.ts >= b.lo AND f.ts < b.hi
),
launcher_displays AS (
  SELECT DISTINCT display_token FROM launcher_actual WHERE display_token > 0
),
actual AS (
  SELECT 'Launcher' AS scope, upid, token, ts, dur,
    on_time_finish, present_type, prediction_type, jank_type
  FROM launcher_actual
  UNION ALL
  SELECT 'SurfaceFlinger (Launcher-linked)', f.upid, f.display_frame_token,
    f.ts, f.dur, f.on_time_finish, f.present_type, f.prediction_type, f.jank_type
  FROM actual_frame_timeline_slice f JOIN process p USING (upid)
  JOIN launcher_displays d ON d.display_token = f.display_frame_token
  CROSS JOIN params k
  WHERE (CASE WHEN k.sf_upid IS NULL THEN p.name = 'surfaceflinger' OR p.name LIKE '%/surfaceflinger' ELSE f.upid = k.sf_upid END)
    AND COALESCE(f.surface_frame_token, 0) = 0
),
expected AS (
  SELECT 'Launcher' AS scope, f.upid, f.surface_frame_token AS token, MAX(f.ts + f.dur) AS deadline
  FROM expected_frame_timeline_slice f JOIN process p USING (upid)
  CROSS JOIN params k
  WHERE ((k.launcher_upid IS NULL AND p.name = 'com.android.launcher') OR f.upid = k.launcher_upid)
    AND (k.layer_like IS NULL OR f.layer_name IS NULL OR f.layer_name LIKE k.layer_like)
    AND f.surface_frame_token > 0 AND f.dur >= 0
  GROUP BY f.upid, f.surface_frame_token
  UNION ALL
  SELECT 'SurfaceFlinger (Launcher-linked)', f.upid, f.display_frame_token, MAX(f.ts + f.dur)
  FROM expected_frame_timeline_slice f JOIN process p USING (upid)
  JOIN launcher_displays d ON d.display_token = f.display_frame_token
  CROSS JOIN params k
  WHERE (CASE WHEN k.sf_upid IS NULL THEN p.name = 'surfaceflinger' OR p.name LIKE '%/surfaceflinger' ELSE f.upid = k.sf_upid END)
    AND COALESCE(f.surface_frame_token, 0) = 0 AND f.dur >= 0
  GROUP BY f.upid, f.display_frame_token
),
normalized AS (
  SELECT a.*, e.deadline,
    LOWER(REPLACE(REPLACE(COALESCE(a.jank_type, ''), ' ', ''), '_', '')) AS jank_code,
    LOWER(COALESCE(a.present_type, '')) AS present_code,
    a.dur >= 0 AND e.deadline IS NOT NULL
      AND LOWER(COALESCE(a.prediction_type, '')) NOT LIKE '%expired%' AS deadline_eligible
  FROM actual a LEFT JOIN expected e USING (scope, upid, token)
),
frames AS (
  -- A Launcher frame token can appear on multiple layers. OR flags only within one process/token.
  SELECT scope, upid, token,
    MAX(deadline_eligible) AS paired,
    MAX(CASE WHEN deadline_eligible THEN (ts + dur - deadline) / 1e6 END) AS deadline_delta_ms,
    MAX(CASE WHEN deadline_eligible THEN ts + dur > deadline END) AS overdue,
    MAX(CASE WHEN deadline_eligible AND on_time_finish IN (0, 1) THEN on_time_finish = 0 END) AS missed_finish,
    MAX(jank_code LIKE '%appdeadlinemissed%') AS app_jank,
    MAX(jank_code LIKE '%surfaceflingercpudeadlinemissed%') AS sf_cpu_jank,
    MAX(jank_code LIKE '%surfaceflingergpudeadlinemissed%') AS sf_gpu_jank,
    MAX(jank_code LIKE '%displayhal%') AS display_jank,
    MAX(jank_code LIKE '%bufferstuffing%' OR jank_code LIKE '%surfaceflingerstuffing%') AS buffering,
    MAX(present_code LIKE '%late%') AS late_present,
    MAX(present_code LIKE '%drop%') AS dropped
  FROM normalized GROUP BY scope, upid, token
),
ranked AS (
  SELECT scope, deadline_delta_ms,
    ROW_NUMBER() OVER (PARTITION BY scope ORDER BY deadline_delta_ms) AS rn,
    COUNT(*) OVER (PARTITION BY scope) AS n
  FROM frames WHERE paired = 1
),
scopes(scope) AS (VALUES ('Launcher'), ('SurfaceFlinger (Launcher-linked)'))
SELECT s.scope,
  COUNT(f.token) AS observed_frames,
  COALESCE(SUM(f.paired), 0) AS paired_frames,
  COUNT(f.token) - COALESCE(SUM(f.paired), 0) AS unpaired_or_expired,
  SUM(f.overdue) AS past_expected_end,
  ROUND(100.0 * SUM(f.overdue) / NULLIF(SUM(f.paired), 0), 2) AS past_expected_end_pct,
  SUM(f.missed_finish) AS oem_missed_finish,
  SUM(f.app_jank) AS app_deadline_jank,
  SUM(f.sf_cpu_jank) AS sf_cpu_deadline_jank,
  SUM(f.sf_gpu_jank) AS sf_gpu_deadline_jank,
  SUM(f.display_jank) AS display_hal_jank,
  SUM(f.late_present) AS late_present,
  SUM(f.dropped) AS dropped,
  SUM(f.buffering) AS buffer_stuffing,
  ROUND((SELECT deadline_delta_ms FROM ranked r
    WHERE r.scope = s.scope AND rn = (95 * n + 99) / 100), 2) AS p95_expected_end_delta_ms
FROM scopes s LEFT JOIN frames f USING (scope)
GROUP BY s.scope ORDER BY s.scope;
