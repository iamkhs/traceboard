import { $, esc, fmtBytes, fmtDateTime12, fmtTimeWithMs, highlight } from "./format.js";

export function createArchivesView(state, api) {
  async function openArchivesModal() {
    $("archivesOverlay").classList.remove("hidden");
    $("archiveListView").classList.remove("hidden");
    $("archivePreviewView").classList.add("hidden");
    $("archiveBackBtn").classList.add("hidden");
    $("archiveModalTitle").textContent = "Archived logs (.gz)";
    $("archivesList").innerHTML = `<div class="empty">Loading archives...</div>`;
    try {
      const res = await api.apiFetch("/archives");
      const files = (await res.json()).data || [];
      if (!files.length) {
        $("archivesList").innerHTML = `<div class="empty">No rotated .gz archives yet.</div>`;
        return;
      }
      $("archivesList").innerHTML = files
        .map(
          (f) => `
          <div class="archive-row">
            <div>
              <div class="mono" style="font-size:12px;font-weight:500;color:var(--ink);">${esc(f.name)}</div>
              <div class="muted" style="font-size:11.5px;">${fmtBytes(f.sizeBytes)} / ${esc(fmtDateTime12(f.lastModified))}</div>
            </div>
            <div style="display:flex;gap:6px;">
              <button type="button" class="btn btn-sm btn-primary" data-inspect="${esc(f.name)}">Inspect</button>
              <button type="button" class="btn btn-sm" data-download="${esc(f.name)}">Download</button>
            </div>
          </div>`
        )
        .join("");
      $("archivesList").querySelectorAll("[data-inspect]").forEach((b) => {
        b.onclick = () => inspectArchive(b.dataset.inspect);
      });
      $("archivesList").querySelectorAll("[data-download]").forEach((b) => {
        b.onclick = () => api.downloadServerFile("/archives/" + encodeURIComponent(b.dataset.download), b.dataset.download);
      });
    } catch (err) {
      $("archivesList").innerHTML = `<div class="empty err-msg">${esc(err.message)}</div>`;
    }
  }

  async function inspectArchive(fileName) {
    state.activeArchive = fileName;
    $("archiveListView").classList.add("hidden");
    $("archivePreviewView").classList.remove("hidden");
    $("archiveBackBtn").classList.remove("hidden");
    $("archiveModalTitle").textContent = fileName;
    await runArchivePreview();
  }

  async function runArchivePreview() {
    if (!state.activeArchive) return;
    const p = new URLSearchParams();
    p.set("level", $("archLevel").value);
    p.set("lines", $("archLines").value);
    const s = $("archSearch").value.trim();
    if (s) p.set("search", s);
    $("archBody").innerHTML = `<tr><td colspan="5" class="empty">Searching archive...</td></tr>`;
    try {
      const res = await api.apiFetch(`/archives/${encodeURIComponent(state.activeArchive)}/preview?${p.toString()}`);
      const d = (await res.json()).data;
      $("archMeta").textContent = `Scanned ${d.scannedLines} lines${d.truncated ? " (capped at 50k)" : ""} / Matched ${d.totalMatched} / Showing ${d.returned}`;
      const rows = d.entries || [];
      if (!rows.length) {
        $("archBody").innerHTML = `<tr><td colspan="5" class="empty">No matching entries.</td></tr>`;
        return;
      }
      $("archBody").innerHTML = rows
        .map((e) => {
          const lvl = String(e.level || "INFO").toUpperCase();
          return `<tr>
            <td class="time-cell">${esc(fmtTimeWithMs(e.timestamp))}</td>
            <td><span class="pill pill-${esc(lvl)}">${esc(lvl)}</span></td>
            <td class="mono" style="font-size:11px;white-space:nowrap;">${esc(e.requestId)}</td>
            <td class="muted" style="white-space:nowrap;">${esc(e.user)}</td>
            <td>${highlight(e.message || "", s)}${e.exception ? `<div class="mono" style="margin-top:4px;color:var(--err);font-size:11px;">${esc(String(e.exception).slice(0, 320))}</div>` : ""}</td>
          </tr>`;
        })
        .join("");
    } catch (err) {
      $("archBody").innerHTML = `<tr><td colspan="5" class="empty err-msg">${esc(err.message)}</td></tr>`;
    }
  }

  return { openArchivesModal, runArchivePreview };
}
