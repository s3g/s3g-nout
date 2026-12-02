"use strict";

const ui = Object.fromEntries(
  ["pair", "code", "controls", "status", "transport", "monitor", "video", "wav",
    "stop", "disconnect", "meters", "screen", "empty", "preview", "preview-pane"].map(id => [id, document.getElementById(id)])
);
const picture = ui.screen.getContext("2d", { alpha: false });
const VIDEO_FPS = 10;
const HEADER_SIZE = 17;
const MAX_PACKET = 6_000_000;
const AUDIO_ONLY = 0;
const PREVIEW = 1;
const FULL_VIDEO = 2;
const MP4_FORMAT = supportedMp4();
const LEAD = .14;
let link = null;
let audio = null;
let monitor = null;
let output = null;
let scheduled = new Set();
let launchTime = null;
let startAt = 0;
let running = false;
let seenPicture = false;
let rate = 0;
let earliest = 0;
let latestVideo = null;
let renderingVideo = false;
let lastDrawn = -1;
let pending = [];
let pendingRate = 0;
let pendingTime = 0;
let waitingVideo = null;
let recorder = null;
let wav = null;
let tabletDrops = 0;
let pressedTransport = false;

function status(message) {
  ui.status.textContent = message;
  ui.status.classList.toggle("recording", Boolean(recorder || wav));
}

function buttons() {
  const recording = Boolean(waitingVideo || recorder || wav);
  ui.transport.disabled = !link || pressedTransport;
  ui.transport.textContent = running ? "Pause NOUT" : "Play NOUT";
  ui.video.disabled = !link || recording || !MP4_FORMAT;
  ui.wav.disabled = !link || !rate || recording;
  ui.stop.disabled = !recording;
}

function supportedMp4() {
  if (!window.MediaRecorder || !ui.screen.captureStream) return "";
  return [
    "video/mp4;codecs=avc1.640033,mp4a.40.2",
    "video/mp4;codecs=avc1,mp4a.40.2"
  ].find(type => MediaRecorder.isTypeSupported(type)) || "";
}

function videoMode() {
  if (!link) return AUDIO_ONLY;
  if (waitingVideo || recorder) return FULL_VIDEO;
  return ui.preview.checked ? PREVIEW : AUDIO_ONLY;
}

function showPreview() {
  const visible = Boolean(link && ui.preview.checked);
  ui["preview-pane"].classList.toggle("preview-off", !visible);
  ui["preview-pane"].setAttribute("aria-hidden", String(!visible));
  updateMeters();
}

function requestVideoMode() {
  const session = link;
  if (!session) return;
  session.videoQueue = session.videoQueue.then(async () => {
    if (link !== session) return;
    const profile = videoMode();
    if (profile === session.videoProfile) return;
    const response = await fetch("/video", { method: "POST", signal: session.controller.signal,
      headers: { "X-Nout-Token": session.token, "X-Nout-Video": String(profile) } });
    if (!response.ok) throw new Error("Could not change NOUT screen capture.");
    session.videoProfile = profile;
  }).catch(error => {
    if (link !== session) return;
    cancelVideoStart();
    status(error.message);
  });
}

function updateMeters() {
  const dimensions = ui.screen.width + " × " + ui.screen.height;
  ui.meters.textContent = [
    rate ? rate.toLocaleString() + " Hz · Stereo PCM" : "Waiting for NOUT audio",
    recorder ? dimensions + " MP4" : ui.preview.checked && seenPicture ? dimensions : "",
    tabletDrops ? "Dropped audio blocks " + tabletDrops : ""
  ].filter(Boolean).join("  ·  ");
}

function browserTime(tabletTime) {
  if (launchTime === null) {
    launchTime = tabletTime;
    startAt = audio.currentTime + LEAD;
  }
  return startAt + (tabletTime - launchTime) / 1000;
}

function resetSound() {
  for (const source of scheduled) {
    try { source.stop(); } catch (error) { /* Finished already. */ }
  }
  scheduled.clear();
  pending = [];
  pendingRate = 0;
  earliest = 0;
}

function flushAudio() {
  if (!pending.length || !audio || audio.state === "closed") return;
  const frames = pending.reduce((n, packet) => n + packet.length / 4, 0);
  const sampleRate = pendingRate;
  const time = pendingTime;
  const buffer = audio.createBuffer(2, frames, sampleRate);
  const left = buffer.getChannelData(0), right = buffer.getChannelData(1);
  let frame = 0;
  for (const packet of pending) {
    const bytes = new DataView(packet.buffer, packet.byteOffset, packet.byteLength);
    for (let i = 0; i < packet.length; i += 4) {
      left[frame] = bytes.getInt16(i, true) / 32768;
      right[frame++] = bytes.getInt16(i + 2, true) / 32768;
    }
  }
  pending = [];
  const now = audio.currentTime;
  const target = browserTime(time);
  // Resynchronize after a pause or when the previous buffer has already played.
  if (earliest < now || target - earliest > .075) earliest = Math.max(now + .022, target);
  if (earliest > now + .45) {
    // Keep a slow or backgrounded browser from replaying a growing backlog.
    if (scheduled.size > 12) resetSound();
    earliest = now + LEAD;
    launchTime = time;
    startAt = earliest;
  }
  const source = audio.createBufferSource();
  source.buffer = buffer;
  source.connect(output);
  source.connect(monitor);
  scheduled.add(source);
  source.onended = () => { scheduled.delete(source); source.disconnect(); };
  source.start(earliest);
  earliest += frames / sampleRate;
}

function audioBlock(body, sampleRate, time) {
  if (body.length % 4 || sampleRate < 8000 || sampleRate > 192000) return;
  if (sampleRate !== rate) {
    if (wav) {
      finishWav();
      status("WAV saved because the sample rate changed.");
    }
    rate = sampleRate;
    buttons();
  }
  if (wav) {
    if (wav.bytes + body.length <= 0xfffffff0 - 36) {
      wav.blocks.push(body);
      wav.bytes += body.length;
    } else finishWav();
  }
  if (pending.length && pendingRate !== rate) flushAudio();
  if (!pending.length) {
    pendingRate = rate;
    pendingTime = time;
  }
  pending.push(body);
  if (pending.length >= 4) flushAudio();
}

async function paintLatest() {
  if (renderingVideo || !latestVideo || !link) return;
  renderingVideo = true;
  const session = link;
  try {
    while (latestVideo && link === session) {
      const frame = latestVideo;
      latestVideo = null;
      const image = await createImageBitmap(new Blob([frame.bytes], { type: "image/jpeg" }));
      if (link !== session || frame.profile !== videoMode()) {
        image.close();
        continue;
      }
      const delay = Math.min(160, Math.max(0, (browserTime(frame.time) - audio.currentTime) * 1000));
      if (delay > 5) await new Promise(resolve => setTimeout(resolve, delay));
      if (link === session && frame.profile === videoMode() && frame.time > lastDrawn) {
        // Hold the recorded canvas size if the tablet view changes during a take.
        if (!recorder && (ui.screen.width !== image.width || ui.screen.height !== image.height)) {
          ui.screen.width = image.width;
          ui.screen.height = image.height;
        }
        const ratio = Math.min(ui.screen.width / image.width, ui.screen.height / image.height);
        const w = image.width * ratio, h = image.height * ratio;
        picture.clearRect(0, 0, ui.screen.width, ui.screen.height);
        picture.drawImage(image, (ui.screen.width - w) / 2, (ui.screen.height - h) / 2, w, h);
        lastDrawn = frame.time;
        if (!seenPicture) {
          seenPicture = true;
          ui.empty.hidden = true;
          updateMeters();
        }
        if (waitingVideo && frame.profile === FULL_VIDEO) beginVideo();
        if (recorder && recorder.videoTrack.requestFrame) recorder.videoTrack.requestFrame();
      }
      image.close();
    }
  } catch (error) {
    if (link === session) status("Could not decode the latest screen frame.");
  } finally {
    renderingVideo = false;
    if (latestVideo && link) void paintLatest();
  }
}

function packet(type, aux, time, body) {
  if (type === 65) audioBlock(body, aux, time);
  else if (type === 86 && aux === videoMode()) {
    latestVideo = { bytes: body, time, profile: aux };
    void paintLatest();
  } else if (type === 83) {
    const wasPlaying = running;
    running = aux === 1;
    if (wasPlaying && !running) flushAudio();
    tabletDrops = Number(new TextDecoder().decode(body)) || 0;
    buttons();
    updateMeters();
  }
}

async function readStream(session, response) {
  const reader = response.body.getReader();
  const header = new Uint8Array(HEADER_SIZE);
  const fields = new DataView(header.buffer);
  let headerBytes = 0;
  let body = null;
  let bodyBytes = 0;
  try {
    for (;;) {
      const chunk = await reader.read();
      if (chunk.done || link !== session) break;
      const data = chunk.value;
      let offset = 0;
      while (offset < data.length) {
        if (!body) {
          const count = Math.min(HEADER_SIZE - headerBytes, data.length - offset);
          header.set(data.subarray(offset, offset + count), headerBytes);
          headerBytes += count;
          offset += count;
          if (headerBytes < HEADER_SIZE) continue;

          const length = fields.getUint32(1);
          if (length > MAX_PACKET) throw new Error("Invalid capture packet");
          body = new Uint8Array(length);
          bodyBytes = 0;
        }
        const count = Math.min(body.length - bodyBytes, data.length - offset);
        body.set(data.subarray(offset, offset + count), bodyBytes);
        bodyBytes += count;
        offset += count;
        if (bodyBytes === body.length) {
          packet(header[0], fields.getUint32(5), Number(fields.getBigUint64(9)), body);
          body = null;
          headerBytes = 0;
        }
      }
    }
  } finally {
    reader.releaseLock();
  }
}

function disconnect(message) {
  if (!link) return;
  const session = link;
  link = null;
  session.controller.abort();
  stopRecording();
  resetSound();
  if (audio) {
    const engine = audio;
    if (recorder && recorder.audio === engine) recorder.closeOnStop = true;
    else void engine.close();
  }
  audio = monitor = output = null;
  launchTime = null;
  seenPicture = running = pressedTransport = false;
  latestVideo = null;
  lastDrawn = -1;
  rate = tabletDrops = 0;
  showPreview();
  ui.empty.hidden = false;
  picture.clearRect(0, 0, ui.screen.width, ui.screen.height);
  ui.pair.hidden = false;
  ui.controls.hidden = true;
  ui.code.disabled = false;
  ui.pair.querySelector("button").disabled = false;
  status(message);
}

async function connect(event) {
  event.preventDefault();
  if (link) return;
  const session = { controller: new AbortController(), token: "",
    videoProfile: AUDIO_ONLY, videoQueue: Promise.resolve() };
  link = session;
  ui.code.disabled = true;
  ui.pair.querySelector("button").disabled = true;
  status("Connecting");
  try {
    const AudioEngine = window.AudioContext || window.webkitAudioContext;
    audio = new AudioEngine({ latencyHint: "interactive", sampleRate: 48000 });
    monitor = audio.createGain();
    monitor.gain.value = ui.monitor.checked ? 1 : 0;
    monitor.connect(audio.destination);
    output = audio.createMediaStreamDestination();
    await audio.resume();
    const paired = await fetch("/pair", { method: "POST",
      headers: { "X-Nout-Code": ui.code.value.trim() }, signal: session.controller.signal });
    if (!paired.ok) throw new Error(await paired.text() || "Pairing failed");
    session.token = await paired.text();
    const source = await fetch("/stream", { headers: { "X-Nout-Token": session.token },
      cache: "no-store", signal: session.controller.signal });
    if (!source.ok) throw new Error(await source.text() || "Capture stream unavailable");
    ui.pair.hidden = true;
    ui.controls.hidden = false;
    showPreview();
    status("Connected over USB");
    buttons();
    requestVideoMode();
    await readStream(session, source);
    if (link === session) disconnect("USB capture ended");
  } catch (error) {
    if (link === session) disconnect(error.message || "USB capture disconnected");
  }
}

async function transport() {
  const session = link;
  if (!session || pressedTransport) return;
  pressedTransport = true;
  buttons();
  try {
    const response = await fetch("/transport", { method: "POST", signal: session.controller.signal,
      headers: { "X-Nout-Token": session.token, "X-Nout-Play": running ? "0" : "1" } });
    if (!response.ok) throw new Error("Transport request failed");
  } catch (error) {
    if (link === session) status(error.message);
  } finally {
    if (link === session) { pressedTransport = false; buttons(); }
  }
}

function download(payload, extension) {
  const url = URL.createObjectURL(payload);
  const item = document.createElement("a");
  item.href = url;
  item.download = "NOUT-" + new Date().toISOString().replace(/[:.]/g, "-") + "." + extension;
  document.body.appendChild(item);
  item.click();
  item.remove();
  setTimeout(() => URL.revokeObjectURL(url), 60_000);
}

function startVideo() {
  if (!link || !MP4_FORMAT || waitingVideo || recorder || wav) return;
  waitingVideo = setTimeout(() => {
    cancelVideoStart();
    requestVideoMode();
    status("Timed out waiting for the full-resolution NOUT screen.");
  }, 10_000);
  status("Preparing full-resolution recording");
  buttons();
  requestVideoMode();
}

function cancelVideoStart() {
  if (!waitingVideo) return;
  clearTimeout(waitingVideo);
  waitingVideo = null;
  buttons();
}

function beginVideo() {
  cancelVideoStart();
  let videoTrack;
  try {
    const screen = ui.screen.captureStream(VIDEO_FPS);
    [videoTrack] = screen.getVideoTracks();
    const track = output.stream.getAudioTracks()[0];
    const media = new MediaRecorder(new MediaStream([videoTrack, track]), {
      mimeType: MP4_FORMAT, videoBitsPerSecond: 14_000_000, audioBitsPerSecond: 192_000
    });
    const take = { media, videoTrack, session: link, audio, chunks: [], closeOnStop: false, failed: false };
    media.ondataavailable = event => { if (event.data.size) take.chunks.push(event.data); };
    media.onstop = () => {
      videoTrack.stop();
      const mime = media.mimeType || MP4_FORMAT;
      const saved = !take.failed && take.chunks.length && mime.startsWith("video/mp4");
      if (saved) download(new Blob(take.chunks, { type: mime }), "mp4");
      if (recorder === take) recorder = null;
      if (take.closeOnStop && take.audio.state !== "closed") void take.audio.close();
      if (link === take.session) {
        requestVideoMode();
        status(saved ? "MP4 with stereo audio saved" : "The browser could not save this MP4.");
        updateMeters();
      }
      buttons();
    };
    media.onerror = () => {
      take.failed = true;
      status("The browser could not continue recording MP4.");
    };
    media.start(1000);
    recorder = take;
    status("Recording " + ui.screen.width + " × " + ui.screen.height + " MP4");
    buttons();
    updateMeters();
  } catch (error) {
    if (videoTrack) videoTrack.stop();
    requestVideoMode();
    status(error.message || "MP4 recording could not start");
  }
}

function startWav() {
  if (!link || !rate || waitingVideo || recorder || wav) return;
  wav = { rate, bytes: 0, blocks: [] };
  status("Recording stereo WAV");
  buttons();
}

function finishWav() {
  const take = wav;
  wav = null;
  if (!take) return;
  if (!take.bytes) { status("No audio was received for this take."); buttons(); return; }
  const header = new ArrayBuffer(44), w = new DataView(header);
  w.setUint32(0, 0x52494646);
  w.setUint32(4, take.bytes + 36, true);
  w.setUint32(8, 0x57415645);
  w.setUint32(12, 0x666d7420);
  w.setUint32(16, 16, true);
  w.setUint16(20, 1, true);
  w.setUint16(22, 2, true);
  w.setUint32(24, take.rate, true);
  w.setUint32(28, take.rate * 4, true);
  w.setUint16(32, 4, true);
  w.setUint16(34, 16, true);
  w.setUint32(36, 0x64617461);
  w.setUint32(40, take.bytes, true);
  download(new Blob([header, ...take.blocks], { type: "audio/wav" }), "wav");
  if (link) status("Stereo WAV saved");
  buttons();
}

function stopRecording() {
  if (waitingVideo) {
    cancelVideoStart();
    requestVideoMode();
    if (link) status("MP4 recording canceled");
  } else if (recorder && recorder.media.state !== "inactive") recorder.media.stop();
  else if (wav) finishWav();
}

ui.pair.addEventListener("submit", connect);
ui.transport.addEventListener("click", transport);
ui.monitor.addEventListener("change", () => {
  if (monitor) monitor.gain.setTargetAtTime(ui.monitor.checked ? 1 : 0, audio.currentTime, .01);
});
ui.preview.addEventListener("change", () => {
  showPreview();
  requestVideoMode();
});
if (!MP4_FORMAT) ui.video.title = "MP4 recording requires a browser with H.264 and AAC encoding.";
ui.video.addEventListener("click", startVideo);
ui.wav.addEventListener("click", startWav);
ui.stop.addEventListener("click", stopRecording);
ui.disconnect.addEventListener("click", () => disconnect("Disconnected"));
