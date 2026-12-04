"use strict";

const ui = Object.fromEntries([
  "connection", "forget", "pair", "code", "controls",
  "take-list", "refresh-takes", "takes-status", "library-list", "refresh-library", "library-status",
  "upload", "samples", "upload-status", "upload-results"
].map(id => [id, document.getElementById(id)]));
const takes = {
  path: "/recordings", list: ui["take-list"], refresh: ui["refresh-takes"], status: ui["takes-status"],
  empty: "No finished takes on the tablet.", revision: 0
};
const library = {
  path: "/library/samples", list: ui["library-list"], refresh: ui["refresh-library"], status: ui["library-status"],
  empty: "No imported samples or mic takes in the library.", revision: 0
};
const PAIRING = "nout-usb-pairing";
let token = rememberedPairing();
let ready = false;
let validating = false;

function rememberedPairing() {
  try { return localStorage.getItem(PAIRING) || ""; }
  catch (error) { return ""; }
}

function savePairing(value) {
  token = value;
  try {
    if (value) localStorage.setItem(PAIRING, value);
    else localStorage.removeItem(PAIRING);
  } catch (error) { /* The current page keeps its pairing if storage is disabled. */ }
}

function forget(message) {
  savePairing("");
  ready = false;
  ui.controls.hidden = true;
  ui.forget.hidden = true;
  ui.pair.hidden = false;
  ui.code.value = "";
  for (const panel of [takes, library]) {
    panel.revision++;
    panel.list.replaceChildren();
    panel.status.textContent = "";
    panel.refresh.disabled = false;
  }
  ui["upload-results"].replaceChildren();
  ui["upload-status"].textContent = "";
  ui.connection.textContent = message;
}

async function pairedFetch(key, path, options = {}) {
  const response = await fetch(path, { ...options, cache: "no-store",
    headers: { ...options.headers, "X-Nout-Token": key } });
  if (response.status === 401 && token === key) forget("Pair again to use this sharing session.");
  return response;
}

async function verifyPairing() {
  const key = token;
  if (!key || validating) return;
  validating = true;
  ui.pair.hidden = true;
  ui.forget.hidden = false;
  try {
    const response = await pairedFetch(key, "/session");
    if (key !== token) return;
    if (!response.ok) throw new Error("Waiting for tablet");
    const returned = !ready;
    ready = true;
    ui.controls.hidden = false;
    ui.connection.textContent = "Paired over USB";
    if (returned) {
      void refreshFiles(takes);
      void refreshFiles(library);
    }
  } catch (error) {
    if (key !== token) return;
    ready = false;
    ui.controls.hidden = true;
    ui.connection.textContent = "Waiting for tablet";
  } finally {
    validating = false;
  }
}

ui.pair.addEventListener("submit", async event => {
  event.preventDefault();
  const submit = ui.pair.querySelector("button");
  submit.disabled = true;
  try {
    const response = await fetch("/pair", { method: "POST",
      headers: { "X-Nout-Code": ui.code.value.trim() } });
    if (!response.ok) throw new Error(await response.text() || "Pairing failed.");
    savePairing(await response.text());
    ui.code.value = "";
    await verifyPairing();
  } catch (error) {
    ui.connection.textContent = error.message || "Could not reach the tablet.";
  } finally {
    submit.disabled = false;
  }
});
ui.forget.addEventListener("click", () => forget("Waiting to pair"));

async function refreshFiles(panel) {
  const key = token;
  if (!ready) return;
  const revision = ++panel.revision;
  panel.refresh.disabled = true;
  try {
    const response = await pairedFetch(key, panel.path);
    if (!response.ok) throw new Error(await response.text() || "Could not read this list.");
    const files = await response.json();
    if (key !== token || revision !== panel.revision) return;
    const rows = files.map(file => fileRow(panel, file));
    if (rows.length === 0) {
      const empty = document.createElement("li");
      empty.textContent = panel.empty;
      rows.push(empty);
    }
    panel.list.replaceChildren(...rows);
  } catch (error) {
    if (key === token && revision === panel.revision) panel.status.textContent = error.message;
  } finally {
    if (revision === panel.revision) panel.refresh.disabled = false;
  }
}

function fileRow(panel, file) {
  const recording = panel === takes;
  const row = document.createElement("li");
  row.className = "file-row";
  const info = document.createElement("div");
  info.className = "file-info";
  const name = document.createElement("p");
  name.textContent = file.name;
  info.append(name);
  if (!recording) {
    const details = document.createElement("p");
    details.className = "file-details";
    const onRings = file.rings.length ? " · On " + file.rings.join(", ") : "";
    details.textContent = file.seconds.toFixed(1) + " s · " + (file.channels === 1 ? "mono" : "stereo") + onRings;
    info.append(details);
  }
  const actions = document.createElement("div");
  actions.className = "file-actions";
  if (recording) {
    const download = document.createElement("button");
    download.textContent = "Download";
    download.setAttribute("aria-label", "Download " + file.name);
    download.addEventListener("click", () => void downloadTake(file.name, download));
    actions.append(download);
  }
  const remove = document.createElement("button");
  remove.textContent = "Delete";
  remove.className = "delete";
  remove.setAttribute("aria-label", "Delete " + file.name);
  remove.disabled = !recording && file.rings.length > 0;
  remove.addEventListener("click", () => void deleteFile(panel, file, remove));
  actions.append(remove);
  row.append(info, actions);
  return row;
}

async function deleteFile(panel, file, button) {
  const key = token;
  if (!ready || !window.confirm("Delete “" + file.name + "” from the tablet?")) return;
  button.disabled = true;
  try {
    const id = panel === takes ? file.name : file.id;
    const response = await pairedFetch(key, panel.path + "/" + encodeURIComponent(id), { method: "DELETE" });
    if (key !== token) return;
    if (!response.ok && response.status !== 404) {
      throw new Error(await response.text() || "Could not delete this file.");
    }
    panel.status.textContent = (response.ok ? "Deleted " : "Already gone: ") + file.name;
    await refreshFiles(panel);
  } catch (error) {
    if (key === token) panel.status.textContent = error.message;
  } finally {
    button.disabled = false;
  }
}

async function downloadTake(name, button) {
  const key = token;
  if (!ready) return;
  button.disabled = true;
  try {
    const picker = window.showSaveFilePicker
      ? await window.showSaveFilePicker({ suggestedName: name })
      : null;
    const response = await pairedFetch(key, "/recordings/" + encodeURIComponent(name));
    if (!response.ok) throw new Error("Could not download this take.");
    if (picker) await response.body.pipeTo(await picker.createWritable());
    else {
      const url = URL.createObjectURL(await response.blob());
      const link = document.createElement("a");
      link.href = url;
      link.download = name;
      document.body.append(link);
      link.click();
      link.remove();
      setTimeout(() => URL.revokeObjectURL(url), 60_000);
    }
    if (key === token) takes.status.textContent = "Downloaded " + name;
  } catch (error) {
    if (key === token && error.name !== "AbortError") takes.status.textContent = error.message;
  } finally {
    button.disabled = false;
  }
}

takes.refresh.addEventListener("click", () => void refreshFiles(takes));
library.refresh.addEventListener("click", () => void refreshFiles(library));
ui.upload.addEventListener("submit", async event => {
  event.preventDefault();
  const key = token;
  const files = Array.from(ui.samples.files);
  if (!ready || !files.length) return;
  const submit = ui.upload.querySelector("button");
  submit.disabled = ui.samples.disabled = true;
  const results = ui["upload-results"];
  const report = ui["upload-status"];
  results.replaceChildren();
  let saved = 0;
  try {
    for (const file of files) {
      if (token !== key) return;
      report.textContent = "Sending " + file.name;
      const row = document.createElement("li");
      try {
        const response = await pairedFetch(key, "/library/samples", { method: "POST", body: file,
          headers: { "X-Nout-Name": encodeURIComponent(file.name) } });
        if (!response.ok) throw new Error(await response.text() || "Upload failed.");
        row.textContent = "Added " + file.name;
        saved++;
      } catch (error) {
        row.className = "error";
        row.textContent = file.name + " · " + error.message;
      }
      if (token === key) results.append(row);
    }
    if (token === key) {
      report.textContent = saved ? saved + (saved === 1 ? " sample added" : " samples added") : "No samples added.";
      ui.samples.value = "";
      if (saved) await refreshFiles(library);
    }
  } finally {
    submit.disabled = ui.samples.disabled = false;
  }
});

void verifyPairing();
setInterval(verifyPairing, 2500);
