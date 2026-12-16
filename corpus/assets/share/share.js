"use strict";

const byId = id => document.getElementById(id);
const pair = byId("pair");
const code = byId("code");
const library = byId("library");
const filesInput = byId("files");
const folderInput = byId("sample-folder");
const chooseFiles = byId("choose-files");
const chooseFolder = byId("choose-folder");
const selection = byId("selection");
const issues = byId("issues");
const send = byId("send");
const progress = byId("progress");
const storageKey = "nout-transfer-token";
const wavLimit = 52000000;
const wavFile = name => /\.wav$/i.test(name);
let token = "";
let queue = [];
let linked = false;
let sending = false;

try { token = sessionStorage.getItem(storageKey) || ""; } catch (_) {}
const message = text => { byId("status").textContent = text; };

function paired(value) {
  token = value;
  try {
    if (value) sessionStorage.setItem(storageKey, value);
    else sessionStorage.removeItem(storageKey);
  } catch (_) {}
  pair.hidden = Boolean(token);
  library.hidden = !token;
  if (!token) code.focus();
}

function check(status, body) {
  if (status === 401) paired("");
  if (status < 200 || status >= 300) {
    const error = new Error(body || "Transfer failed. Try again.");
    error.status = status;
    throw error;
  }
  return body;
}

async function request(path, method = "GET", headers = {}) {
  if (token) headers["X-ROUT-Token"] = token;
  const response = await fetch(path, { method, headers, cache: "no-store" });
  return check(response.status, await response.text());
}

function sizeLabel(bytes) {
  if (bytes < 0) return "";
  if (bytes < 1024) return bytes + " B";
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + " KiB";
  if (bytes < 1024 * 1024 * 1024) return (bytes / (1024 * 1024)).toFixed(1) + " MiB";
  return (bytes / (1024 * 1024 * 1024)).toFixed(1) + " GiB";
}

async function download(id, name) {
  try {
    const path = await request("/download", "POST", { "X-ROUT-File": id });
    const link = document.createElement("a");
    link.href = path;
    link.download = name;
    document.body.append(link);
    link.click();
    link.remove();
  } catch (error) { message(error.message); }
}

function displayList(list, files, emptyMessage) {
  list.replaceChildren();
  if (!files.length) {
    const row = document.createElement("li");
    row.className = "empty";
    row.textContent = emptyMessage;
    list.append(row);
    return;
  }
  for (const file of files) {
    const row = document.createElement("li");
    const title = document.createElement("span");
    title.textContent = file.name;
    const info = document.createElement("small");
    info.textContent = [sizeLabel(file.bytes), file.group === "T" ? "On device" : ""].filter(Boolean).join(" · ");
    title.append(info);
    const button = document.createElement("button");
    button.type = "button";
    button.textContent = "Download";
    button.setAttribute("aria-label", "Download " + file.name);
    button.addEventListener("click", () => download(file.id, file.name));
    row.append(title, button);
    list.append(row);
  }
}

function updateSend() {
  chooseFiles.disabled = chooseFolder.disabled = sending || !linked;
  send.disabled = sending || !linked || !queue.length;
  send.textContent = queue.length > 1 ? "Send " + queue.length + " files" : "Send";
}

async function refresh() {
  const [writable, ...rows] = (await request("/files")).split("\n");
  linked = writable === "1";
  byId("folder").textContent = linked
    ? "WAVs go to Samples in your linked instrument folder. Folder uploads keep their subfolders."
    : "On the Thor, open SETUP → WEB TRANSFER → CHOOSE SLAB FOLDER and select Documents. Then reopen sharing and pair again.";
  const files = rows.map(row => {
    const [id, bytes] = row.split("\t");
    return { id, bytes: Number(bytes), group: id[0], name: decodeURIComponent(id.slice(2)) };
  });
  displayList(byId("projects"), files.filter(file => file.group === "P"), "No saved projects");
  displayList(byId("takes"), files.filter(file => file.group !== "P"), "No finished recordings");
  updateSend();
}

pair.addEventListener("submit", async event => {
  event.preventDefault();
  const button = pair.querySelector("button");
  button.disabled = true;
  try {
    paired(await request("/pair", "POST", { "X-ROUT-Code": code.value }));
    code.value = "";
    message("");
    await refresh();
  } catch (error) { message(error.message); }
  finally { button.disabled = false; }
});

byId("refresh").addEventListener("click", async () => {
  try { await refresh(); message(""); }
  catch (error) { message(error.message); }
});

function uploadId() {
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), n => n.toString(16).padStart(2, "0")).join("");
}

function issue(text) {
  const row = document.createElement("li");
  row.textContent = text;
  issues.append(row);
  issues.hidden = false;
}

function select(input, fromFolder) {
  const files = Array.from(input.files);
  const wavCount = files.filter(file => wavFile(file.name) && file.size > 0 && file.size <= wavLimit).length;
  const group = !fromFolder && wavCount > 1 ? "WAV selection " + uploadId().slice(0, 8) : "";
  queue = [];
  issues.replaceChildren();
  issues.hidden = true;
  let skipped = 0;
  for (const file of files) {
    const wav = wavFile(file.name);
    if (!(wav || !fromFolder && /\.(noutproject|mp4)$/i.test(file.name))) {
      skipped++;
      continue;
    }
    const path = fromFolder ? file.webkitRelativePath : file.name;
    if (!file.size || wav && file.size > wavLimit) {
      issue(path + (file.size ? " · WAV exceeds 52 MB." : " · File is empty."));
      continue;
    }
    const folder = fromFolder ? path.slice(0, path.lastIndexOf("/")) : wav ? group : "";
    queue.push({ file, path, folder, id: uploadId() });
  }
  input.value = "";
  selection.textContent = queue.length === 1 ? queue[0].path
    : queue.length ? queue.length + " files selected" : "No supported files selected.";
  if (skipped) issue("Skipped " + skipped + (skipped === 1 ? " unsupported file." : " unsupported files."));
  message("");
  updateSend();
}

chooseFiles.addEventListener("click", () => filesInput.click());
chooseFolder.hidden = !("webkitdirectory" in folderInput);
chooseFolder.addEventListener("click", () => folderInput.click());
filesInput.addEventListener("change", () => select(filesInput, false));
folderInput.addEventListener("change", () => select(folderInput, true));

function upload(item) {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open("POST", "/upload");
    xhr.setRequestHeader("X-ROUT-Token", token);
    xhr.setRequestHeader("X-ROUT-Name", encodeURIComponent(item.file.name));
    if (item.folder) xhr.setRequestHeader("X-ROUT-Folder", encodeURIComponent(item.folder));
    xhr.setRequestHeader("X-ROUT-Upload", item.id);
    xhr.upload.onprogress = event => { if (event.lengthComputable) progress.value = event.loaded / event.total; };
    xhr.onload = () => {
      try { resolve(check(xhr.status, xhr.responseText)); }
      catch (error) { reject(error); }
    };
    xhr.onerror = () => reject(new Error("Connection lost. Keep sharing open on the Thor and try Send again."));
    xhr.send(item.file);
  });
}

byId("upload").addEventListener("submit", async event => {
  event.preventDefault();
  if (sending || !linked || !queue.length) return;
  sending = true;
  updateSend();
  const count = queue.length;
  let sent = 0, failed = 0, saved = "";
  const folder = queue[0].folder.split("/")[0];
  const sampleDestination = folder && queue.every(item => wavFile(item.file.name) && item.folder.split("/")[0] === folder);
  progress.hidden = false;
  try {
    while (queue.length) {
      const next = queue[0];
      progress.value = 0;
      message("Sending " + next.path + " (" + (count - queue.length + 1) + " of " + count + ")");
      try {
        saved = await upload(next);
        sent++;
      } catch (error) {
        if (![400, 413, 422].includes(error.status)) throw error;
        issue(next.path + " · " + error.message);
        failed++;
      }
      queue.shift();
    }
    selection.textContent = "";
    await refresh();
    let summary = sent === 1 ? "Saved " + saved : sent + " files sent.";
    if (sent > 1 && sampleDestination) summary += " Saved in Samples / " + folder + ".";
    if (failed) summary += " " + failed + " could not be sent.";
    message(summary);
  } catch (error) {
    selection.textContent = queue.length ? queue.length + " files still queued." : "";
    message(sent + " sent. " + error.message);
  } finally {
    sending = false;
    progress.hidden = true;
    updateSend();
  }

});

paired(token);
if (token) refresh().catch(error => message(error.message));
