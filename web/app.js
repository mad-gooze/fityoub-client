import { FEE0, FEE2, FEE4, ScaleSession, kgToLb, weightFrame } from "./protocol.js";

const KEY = "still-profile";
const $ = (id) => document.getElementById(id);

let profile = loadProfile();
let session = null;
let pollTimer = 0;
let previewTimer = 0;
let writeChar = null;
let reading = null;
let statusOverride = "";
const healthWaiters = new Map();

function loadProfile() {
  try {
    return JSON.parse(localStorage.getItem(KEY) || "") || {};
  } catch {
    return {};
  }
}

function saveProfileFromForm() {
  const sex = document.querySelector('input[name="sex"]:checked')?.value;
  profile = {
    sex,
    age: Number($("age").value),
    heightCm: Number($("height").value),
    unit: $("unit").value === "lb" ? "lb" : "kg",
  };
  localStorage.setItem(KEY, JSON.stringify(profile));
}

function profileReady() {
  return (profile.sex === "female" || profile.sex === "male")
    && profile.age >= 5 && profile.age <= 120
    && profile.heightCm >= 80 && profile.heightCm <= 230;
}

function sessionProfile() {
  return {
    sex: profile.sex,
    heightCm: Math.round(profile.heightCm),
    age: Math.round(profile.age),
    unit: profile.unit === "lb" ? "lb" : "kg",
  };
}

function hasNative() {
  return !!(window.webkit?.messageHandlers?.still || window.Still);
}

function postNative(message) {
  if (window.Still) window.Still.postMessage(JSON.stringify(message));
  else window.webkit.messageHandlers.still.postMessage(message);
}

function providerName() {
  return window.stillProvider || "health";
}

function formatWeight(kg) {
  if (kg == null || Number.isNaN(kg)) return "—";
  const value = profile.unit === "lb" ? kgToLb(kg) : kg;
  return value.toFixed(1);
}

function setBeam(mode) {
  $("beam").dataset.state = mode;
}

function render() {
  $("unit-label").textContent = profile.unit === "lb" ? "lb" : "kg";
  const kg = session?.liveKg ?? null;
  $("value").textContent = formatWeight(kg);
  const heart = session?.heart;
  $("heart").hidden = !heart;
  $("heart").textContent = heart ? `${heart} beats per minute` : "";
  if (!session) {
    setBeam("idle");
    $("status").textContent = statusOverride || "Step on the scale, then measure.";
    return;
  }
  statusOverride = "";
  if (session.done && session.stable) {
    setBeam("held");
    $("status").textContent = reading?.note || (session.heart ? "Held, with a pulse." : "Held.");
  } else if (session.stable) {
    setBeam("held");
    $("status").textContent = "Held. Stay on the scale if it is still measuring.";
  } else if (session.liveKg) {
    setBeam("settling");
    $("status").textContent = "Settling.";
  } else {
    setBeam("settling");
    $("status").textContent = "Connected. Step on when the scale is awake.";
  }
}

function stopLive() {
  clearInterval(pollTimer);
  clearInterval(previewTimer);
  pollTimer = 0;
  previewTimer = 0;
  writeChar = null;
}

async function sendFrames(frames) {
  if (!frames?.length) return;
  if (hasNative()) {
    for (const frame of frames) postNative({ cmd: "write", data: Array.from(frame) });
    return;
  }
  if (!writeChar) return;
  for (const frame of frames) {
    const data = Uint8Array.from(frame);
    if (writeChar.properties.write) await writeChar.writeValueWithResponse(data);
    else await writeChar.writeValueWithoutResponse(data);
  }
}

function currentReading() {
  if (!session?.lockedKg) return null;
  if (!reading) {
    reading = {
      id: crypto.randomUUID(),
      at: new Date().toISOString(),
      kg: session.lockedKg,
      heart: session.heart,
      weightSaved: false,
      heartSaved: false,
      note: "",
    };
  } else {
    reading.kg = session.lockedKg;
    if (session.heart) reading.heart = session.heart;
  }
  return reading;
}

const busy = new Set();

async function publish() {
  const item = currentReading();
  if (!item || !hasNative()) return;
  if (busy.has(item.id)) {
    item.again = true;
    return;
  }
  busy.add(item.id);
  try {
    do {
      item.again = false;
      await saveNative(item);
    } while (item.again);
  } finally {
    busy.delete(item.id);
  }
}

function saveNative(item) {
  const needWeight = !item.weightSaved;
  const needHeart = item.heart && !item.heartSaved;
  if (!needWeight && !needHeart) return Promise.resolve();
  item.note = `Saving to ${providerName()}…`;
  render();
  return new Promise((resolve) => {
    const timer = setTimeout(() => {
      healthWaiters.delete(item.id);
      item.note = `${providerName()} did not answer.`;
      render();
      resolve();
    }, 30000);
    healthWaiters.set(item.id, (result) => {
      clearTimeout(timer);
      if (result.ok) {
        if (needWeight) item.weightSaved = true;
        if (needHeart && result.heartId) item.heartSaved = true;
        if (needHeart && !result.heartId && result.ok && !result.error) item.heartSaved = true;
        item.note = `Saved to ${providerName()}.`;
      } else {
        item.note = result.error || `${providerName()} did not save this.`;
      }
      render();
      resolve();
    });
    postNative({
      cmd: "health",
      id: item.id,
      kg: needWeight ? item.kg : null,
      heart: needHeart ? item.heart : null,
      at: item.at,
    });
  });
}

async function onPacket(bytes) {
  const frames = session.ingest(bytes);
  await sendFrames(frames);
  render();
  if (session.done) await publish();
}

function fillForm() {
  for (const input of document.querySelectorAll('input[name="sex"]')) {
    input.checked = input.value === profile.sex;
  }
  $("age").value = profile.age || "";
  $("height").value = profile.heightCm || "";
  $("unit").value = profile.unit === "lb" ? "lb" : "kg";
}

async function measure() {
  saveProfileFromForm();
  if (!profileReady()) {
    statusOverride = "Add sex, age, and height. The scale asks for them.";
    session = null;
    render();
    return;
  }
  if (!hasNative() && !navigator.bluetooth) {
    statusOverride = "Open Still on the phone to measure. This browser cannot reach the scale.";
    render();
    return;
  }
  stopLive();
  reading = null;
  statusOverride = "";
  $("measure").disabled = true;
  $("status").textContent = "Looking for the scale. Stay on it if the screen is still blank.";
  if (hasNative()) {
    session = new ScaleSession(sessionProfile());
    pollTimer = setInterval(() => sendFrames(session.pollWrites()), 200);
    postNative({ cmd: "connect" });
    $("measure").disabled = false;
    render();
    return;
  }
  try {
    const device = await navigator.bluetooth.requestDevice({
      filters: [{ namePrefix: "IVC" }, { services: [FEE0] }],
      optionalServices: [FEE0],
    });
    const server = await device.gatt.connect();
    const service = await server.getPrimaryService(FEE0);
    const chars = await service.getCharacteristics();
    writeChar = chars.find((item) => item.uuid === FEE2);
    const notify = chars.find((item) => item.uuid === FEE4);
    if (!writeChar || !notify) throw new Error("The scale did not offer the expected characteristics");
    session = new ScaleSession(sessionProfile());
    notify.addEventListener("characteristicvaluechanged", (event) => {
      const value = event.target.value;
      onPacket(new Uint8Array(value.buffer, value.byteOffset, value.byteLength));
    });
    await notify.startNotifications();
    pollTimer = setInterval(() => sendFrames(session.pollWrites()), 200);
    device.addEventListener("gattserverdisconnected", () => {
      publish();
      stopLive();
      render();
    });
    render();
  } catch (error) {
    session = null;
    statusOverride = error.name === "NotFoundError"
      ? "No scale chosen. Step on it so the name IVC appears, then try again."
      : error.message;
    render();
  } finally {
    $("measure").disabled = false;
  }
}

function preview() {
  saveProfileFromForm();
  if (!profileReady()) {
    statusOverride = "Add sex, age, and height first.";
    render();
    return;
  }
  stopLive();
  reading = null;
  session = new ScaleSession(sessionProfile());
  const frames = [7000, 7020, 7040, 7050].map((raw, index) => weightFrame({ raw, flags: index === 3 ? 0x01 : 0x00 }));
  frames.push(weightFrame({ raw: 7050, flags: 0x81 }));
  let index = 0;
  previewTimer = setInterval(() => {
    if (index >= frames.length) {
      clearInterval(previewTimer);
      render();
      return;
    }
    session.ingest(frames[index], Date.now());
    index += 1;
    render();
  }, 450);
}

window.stillHealth = (result) => {
  const waiter = healthWaiters.get(result.id);
  if (!waiter) return;
  healthWaiters.delete(result.id);
  waiter(result);
};

window.stillOnPacket = (bytes) => {
  if (session) onPacket(new Uint8Array(bytes));
};

window.stillOnDevice = (payload) => {
  if (session) session.deviceName = payload?.name || "";
};

window.stillOnStatus = (payload) => {
  if (payload?.failed) {
    stopLive();
    session = null;
    statusOverride = payload.text || "The scale did not connect.";
    render();
    return;
  }
  if (session && !session.liveKg && payload?.text) $("status").textContent = payload.text;
};

window.stillOnDisconnect = () => {
  publish();
  stopLive();
  render();
};

$("profile").addEventListener("change", () => {
  saveProfileFromForm();
  render();
});
$("measure").addEventListener("click", measure);
$("preview").addEventListener("click", preview);
fillForm();
render();
