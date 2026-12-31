import { $, esc, fmtDateTime12, fmtTimeWithMs, highlight, shortLogger, toast } from "./format.js";

const CLOSE_SVG =
  '<svg class="ico-sm" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M18 6 6 18"/><path d="m6 6 12 12"/></svg>';

function syncSelectOptions(selectEl, values, current, labelFn) {
  const prev = current || "";
  const list = values || [];
  const options = [`<option value="">All</option>`];
  if (prev && !list.some((v) => String(v).toLowerCase() === prev.toLowerCase())) {
    options.push(`<option value="${esc(prev)}" selected>${esc(labelFn ? labelFn(prev) : prev)}</option>`);
  }
  list.forEach((v) => {
    const sel = String(v).toLowerCase() === prev.toLowerCase() ? " selected" : "";
    options.push(`<option value="${esc(v)}"${sel}>${esc(labelFn ? labelFn(v) : v)}</option>`);
  });
  selectEl.innerHTML = options.join("");
}

export function createLogsView(state, onFiltersChanged) {
  function countActiveAdvFilters() {
    let n = 0;
    if (state.httpMethod) n++;
    if (state.statusGroup) n++;
    if (state.minDurationMs) n++;
    if (state.tenant) n++;
    if (state.logger) n++;
    if (state.hasException) n++;
    if (!state.excludeMonitor) n++;
    return n;
  }

  function hasAnyFilter() {
    return (
      state.level !== "ALL" ||
      Boolean(state.search) ||
      state.timePreset !== "all" ||
      Boolean(state.requestId) ||
      Boolean(state.clientIp) ||
      Boolean(state.user) ||
      Boolean(state.tenant) ||
      Boolean(state.logger) ||
      Boolean(state.httpMethod) ||
      Boolean(state.statusGroup) ||
      Boolean(state.minDurationMs) ||
      state.hasException ||
      !state.excludeMonitor
    );
  }

  function formatTimeChipLabel() {
    if (state.timePreset !== "custom") return state.timePreset;
    const fmtShort = (val) => {
      if (!val) return "";
      const d = new Date(val);
      if (isNaN(d.getTime())) return val;
      return d.toLocaleString("en-US", {
        month: "short",
        day: "2-digit",
        hour: "2-digit",
        minute: "2-digit",
        hour12: true,
      });
    };
    const f = fmtShort(state.from);
    const t = fmtShort(state.to);
    if (f && t) return `${f} - ${t}`;
    if (f) return `From ${f}`;
    if (t) return `Until ${t}`;
    return "Custom";
  }

  function syncFilterControls() {
    document.querySelectorAll(".lvl-tab[data-level]").forEach((b) => {
      b.classList.toggle("active", b.dataset.level === state.level);
    });
    $("methodSelect").value = state.httpMethod;
    $("statusSelect").value = state.statusGroup;
    $("durationSelect").value = state.minDurationMs;
    $("tenantSelect").value = state.tenant;
    $("loggerSelect").value = state.logger;
    $("limitSelect").value = String(state.lines);
    $("exceptionToggleBtn").classList.toggle("btn-danger-soft", state.hasException);
    $("excludeMonitorBtn").classList.toggle("btn-toggle-on", state.excludeMonitor);
    $("excludeMonitorLabel").textContent = state.excludeMonitor ? "Hiding monitor polls" : "Showing monitor polls";
    $("filtersToggleBtn").classList.toggle("btn-toggle-on", state.advOpen);
    $("advancedFilters").classList.toggle("hidden", !state.advOpen);
  }

  function renderChips() {
    const items = [];
    if (state.timePreset !== "all") items.push(["timePreset", "Time", formatTimeChipLabel()]);
    if (state.requestId) items.push(["requestId", "Request", state.requestId]);
    if (state.clientIp) items.push(["clientIp", "IP", state.clientIp]);
    if (state.user) items.push(["user", "User", state.user]);
    if (state.tenant) items.push(["tenant", "Tenant", state.tenant]);
    if (state.logger) items.push(["logger", "Logger", shortLogger(state.logger)]);
    if (state.httpMethod) items.push(["httpMethod", "Method", state.httpMethod]);
    if (state.statusGroup) items.push(["statusGroup", "Status", state.statusGroup]);
    if (state.minDurationMs) items.push(["minDurationMs", "Latency", `>= ${state.minDurationMs}ms`]);
    if (state.hasException) items.push(["hasException", "Exceptions", "Stack traces only"]);
    if (!state.excludeMonitor) items.push(["excludeMonitor", "Polls", "Included"]);

    const advN = countActiveAdvFilters();
    const badge = $("advCountBadge");
    badge.textContent = String(advN);
    badge.classList.toggle("hidden", advN === 0);

    $("clearFiltersBtn").classList.toggle("hidden", !hasAnyFilter());

    const wrap = $("activeChips");
    if (!items.length) {
      wrap.classList.add("hidden");
      wrap.innerHTML = "";
      return;
    }
    wrap.classList.remove("hidden");
    wrap.innerHTML = items
      .map(
        ([k, label, v]) =>
          `<span class="chip">${esc(label)}: <strong class="mono" style="font-size:11px;">${esc(v)}</strong><button type="button" data-clear="${esc(k)}" aria-label="Clear ${esc(label)}">${CLOSE_SVG}</button></span>`
      )
      .join("");
    wrap.querySelectorAll("button[data-clear]").forEach((btn) => {
      btn.onclick = () => {
        const k = btn.dataset.clear;
        if (k === "hasException") state.hasException = false;
        else if (k === "excludeMonitor") state.excludeMonitor = true;
        else if (k === "timePreset") {
          state.timePreset = "all";
          state.from = "";
          state.to = "";
          $("timePreset").value = "all";
          $("customTimeWrap").classList.add("hidden");
          $("fromInput").value = "";
          $("toInput").value = "";
        } else state[k] = "";
        syncFilterControls();
        renderChips();
        onFiltersChanged();
      };
    });
  }

  function renderMessageCell(e) {
    const stackBadge = e.hasException ? `<span class="stack-pill">Stack</span>` : "";
    const traceSqlBadge =
      e.trace && typeof e.trace.sqlCount === "number"
        ? `<span class="sql-pill">${e.trace.sqlCount} SQL</span>${e.trace.nPlusOneSuspected ? `<span class="n1-pill" title="Possible N+1 query pattern">N+1</span>` : ""}`
        : "";
    if (e.httpMethod) {
      const method = String(e.httpMethod).toUpperCase();
      const status = Number(e.httpStatus || 0);
      const sClass = status >= 500 ? "s-5" : status >= 400 ? "s-4" : status >= 300 ? "s-3" : "s-2";
      const dur = Number(e.durationMs || 0);
      const dClass = dur >= 500 ? "slow" : dur >= 150 ? "med" : "";
      return `<div class="msg-main">
        <span class="msg-lead">
          <span class="http-method m-${esc(method)}">${esc(method)}</span>
          <span class="http-status ${sClass}">${status || "-"}</span>
          <span class="http-uri">${highlight(e.httpUri || "", state.search)}</span>
        </span>
        <span class="msg-trail">
          ${traceSqlBadge}
          ${stackBadge}
          <span class="http-dur ${dClass}">${dur} ms</span>
        </span>
      </div>`;
    }
    const trail = (traceSqlBadge || stackBadge) ? `<span class="msg-trail">${traceSqlBadge}${stackBadge}</span>` : "";
    return `<div class="msg-main"><span class="msg-lead"><span class="msg-text">${highlight(e.message || "", state.search)}</span></span>${trail}</div>`;
  }

  function openDrawer(idx) {
    if (idx < 0 || idx >= state.entries.length) return;
    $("drawerEmpty").classList.add("hidden");
    $("drawerContent").classList.remove("hidden");
    const prevSelected = document.querySelector("#logBody tr.selected");
    if (prevSelected) prevSelected.classList.remove("selected");
    const nextRow = document.querySelector(`#logBody tr[data-idx="${idx}"]`);
    if (nextRow) nextRow.classList.add("selected");
    state.selectedIndex = idx;
    const e = state.entries[idx];
    const lvl = String(e.level || "INFO").toUpperCase();
    $("drawerLevel").textContent = lvl;
    $("drawerLevel").className = `pill pill-${lvl}`;
    $("drawerReqId").textContent = e.requestId || "system";
    $("drawerReqId").title = e.requestId || "system";

    const httpCard = $("drawerHttpCard");
    if (e.httpMethod) {
      const method = String(e.httpMethod).toUpperCase();
      httpCard.classList.remove("hidden");
      httpCard.innerHTML =
        `<div class="kv"><div class="kv-k">Method</div><div class="kv-v"><span class="http-method m-${esc(method)}">${esc(method)}</span></div></div>` +
        `<div class="kv"><div class="kv-k">Status</div><div class="kv-v mono">${esc(e.httpStatus)}</div></div>` +
        `<div class="kv"><div class="kv-k">Duration</div><div class="kv-v mono">${esc(e.durationMs)} ms</div></div>` +
        `<div class="kv kv-full"><div class="kv-k">URI</div><div class="kv-v mono">${esc(e.httpUri)}</div></div>`;
    } else {
      httpCard.classList.add("hidden");
    }

    const traceWrap = $("drawerTraceWrap");
    if (e.trace && typeof e.trace === "object") {
      const t = e.trace;
      const total = Math.max(1, Number(t.totalMs || 0));
      const dbMs = Math.max(0, Number(t.dbMs || 0));
      const appMs = Math.max(0, Number(t.appMs || 0));
      const dbPct = Math.min(100, Math.round((dbMs * 100) / total));
      const appPct = Math.max(0, 100 - dbPct);
      $("drawerTraceDbBar").style.width = `${dbPct}%`;
      $("drawerTraceAppBar").style.width = `${appPct}%`;
      $("drawerN1Pill").classList.toggle("hidden", !t.nPlusOneSuspected);
      $("drawerTraceStats").innerHTML =
        `<span>DB: <strong class="mono">${dbMs} ms</strong> (${dbPct}%)</span>` +
        `<span>App / JSON: <strong class="mono">${appMs} ms</strong> (${appPct}%)</span>` +
        `<span>SQL queries: <strong class="mono">${Number(t.sqlCount || 0)}</strong></span>`;

      const spans = Array.isArray(t.topSpans) ? t.topSpans : [];
      $("drawerSpansWrap").classList.toggle("hidden", !spans.length);
      $("drawerSpansList").innerHTML = spans
        .map((sp) => `<div class="trace-item"><span class="mono">${esc(sp.name)}</span><strong class="mono">${Number(sp.ms || 0)} ms</strong></div>`)
        .join("");

      const queries = Array.isArray(t.topQueries) ? t.topQueries : [];
      $("drawerQueriesWrap").classList.toggle("hidden", !queries.length);
      $("drawerQueriesList").innerHTML = queries
        .map(
          (q) =>
            `<div class="trace-item" style="flex-direction:column;gap:2px;">` +
            `<div style="width:100%;display:flex;justify-content:space-between;gap:8px;">` +
            `<span class="pill pill-neutral mono">x${Number(q.count || 0)}</span>` +
            `<span class="mono muted">total <strong style="color:var(--ink);">${Number(q.totalMs || 0)} ms</strong> / max ${Number(q.maxMs || 0)} ms</span>` +
            `</div>` +
            `<div class="trace-sql">${esc(q.sql || "")}</div>` +
            `</div>`
        )
        .join("");

      traceWrap.classList.remove("hidden");
    } else {
      traceWrap.classList.add("hidden");
    }

    const meta = [
      ["Local time", fmtDateTime12(e.timestamp)],
      ["Raw timestamp", e.timestamp || "-"],
      ["Request ID", e.requestId || "system"],
      ["Client IP", e.clientIp || "-"],
      ["Tenant", e.tenant || "-"],
      ["User", e.user || "-"],
      ["Thread", e.thread || "-"],
      ["Logger", e.logger || "-"],
    ];
    $("drawerMeta").innerHTML = meta
      .map(([k, v]) => `<div class="kv"><div class="kv-k">${esc(k)}</div><div class="kv-v">${esc(v)}</div></div>`)
      .join("");
    $("drawerMessage").textContent = e.message || "";
    if (e.exception) {
      $("drawerExWrap").classList.remove("hidden");
      $("drawerException").textContent = e.exception;
      $("copyExBtn").classList.remove("hidden");
    } else {
      $("drawerExWrap").classList.add("hidden");
      $("copyExBtn").classList.add("hidden");
    }
    $("drawerBackdrop").classList.add("open");
  }

  function closeDrawer() {
    $("drawerBackdrop").classList.remove("open");
  }

  function renderEntries(data) {
    const prevSelectedKey =
      state.selectedIndex >= 0 && state.entries[state.selectedIndex]
        ? state.entries[state.selectedIndex].timestamp +
          "|" +
          state.entries[state.selectedIndex].requestId +
          "|" +
          state.entries[state.selectedIndex].message
        : null;

    state.entries = data.entries || [];
    $("matchReturned").textContent = String(data.returned ?? state.entries.length);
    $("matchTotal").textContent = String(data.totalMatched ?? state.entries.length);

    const lc = data.levelCounts || {};
    const totalAll = (lc.INFO || 0) + (lc.WARN || 0) + (lc.ERROR || 0);
    $("fcAll").textContent = String(totalAll);
    $("fcErr").textContent = String(lc.ERROR || 0);
    $("fcWarn").textContent = String(lc.WARN || 0);
    $("fcInfo").textContent = String(lc.INFO || 0);

    const facets = data.facets || {};
    $("fcEx").textContent = String(facets.exceptionCount || 0);
    syncSelectOptions($("tenantSelect"), facets.tenants || [], state.tenant);
    syncSelectOptions($("loggerSelect"), facets.loggers || [], state.logger, shortLogger);

    const tbody = $("logBody");
    if (!state.entries.length) {
      tbody.innerHTML = `<tr><td colspan="4" class="empty">No log entries match the current filters.</td></tr>`;
      state.selectedIndex = -1;
      $("drawerContent").classList.add("hidden");
      $("drawerEmpty").classList.remove("hidden");
      return;
    }

    state.selectedIndex = prevSelectedKey
      ? state.entries.findIndex((e) => e.timestamp + "|" + e.requestId + "|" + e.message === prevSelectedKey)
      : -1;

    tbody.innerHTML = state.entries
      .map((e, idx) => {
        const lvl = String(e.level || "INFO").toUpperCase();
        const selClass = idx === state.selectedIndex ? " selected" : "";
        const reqId = e.requestId || "system";
        const loggerShort = shortLogger(e.logger);
        const hasIp = e.clientIp && e.clientIp !== "-";
        const userLabel = `${e.tenant || "default"}:${e.user || "anonymous"}`;
        return `<tr class="row-${esc(lvl)}${selClass}" data-idx="${idx}">
          <td class="time-cell" title="${esc(e.timestamp)}">${esc(fmtTimeWithMs(e.timestamp))}</td>
          <td><span class="pill pill-${esc(lvl)}">${esc(lvl)}</span></td>
          <td><button type="button" class="ctx-req" data-filter="requestId" data-val="${esc(reqId)}" title="Filter by request ID">${esc(reqId)}</button></td>
          <td>
            ${renderMessageCell(e)}
            <div class="row-sub-meta">
              <button type="button" class="ctx-link" style="font-size:11px;color:var(--ink-muted);" data-filter="logger" data-val="${esc(e.logger)}" title="${esc(e.logger)}">${esc(loggerShort)}</button>
              <span class="row-sub-right">
                <button type="button" class="ctx-link" style="font-size:11px;color:var(--ink-subtle);" data-filter="user" data-val="${esc(e.user || "anonymous")}" title="${esc(userLabel)}">${esc(userLabel)}</button>
                ${hasIp ? `<span>/</span><button type="button" class="ctx-link mono" style="font-size:10.5px;color:var(--ink-subtle);" data-filter="clientIp" data-val="${esc(e.clientIp)}">${esc(e.clientIp)}</button>` : ""}
              </span>
            </div>
          </td>
        </tr>`;
      })
      .join("");

    tbody.querySelectorAll("tr[data-idx]").forEach((row) => {
      row.onclick = (ev) => {
        const tag = ev.target.closest("[data-filter]");
        if (tag) {
          ev.stopPropagation();
          state[tag.dataset.filter] = tag.dataset.val;
          syncFilterControls();
          renderChips();
          onFiltersChanged();
          return;
        }
        openDrawer(Number(row.dataset.idx));
      };
    });

    if (window.innerWidth >= 1200) {
      const targetIdx = state.selectedIndex >= 0 ? state.selectedIndex : 0;
      openDrawer(targetIdx);
    }
  }

  function exportEntries(fmt) {
    if (!state.entries.length) {
      toast("No entries to export");
      return;
    }
    const stamp = new Date().toISOString().replace(/[:.]/g, "-").slice(0, 19);
    let content = "";
    let mime = "text/plain;charset=utf-8";
    const name = `traceboard-logs-${stamp}.${fmt}`;
    if (fmt === "json") {
      content = JSON.stringify(state.entries, null, 2);
      mime = "application/json;charset=utf-8";
    } else if (fmt === "csv") {
      const cols = [
        "timestamp", "level", "httpMethod", "httpStatus", "durationMs",
        "requestId", "clientIp", "tenant", "user", "logger", "message", "exception",
      ];
      const q = (v) => {
        let s = String(v ?? "");
        if (/^[=+\-@\t\r]/.test(s)) s = "'" + s;
        return `"${s.replace(/"/g, '""')}"`;
      };
      content = [cols.join(",")].concat(state.entries.map((e) => cols.map((c) => q(e[c])).join(","))).join("\n");
      mime = "text/csv;charset=utf-8";
    } else {
      content = state.entries
        .map((e) => {
          const line = `${e.timestamp} ${e.level} [${e.requestId}] [${e.clientIp}] [${e.tenant}:${e.user}] ${e.logger} - ${e.message}`;
          return e.exception ? `${line}\n${e.exception}` : line;
        })
        .join("\n");
    }
    const blob = new Blob([content], { type: mime });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = name;
    document.body.appendChild(a);
    a.click();
    a.remove();
    URL.revokeObjectURL(url);
    toast(`Exported ${state.entries.length} entries`);
  }

  return {
    syncFilterControls,
    renderChips,
    renderEntries,
    openDrawer,
    closeDrawer,
    exportEntries,
  };
}
