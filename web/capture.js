"use strict";

const ui = Object.fromEntries([
  "connection", "forget", "pair", "code", "controls",
  "take-list", "refresh-takes", "download-status", "upload", "samples", "upload-status", "upload-results"
].map(id => [id, document.getElementById(id)]));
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
  ui["take-list"].replaceChildren();
  ui["upload-results"].replaceChildren();
  ui["upload-status"].textContent = "";
  ui["download-status"].textContent = "";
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
    if (returned) void refreshTakes();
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

async function refreshTakes() {
  const key = token;
  if (!ready) return;
  const refresh = ui["refresh-takes"];
  refresh.disabled = true;
  try {
    const response = await pairedFetch(key, "/recordings");
    if (!response.ok) throw new Error("Could not read tablet recordings.");
    const files = await response.json();
    if (key !== token) return;
    const list = ui["take-list"];
    list.replaceChildren();
    if (!files.length) {
      const empty = document.createElement("li");
      empty.textContent = "No finished takes on the tablet.";
      list.append(empty);
    }
    for (const file of files) {
      const row = document.createElement("li");
      const button = document.createElement("button");
      button.textContent = file.name;
      button.setAttribute("aria-label", "Download " + file.name);
      button.addEventListener("click", () => void downloadTake(file.name, button));
      row.append(button);
      list.append(row);
    }
  } catch (error) {
    if (key === token) ui["download-status"].textContent = error.message;
  } finally {
    refresh.disabled = false;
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
    if (key === token) ui["download-status"].textContent = "Downloaded " + name;
  } catch (error) {
    if (key === token && error.name !== "AbortError") ui["download-status"].textContent = error.message;
  } finally {
    button.disabled = false;
  }
}

ui["refresh-takes"].addEventListener("click", refreshTakes);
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
    }
  } finally {
    submit.disabled = ui.samples.disabled = false;
  }
});

void verifyPairing();
setInterval(verifyPairing, 2500);
