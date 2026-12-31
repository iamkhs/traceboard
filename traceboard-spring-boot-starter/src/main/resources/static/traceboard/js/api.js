import { toast } from "./format.js";

export const TOKEN_KEY = "traceboard_token";
export const BASE = window.location.pathname.replace(/\/+$/, "");
export const API = BASE + "/api";

export function createApiClient(state, onUnauthorized) {
  async function apiFetch(path, options = {}) {
    const headers = { ...(options.headers || {}) };
    if (state.token) {
      headers["X-Traceboard-Token"] = state.token;
    }
    const res = await fetch(API + path, { ...options, headers });
    if (res.status === 401) {
      sessionStorage.removeItem(TOKEN_KEY);
      state.token = "";
      onUnauthorized("Session expired. Please sign in again.");
      throw new Error("Unauthorized");
    }
    if (res.status === 403) {
      sessionStorage.removeItem(TOKEN_KEY);
      state.token = "";
      onUnauthorized("Access denied: valid Traceboard credentials required.");
      throw new Error("Access denied: valid Traceboard credentials required.");
    }
    if (!res.ok) {
      let errMsg = `HTTP ${res.status}`;
      try {
        const j = await res.json();
        errMsg = j?.error || j?.message || errMsg;
      } catch {}
      throw new Error(errMsg);
    }
    return res;
  }

  async function downloadServerFile(path, fallbackName) {
    try {
      const res = await apiFetch(path);
      const blob = await res.blob();
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = fallbackName;
      document.body.appendChild(a);
      a.click();
      a.remove();
      URL.revokeObjectURL(url);
      toast(`Downloaded ${fallbackName}`);
    } catch (err) {
      toast(err.message);
    }
  }

  return { apiFetch, downloadServerFile };
}
