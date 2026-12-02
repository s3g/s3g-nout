"use strict";

const ui = Object.fromEntries([
  "connection", "forget", "pair", "code", "controls", "monitor", "audio-status",
  "take-list", "refresh-takes", "download-status", "upload", "samples", "upload-status", "upload-results"
].map(id => [id, document.getElementById(id)]));
const PAIRING = "nout-usb-pairing";
const LEAD = .14;
let token = rememberedPairing();
let ready = false;
let validating = false;
let monitor = null;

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
  ui.monitor.checked = false;
  stopMonitor();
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

class UsbMonitor {
  constructor(key) {
    this.key = key;
    this.abort = new AbortController();
    const AudioEngine = window.AudioContext || window.webkitAudioContext;
    this.context = new AudioEngine({ latencyHint: "interactive", sampleRate: 48000 });
    this.sources = new Set();
    this.reset();
  }

  reset() {
    for (const source of this.sources) {
      try { source.stop(); } catch (error) { /* Finished already. */ }
    }
    this.sources.clear();
    this.pending = [];
    this.rate = 0;
    this.pendingRate = 0;
    this.anchor = null;
    this.earliest = 0;
    this.running = false;
  }

  close() {
    this.abort.abort();
    this.reset();
    if (this.context.state !== "closed") void this.context.close();
  }

  async follow() {
    const { signal } = this.abort;
    while (!signal.aborted && token === this.key) {
      try {
        const response = await pairedFetch(this.key, "/stream", { signal });
        if (response.status === 409) throw new Error("Waiting for other audio stream to close");
        if (!response.ok) throw new Error("Waiting for tablet audio");
        if (signal.aborted) return;
        await this.read(response);
      } catch (error) {
        if (signal.aborted) return;
      }
      this.reset();
      if (!signal.aborted) {
        ui["audio-status"].textContent = "Reconnecting audio";
        await new Promise(resolve => setTimeout(resolve, 800));
      }
    }
  }

  async read(response) {
    const reader = response.body.getReader();
    let remaining = new Uint8Array(0);
    try {
      while (!this.abort.signal.aborted) {
        const { done, value } = await reader.read();
        if (done || this.abort.signal.aborted) return;
        const data = new Uint8Array(remaining.length + value.length);
        data.set(remaining);
        data.set(value, remaining.length);
        const header = new DataView(data.buffer);
        let offset = 0;
        while (offset + 17 <= data.length) {
          const length = header.getUint32(offset + 1);
          if (length > 4096) throw new Error("Invalid audio packet");
          const end = offset + 17 + length;
          if (end > data.length) break;
          this.packet(data[offset], header.getUint32(offset + 5),
            Number(header.getBigUint64(offset + 9)), data.slice(offset + 17, end));
          offset = end;
        }
        remaining = data.slice(offset);
      }
    } finally {
      reader.releaseLock();
    }
  }

  packet(type, aux, time, body) {
    if (type === 65) {
      if (!body.length || body.length % 4 || aux < 8000 || aux > 192000) return;
      if (this.pending.length && this.pendingRate !== aux) this.flush();
      if (!this.pending.length) {
        this.pendingTime = time;
        this.pendingRate = aux;
      }
      this.rate = aux;
      this.pending.push(body);
      if (this.pending.length >= 4) this.flush();
    } else if (type === 83) {
      const running = aux === 1;
      if (this.running && !running) this.flush();
      this.running = running;
      const drops = Number(new TextDecoder().decode(body)) || 0;
      const format = this.rate.toLocaleString() + " Hz stereo";
      ui["audio-status"].textContent = running && this.rate
        ? format + (drops ? " · " + drops + " dropped blocks" : "")
        : "Waiting for NOUT playback";
    }
  }

  flush() {
    if (!this.pending.length) return;
    const engine = this.context;
    const frames = this.pending.reduce((sum, block) => sum + block.length / 4, 0);
    const buffer = engine.createBuffer(2, frames, this.pendingRate);
    const left = buffer.getChannelData(0), right = buffer.getChannelData(1);
    let frame = 0;
    for (const block of this.pending) {
      const bytes = new DataView(block.buffer, block.byteOffset, block.length);
      for (let i = 0; i < block.length; i += 4) {
        left[frame] = bytes.getInt16(i, true) / 32768;
        right[frame++] = bytes.getInt16(i + 2, true) / 32768;
      }
    }
    this.pending = [];
    const now = engine.currentTime;
    if (this.anchor === null) {
      this.anchor = this.pendingTime;
      this.startAt = now + LEAD;
    }
    const target = this.startAt + (this.pendingTime - this.anchor) / 1000;
    if (this.earliest < now || target - this.earliest > .075) this.earliest = Math.max(now + .022, target);
    if (this.earliest > now + .45) {
      for (const source of this.sources) source.stop();
      this.earliest = this.startAt = now + LEAD;
      this.anchor = this.pendingTime;
    }
    const source = engine.createBufferSource();
    source.buffer = buffer;
    source.connect(engine.destination);
    this.sources.add(source);
    source.onended = () => { this.sources.delete(source); source.disconnect(); };
    source.start(this.earliest);
    this.earliest += frames / this.pendingRate;
  }
}

function stopMonitor() {
  if (monitor) monitor.close();
  monitor = null;
  ui["audio-status"].textContent = "";
}

ui.monitor.addEventListener("change", async () => {
  if (!ui.monitor.checked) { stopMonitor(); return; }
  let current;
  try {
    monitor = current = new UsbMonitor(token);
    await current.context.resume();
    if (monitor !== current) return;
    ui["audio-status"].textContent = "Connecting audio";
    void current.follow();
  } catch (error) {
    if (monitor !== current && current) return;
    ui.monitor.checked = false;
    stopMonitor();
    ui["audio-status"].textContent = error.message || "Audio output is unavailable.";
  }
});

void verifyPairing();
setInterval(verifyPairing, 2500);
