import { API, TOKEN_KEY, createApiClient } from "./api.js";
import { createArchivesView } from "./archives.js";
import { $, decodeJwtPayload, fmtTime12, toast, toLocalDatetimeValue } from "./format.js";
import { createLogsView } from "./logs.js";
import { renderSummary } from "./summary.js";

const state = {
  token: sessionStorage.getItem(TOKEN_KEY) || "",
  paused: false,
  advOpen: false,
  level: "ALL",
  search: "",
  requestId: "",
  user: "",
  clientIp: "",
  tenant: "",
  logger: "",
  httpMethod: "",
  statusGroup: "",
  minDurationMs: "",
  hasException: false,
  excludeMonitor: true,
  timePreset: "all",
  from: "",
  to: "",
  lines: 200,
  entries: [],
  selectedIndex: -1,
  timer: null,
  activeArchive: "",
};

const IDLE_TIMEOUT_MS = 30 * 60 * 1000;
let idleTimer = null;

function stopIdleTimer() {
  if (idleTimer) {
    clearTimeout(idleTimer);
    idleTimer = null;
  }
}

function resetIdleTimer() {
  stopIdleTimer();
  if (!state.token) return;
  idleTimer = setTimeout(() => {
    performLogout("Signed out after 30 minutes of inactivity.");
  }, IDLE_TIMEOUT_MS);
}

function updateAdminBadge() {
  const payload = state.token ? decodeJwtPayload(state.token) : null;
  if (!payload) {
    $("adminBadge").classList.add("hidden");
    return;
  }
  const roleName = String(
    typeof payload?.role === "string" ? payload.role : payload?.role?.name || "MONITOR"
  ).toUpperCase();
  const userLabel = payload.username || payload.email || payload.sub || "ops";
  $("adminIdentity").textContent = `${roleName}: ${userLabel}`;
  $("adminBadge").classList.remove("hidden");
}

function stopTimer() {
  if (state.timer) {
    clearInterval(state.timer);
    state.timer = null;
  }
}

function syncLiveButton() {
  const btn = $("liveToggleBtn");
  const lbl = $("liveLabel");
  const dot = $("statusDot");
  if (state.paused || Number($("autoRefresh").value) === 0) {
    lbl.textContent = "Paused";
    btn.className = "btn btn-paused";
    if (!dot.classList.contains("down")) dot.classList.add("paused");
  } else {
    lbl.textContent = "Live";
    btn.className = "btn btn-live";
    dot.classList.remove("paused");
  }
}

function startTimer() {
  stopTimer();
  const ms = Number($("autoRefresh").value);
  if (!state.paused && ms > 0 && state.token) {
    state.timer = setInterval(refreshAll, ms);
  }
  syncLiveButton();
}

function showLogin(msg = "") {
  state.entries = [];
  state.selectedIndex = -1;
  const tbody = $("logBody");
  if (tbody) tbody.innerHTML = "";
  const drawer = $("drawerBackdrop");
  if (drawer) drawer.classList.remove("open");
  const archives = $("archivesOverlay");
  if (archives) archives.classList.add("hidden");
  $("appShell").classList.add("hidden");
  $("loginError").textContent = msg;
  $("loginOverlay").classList.remove("hidden");
  $("adminBadge").classList.add("hidden");
  stopTimer();
  stopIdleTimer();
}

function hideLogin() {
  $("loginOverlay").classList.add("hidden");
  $("appShell").classList.remove("hidden");
  $("loginError").textContent = "";
  updateAdminBadge();
  resetIdleTimer();
}

async function performLogout(reason = "") {
  const currentToken = state.token;
  state.token = "";
  sessionStorage.removeItem(TOKEN_KEY);
  stopTimer();
  stopIdleTimer();
  showLogin(reason);
  if (currentToken) {
    try {
      await fetch(API + "/auth/logout", {
        method: "POST",
        headers: { "X-Traceboard-Token": currentToken },
      });
    } catch {}
  }
}

function pauseLiveForHistory() {
  if (!state.paused) {
    state.paused = true;
    startTimer();
    toast("Live polling paused for historical search");
  }
}

function computeTimeRange() {
  if (state.timePreset === "all") return { from: "", to: "" };
  if (state.timePreset === "custom") {
    return {
      from: state.from ? new Date(state.from).toISOString() : "",
      to: state.to ? new Date(state.to).toISOString() : "",
    };
  }
  const now = Date.now();
  const map = { "15m": 15 * 60e3, "1h": 3600e3, "6h": 6 * 3600e3, "24h": 24 * 3600e3 };
  const span = map[state.timePreset];
  return span ? { from: new Date(now - span).toISOString(), to: "" } : { from: "", to: "" };
}

function buildQuery() {
  const p = new URLSearchParams();
  p.set("level", state.level);
  p.set("lines", String(state.lines));
  p.set("excludeMonitor", String(state.excludeMonitor));
  if (state.search) p.set("search", state.search);
  if (state.requestId) p.set("requestId", state.requestId);
  if (state.user) p.set("user", state.user);
  if (state.clientIp) p.set("clientIp", state.clientIp);
  if (state.tenant) p.set("tenant", state.tenant);
  if (state.logger) p.set("logger", state.logger);
  if (state.httpMethod) p.set("httpMethod", state.httpMethod);
  if (state.statusGroup) p.set("statusGroup", state.statusGroup);
  if (state.minDurationMs) p.set("minDurationMs", state.minDurationMs);
  if (state.hasException) p.set("hasException", "true");
  const { from, to } = computeTimeRange();
  if (from) p.set("from", from);
  if (to) p.set("to", to);
  return p.toString();
}

const api = createApiClient(state, showLogin);
const logsView = createLogsView(state, () => refreshAll());
const archivesView = createArchivesView(state, api);

async function refreshAll() {
  if (!state.token) {
    showLogin();
    return;
  }
  const started = performance.now();
  try {
    const [sumRes, entRes] = await Promise.all([
      api.apiFetch("/summary"),
      api.apiFetch("/entries?" + buildQuery()),
    ]);
    const sum = (await sumRes.json()).data;
    const ent = (await entRes.json()).data;
    renderSummary(sum);
    logsView.renderEntries(ent);
    const ms = Math.round(performance.now() - started);
    $("statusDot").classList.remove("down");
    if (ent.mode === "range") {
      const count = Array.isArray(ent.sourcesSearched) ? ent.sourcesSearched.length : 0;
      const capNote = ent.truncated ? " (capped)" : "";
      $("lastPollStatus").textContent = `Range: ${count} file(s), ${ent.scannedLines ?? 0} lines${capNote} (${ms} ms)`;
    } else {
      $("lastPollStatus").textContent = `Updated ${fmtTime12(new Date())} (${ms} ms)`;
    }
  } catch (err) {
    if (state.token) {
      $("statusDot").classList.add("down");
      $("kpiStatus").textContent = "DOWN";
      $("kpiStatus").className = "pill pill-DOWN";
      $("lastPollStatus").textContent = `Error: ${err.message}`;
    }
  }
}

function resetAllFilters() {
  state.level = "ALL";
  state.search = "";
  state.requestId = "";
  state.user = "";
  state.clientIp = "";
  state.tenant = "";
  state.logger = "";
  state.httpMethod = "";
  state.statusGroup = "";
  state.minDurationMs = "";
  state.hasException = false;
  state.excludeMonitor = true;
  state.timePreset = "all";
  state.from = "";
  state.to = "";
  $("searchInput").value = "";
  $("timePreset").value = "all";
  $("customTimeWrap").classList.add("hidden");
  $("fromInput").value = "";
  $("toInput").value = "";
  logsView.syncFilterControls();
  logsView.renderChips();
  refreshAll();
}

$("loginForm").onsubmit = async (ev) => {
  ev.preventDefault();
  $("loginError").textContent = "";
  $("loginBtn").disabled = true;
  try {
    const res = await fetch(API + "/auth/login", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ username: $("loginId").value.trim(), password: $("password").value }),
    });
    const data = await res.json();
    const token = data?.data?.token || data?.token;
    if (!res.ok || !token) {
      throw new Error(data?.error || data?.message || "Invalid monitor credentials");
    }
    const payload = decodeJwtPayload(token);
    const roleName = String(
      typeof payload?.role === "string" ? payload.role : payload?.role?.name || ""
    ).toUpperCase();
    if (roleName && roleName !== "TRACEBOARD" && roleName !== "MONITOR" && roleName !== "ADMIN") {
      throw new Error(`Access denied: role "${roleName}" cannot access this monitor.`);
    }
    state.token = token;
    const checkRes = await fetch(API + "/summary", {
      headers: { "X-Traceboard-Token": token },
    });
    if (checkRes.status === 403 || checkRes.status === 401) {
      state.token = "";
      throw new Error("Access denied: valid Traceboard credentials required.");
    }
    if (!checkRes.ok) {
      state.token = "";
      throw new Error(`Monitor check failed (HTTP ${checkRes.status})`);
    }
    sessionStorage.setItem(TOKEN_KEY, token);
    $("password").value = "";
    hideLogin();
    await refreshAll();
    startTimer();
  } catch (err) {
    $("loginError").textContent = err.message;
  } finally {
    $("loginBtn").disabled = false;
  }
};

document.querySelectorAll(".lvl-tab[data-level]").forEach((btn) => {
  btn.onclick = () => {
    state.level = btn.dataset.level;
    logsView.syncFilterControls();
    logsView.renderChips();
    refreshAll();
  };
});
document.querySelectorAll("[data-quick-status]").forEach((btn) => {
  btn.onclick = () => {
    state.statusGroup = state.statusGroup === btn.dataset.quickStatus ? "" : btn.dataset.quickStatus;
    logsView.syncFilterControls();
    logsView.renderChips();
    refreshAll();
  };
});
$("kpiSlowBtn").onclick = () => {
  state.minDurationMs = state.minDurationMs === "500" ? "" : "500";
  logsView.syncFilterControls();
  logsView.renderChips();
  refreshAll();
};
$("filtersToggleBtn").onclick = () => {
  state.advOpen = !state.advOpen;
  logsView.syncFilterControls();
};

let searchTimer;
$("searchInput").oninput = (ev) => {
  clearTimeout(searchTimer);
  searchTimer = setTimeout(() => {
    state.search = ev.target.value.trim();
    logsView.renderChips();
    refreshAll();
  }, 200);
};
$("timePreset").onchange = (ev) => {
  state.timePreset = ev.target.value;
  const isCustom = state.timePreset === "custom";
  $("customTimeWrap").classList.toggle("hidden", !isCustom);
  if (isCustom) {
    if (!state.from && !state.to) {
      const now = new Date();
      const hourAgo = new Date(now.getTime() - 3600e3);
      state.from = toLocalDatetimeValue(hourAgo);
      state.to = toLocalDatetimeValue(now);
      $("fromInput").value = state.from;
      $("toInput").value = state.to;
    }
    pauseLiveForHistory();
  } else if (state.timePreset === "24h" || state.timePreset === "6h") {
    pauseLiveForHistory();
  }
  logsView.renderChips();
  refreshAll();
};
$("fromInput").onchange = (ev) => {
  state.from = ev.target.value;
  pauseLiveForHistory();
  logsView.renderChips();
  refreshAll();
};
$("toInput").onchange = (ev) => {
  state.to = ev.target.value;
  pauseLiveForHistory();
  logsView.renderChips();
  refreshAll();
};
$("aroundTimeBtn").onclick = () => {
  const base = $("fromInput").value ? new Date($("fromInput").value) : new Date();
  const center = isNaN(base.getTime()) ? new Date() : base;
  state.timePreset = "custom";
  state.from = toLocalDatetimeValue(new Date(center.getTime() - 5 * 60e3));
  state.to = toLocalDatetimeValue(new Date(center.getTime() + 5 * 60e3));
  $("timePreset").value = "custom";
  $("customTimeWrap").classList.remove("hidden");
  $("fromInput").value = state.from;
  $("toInput").value = state.to;
  pauseLiveForHistory();
  logsView.renderChips();
  refreshAll();
};
$("limitSelect").onchange = (ev) => {
  state.lines = Number(ev.target.value);
  refreshAll();
};
$("methodSelect").onchange = (ev) => {
  state.httpMethod = ev.target.value;
  logsView.renderChips();
  refreshAll();
};
$("statusSelect").onchange = (ev) => {
  state.statusGroup = ev.target.value;
  logsView.renderChips();
  refreshAll();
};
$("durationSelect").onchange = (ev) => {
  state.minDurationMs = ev.target.value;
  logsView.renderChips();
  refreshAll();
};
$("tenantSelect").onchange = (ev) => {
  state.tenant = ev.target.value;
  logsView.renderChips();
  refreshAll();
};
$("loggerSelect").onchange = (ev) => {
  state.logger = ev.target.value;
  logsView.renderChips();
  refreshAll();
};
$("exceptionToggleBtn").onclick = () => {
  state.hasException = !state.hasException;
  logsView.syncFilterControls();
  logsView.renderChips();
  refreshAll();
};
$("excludeMonitorBtn").onclick = () => {
  state.excludeMonitor = !state.excludeMonitor;
  logsView.syncFilterControls();
  logsView.renderChips();
  refreshAll();
};
$("resetFiltersBtn").onclick = resetAllFilters;
$("clearFiltersBtn").onclick = resetAllFilters;

$("liveToggleBtn").onclick = () => {
  state.paused = !state.paused;
  startTimer();
  if (!state.paused) refreshAll();
};
$("autoRefresh").onchange = () => {
  state.paused = Number($("autoRefresh").value) === 0;
  startTimer();
};
$("refreshBtn").onclick = refreshAll;

$("exportMenuBtn").onclick = (ev) => {
  ev.stopPropagation();
  $("exportMenu").classList.toggle("hidden");
};
document.addEventListener("click", () => $("exportMenu").classList.add("hidden"));
$("exportMenu").querySelectorAll("[data-export]").forEach((b) => {
  b.onclick = () => logsView.exportEntries(b.dataset.export);
});
$("exportMenu").querySelectorAll("[data-dl]").forEach((b) => {
  b.onclick = () => {
    const type = b.dataset.dl;
    api.downloadServerFile(`/logs/download?type=${type}`, `traceboard-${type}.log`);
  };
});

$("closeDrawerBtn").onclick = logsView.closeDrawer;
$("drawerBackdrop").onclick = (ev) => {
  if (ev.target === $("drawerBackdrop")) logsView.closeDrawer();
};
$("prevEntryBtn").onclick = () => logsView.openDrawer(Math.max(0, state.selectedIndex - 1));
$("nextEntryBtn").onclick = () => logsView.openDrawer(Math.min(state.entries.length - 1, state.selectedIndex + 1));
$("traceReqBtn").onclick = () => {
  const e = state.entries[state.selectedIndex];
  if (!e) return;
  state.requestId = e.requestId;
  state.level = "ALL";
  logsView.closeDrawer();
  logsView.syncFilterControls();
  logsView.renderChips();
  refreshAll();
};
$("filterLoggerBtn").onclick = () => {
  const e = state.entries[state.selectedIndex];
  if (!e) return;
  state.logger = e.logger;
  logsView.closeDrawer();
  logsView.syncFilterControls();
  logsView.renderChips();
  refreshAll();
};
$("filterIpBtn").onclick = () => {
  const e = state.entries[state.selectedIndex];
  if (!e) return;
  state.clientIp = e.clientIp;
  logsView.closeDrawer();
  logsView.syncFilterControls();
  logsView.renderChips();
  refreshAll();
};
$("copyReqBtn").onclick = () => {
  const e = state.entries[state.selectedIndex];
  if (!e) return;
  navigator.clipboard?.writeText(e.requestId || "");
  toast("Copied request ID");
};
$("copyExBtn").onclick = () => {
  const e = state.entries[state.selectedIndex];
  if (!e?.exception) return;
  navigator.clipboard?.writeText(e.exception);
  toast("Copied stack trace");
};
$("copyJsonBtn").onclick = () => {
  const e = state.entries[state.selectedIndex];
  if (!e) return;
  navigator.clipboard?.writeText(JSON.stringify(e, null, 2));
  toast("Copied JSON");
};
$("copyTraceBtn").onclick = () => {
  const e = state.entries[state.selectedIndex];
  if (!e || !e.trace) return;
  const t = e.trace;
  const total = Math.max(1, Number(t.totalMs || 0));
  const dbMs = Math.max(0, Number(t.dbMs || 0));
  const appMs = Math.max(0, Number(t.appMs || 0));
  const dbPct = Math.min(100, Math.round((dbMs * 100) / total));
  const appPct = Math.max(0, 100 - dbPct);
  const lines = [
    `Latency Trace: ${e.httpMethod ? e.httpMethod + " " + e.httpStatus + " " + e.httpUri : e.message}`,
    `Request ID: ${e.requestId || "system"}`,
    `Timestamp: ${e.timestamp || "-"}`,
    `Total: ${t.totalMs ?? e.durationMs ?? 0} ms | DB: ${dbMs} ms (${dbPct}%) | App/JSON: ${appMs} ms (${appPct}%)`,
    `SQL Queries: ${Number(t.sqlCount || 0)}${t.nPlusOneSuspected ? " [N+1 suspected]" : ""}`,
  ];
  const spans = Array.isArray(t.topSpans) ? t.topSpans : [];
  if (spans.length) {
    lines.push("", "Service Spans:");
    spans.forEach((sp) => lines.push(`  - ${sp.name}: ${Number(sp.ms || 0)} ms`));
  }
  const queries = Array.isArray(t.topQueries) ? t.topQueries : [];
  if (queries.length) {
    lines.push("", "Top SQL Queries:");
    queries.forEach((q) =>
      lines.push(`  - x${Number(q.count || 0)} (total ${Number(q.totalMs || 0)} ms / max ${Number(q.maxMs || 0)} ms): ${q.sql || ""}`)
    );
  }
  navigator.clipboard?.writeText(lines.join("\n"));
  toast("Copied latency trace");
};

$("archivesBtn").onclick = archivesView.openArchivesModal;
$("closeArchivesBtn").onclick = () => $("archivesOverlay").classList.add("hidden");
$("archivesOverlay").onclick = (ev) => {
  if (ev.target === $("archivesOverlay")) $("archivesOverlay").classList.add("hidden");
};
$("archiveBackBtn").onclick = archivesView.openArchivesModal;
$("archRunBtn").onclick = archivesView.runArchivePreview;
$("archLevel").onchange = archivesView.runArchivePreview;
$("archLines").onchange = archivesView.runArchivePreview;
$("archSearch").onkeydown = (ev) => {
  if (ev.key === "Enter") archivesView.runArchivePreview();
};
$("archDownloadBtn").onclick = () => {
  if (state.activeArchive) {
    api.downloadServerFile("/archives/" + encodeURIComponent(state.activeArchive), state.activeArchive);
  }
};

const THEME_KEY = "traceboard_theme";

function applyTheme(theme) {
  const resolved = theme === "dark" ? "dark" : "light";
  document.documentElement.dataset.theme = resolved;
  const isDark = resolved === "dark";
  $("themeIconMoon").classList.toggle("hidden", isDark);
  $("themeIconSun").classList.toggle("hidden", !isDark);
  $("themeToggleBtn").title = isDark ? "Switch to light mode" : "Switch to dark mode";
}

$("themeToggleBtn").onclick = () => {
  const next = document.documentElement.dataset.theme === "dark" ? "light" : "dark";
  try {
    localStorage.setItem(THEME_KEY, next);
  } catch {}
  applyTheme(next);
};

applyTheme(document.documentElement.dataset.theme || "light");

$("logoutBtn").onclick = () => performLogout("");

["mousemove", "keydown", "click"].forEach((evt) => {
  document.addEventListener(evt, resetIdleTimer, { passive: true });
});

document.addEventListener("keydown", (ev) => {
  const tag = (ev.target && ev.target.tagName) || "";
  const inInput = tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT";
  if (ev.key === "/" && !inInput && $("loginOverlay").classList.contains("hidden")) {
    ev.preventDefault();
    $("searchInput").focus();
    $("searchInput").select();
  } else if (ev.key === "Escape") {
    if ($("drawerBackdrop").classList.contains("open")) logsView.closeDrawer();
    else if (!$("archivesOverlay").classList.contains("hidden")) $("archivesOverlay").classList.add("hidden");
    else $("exportMenu").classList.add("hidden");
  } else if (
    !inInput &&
    state.selectedIndex >= 0 &&
    ($("drawerBackdrop").classList.contains("open") || window.innerWidth >= 1200)
  ) {
    if (ev.key === "ArrowDown" && state.selectedIndex < state.entries.length - 1) {
      ev.preventDefault();
      logsView.openDrawer(state.selectedIndex + 1);
    } else if (ev.key === "ArrowUp" && state.selectedIndex > 0) {
      ev.preventDefault();
      logsView.openDrawer(state.selectedIndex - 1);
    }
  }
});

logsView.syncFilterControls();
logsView.renderChips();
if (state.token) {
  hideLogin();
  refreshAll();
  startTimer();
} else {
  showLogin();
}
