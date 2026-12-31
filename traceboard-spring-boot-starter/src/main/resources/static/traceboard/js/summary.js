import { $, fmtBytes, fmtTime12, fmtUptime } from "./format.js";

function statusPillClass(status) {
  const code = String(status || "UNKNOWN").toUpperCase();
  if (code === "UP") return "pill pill-UP";
  if (code === "DEGRADED") return "pill pill-DEGRADED";
  if (code === "DOWN" || code === "OUT_OF_SERVICE") return "pill pill-DOWN";
  return "pill pill-UNKNOWN";
}

function buildHealthTooltip(s) {
  const src = s.healthSource || "builtin";
  const checks = s.healthChecks && typeof s.healthChecks === "object" ? s.healthChecks : null;
  if (!checks || !Object.keys(checks).length) {
    return `Health source: ${src}`;
  }
  const parts = Object.entries(checks).map(([k, v]) => `${k}=${v}`);
  return `Health (${src}): ${parts.join(", ")}`;
}

export function renderSummary(s) {
  const statusEl = $("kpiStatus");
  const statusCode = String(s.status || "UNKNOWN").toUpperCase();
  statusEl.textContent = statusCode;
  statusEl.className = statusPillClass(statusCode);
  statusEl.title = buildHealthTooltip(s);

  $("kpiUptime").textContent = fmtUptime(s.uptimeSeconds);
  $("kpiJava").textContent = s.javaVersion || "-";
  $("kpiCores").textContent = String(s.cpuCores ?? "-");
  $("kpiUpdated").textContent = fmtTime12(new Date());

  const profiles = Array.isArray(s.activeProfiles) && s.activeProfiles.length
    ? s.activeProfiles.join(", ")
    : "default";
  const appLabel = s.appName ? s.appName + " / " + profiles : profiles;
  $("profileBadge").textContent = appLabel;
  $("sourceBadge").textContent = s.logSource || "none";
  $("archiveCount").textContent = String(s.archiveCount ?? 0);

  const heapPct = Number(s.heapUsedPercent || 0);
  $("kpiHeapUsed").textContent = fmtBytes(s.heapUsedBytes);
  $("kpiHeapMax").textContent = fmtBytes(s.heapMaxBytes);
  $("kpiHeapPct").textContent = `${heapPct.toFixed(1)}%`;
  const hBar = $("kpiHeapBar");
  hBar.style.width = `${Math.min(100, heapPct)}%`;
  hBar.className = heapPct >= 85 ? "err" : heapPct >= 70 ? "warn" : "";
  $("kpiNonHeap").textContent = fmtBytes(s.nonHeapUsedBytes);
  const th = s.threads || {};
  $("kpiThreads").textContent = `${th.live ?? 0}/${th.peak ?? 0}`;

  const db = s.dbPool || {};
  const dbActive = Number(db.active ?? 0);
  const dbMax = Number(db.max ?? 0);
  const dbPct = dbMax > 0 ? Math.min(100, (dbActive * 100) / dbMax) : 0;
  $("kpiDbActive").textContent = String(dbActive);
  $("kpiDbMax").textContent = String(dbMax);
  $("kpiDbIdle").textContent = String(db.idle ?? 0);
  $("kpiDbTotal").textContent = String(db.total ?? 0);
  $("kpiDbPending").textContent = String(db.pending ?? 0);
  const dbBar = $("kpiDbBar");
  dbBar.style.width = `${dbPct}%`;
  dbBar.className = (db.pending > 0 || dbPct >= 85) ? "err" : dbPct >= 65 ? "warn" : "";
  const dbBadge = $("kpiDbStatus");
  if (db.pending > 0) {
    dbBadge.textContent = "Waiting";
    dbBadge.className = "pill pill-ERROR";
  } else if (dbActive > 0) {
    dbBadge.textContent = "Active";
    dbBadge.className = "pill pill-ok";
  } else {
    dbBadge.textContent = "Idle";
    dbBadge.className = "pill pill-neutral";
  }

  const hs = s.httpStats || {};
  const httpTotalEl = $("kpiHttpTotal");
  httpTotalEl.textContent = `${hs.total ?? 0} req`;
  httpTotalEl.title = hs.sampled
    ? "Sampled from recent log entries"
    : "Live in-memory metrics since boot (zero disk I/O)";
  $("kpiP95Latency").textContent = `${hs.p95Ms ?? 0} ms`;
  $("kpiP99Latency").textContent = `${hs.p99Ms ?? 0} ms`;
  $("kpiAvgLatency").textContent = `${hs.avgDurationMs ?? 0} ms`;
  $("kpiLatencyRow").title = `P50: ${hs.p50Ms ?? 0} ms | P95: ${hs.p95Ms ?? 0} ms | P99: ${hs.p99Ms ?? 0} ms | Avg: ${hs.avgDurationMs ?? 0} ms | Max: ${hs.maxDurationMs ?? 0} ms`;
  $("kpi2xx").textContent = String(hs.requests2xx ?? 0);
  $("kpi4xx").textContent = String(hs.requests4xx ?? 0);
  $("kpi5xx").textContent = String(hs.requests5xx ?? 0);
  $("kpiSlow").textContent = String(hs.slowCount ?? 0);

  const disk = s.disk || {};
  const diskPct = Number(disk.usedPercent || 0);
  $("kpiDiskFree").textContent = fmtBytes(disk.freeBytes);
  $("kpiDiskTotal").textContent = fmtBytes(disk.totalBytes);
  $("kpiDiskPct").textContent = `${diskPct.toFixed(0)}% used`;
  const dBar = $("kpiDiskBar");
  dBar.style.width = `${Math.min(100, diskPct)}%`;
  dBar.className = diskPct >= 90 ? "err" : diskPct >= 75 ? "warn" : "";
  const ret = s.retentionPolicy || {};
  $("kpiRetention").textContent = `${ret.maxFileSize || "50MB"} / ${ret.maxHistoryDays || 30}d`;

  const fileMap = Object.fromEntries((s.logFiles || []).map((f) => [f.name, f.sizeBytes]));
  $("kpiJsonSize").textContent = fmtBytes(fileMap["app-json.log"] || 0);
  $("kpiErrFileSize").textContent = fmtBytes(fileMap["error.log"] || 0);
  $("appLogSize").textContent = fmtBytes(fileMap["app.log"] || 0);
  $("errLogSize").textContent = fmtBytes(fileMap["error.log"] || 0);
}
