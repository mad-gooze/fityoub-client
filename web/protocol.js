// FitYouB / IVC scale framing, taken from the official app's measure screen.
// Service 0000fee0, write 0000fee2, notify 0000fee4. Names start with "IVC".

export const FEE0 = "0000fee0-0000-1000-8000-00805f9b34fb";
export const FEE2 = "0000fee2-0000-1000-8000-00805f9b34fb";
export const FEE4 = "0000fee4-0000-1000-8000-00805f9b34fb";

const DIVISORS = { 0: 1, 1: 10, 2: 100, 3: 1000, 4: 20, 5: 200 };
const PARTS = { 2: "leftArm", 3: "rightArm", 4: "leftLeg", 5: "rightLeg", 10: "trunk" };
const FREQS = { 2: "z20", 5: "z100" };

export function xorChecksum(bytes) {
  let x = 0;
  for (const b of bytes) x ^= b & 0xff;
  return x & 0xff;
}

export function withChecksum(bytes) {
  const out = Array.from(bytes, (b) => b & 0xff);
  out.push(xorChecksum(out));
  return out;
}

export function ageFromBirthday(iso, today = new Date()) {
  const born = new Date(iso);
  if (Number.isNaN(born.getTime())) return null;
  let age = today.getFullYear() - born.getFullYear();
  const month = today.getMonth() - born.getMonth();
  if (month < 0 || (month === 0 && today.getDate() < born.getDate())) age -= 1;
  return age;
}

export function userInfoFrame({ sex, heightCm, age, unit }) {
  const sexByte = sex === "male" ? 1 : 0;
  const unitByte = unit === "lb" ? 0x22 : 0x20;
  return withChecksum([
    0xfd, 0x12, 0xc1, 0x00, 0x01, 0x00,
    sexByte, heightCm & 0xff, age & 0xff, 0x00, unitByte,
    0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
  ]);
}

export function decodeWeight(raw, divisorCode) {
  const divisor = DIVISORS[divisorCode];
  if (!divisor) return null;
  if (raw < 1000) return raw / divisor;
  const tenths = Math.floor((raw + 5) / 10);
  const den = Math.floor(divisor / 10);
  if (!den) return raw / divisor;
  return tenths / den;
}

export function kgToLb(kg) {
  return kg * 2.20462262185;
}

function u32(bytes, offset) {
  return (
    ((bytes[offset] << 24) |
      (bytes[offset + 1] << 16) |
      (bytes[offset + 2] << 8) |
      bytes[offset + 3]) >>>
    0
  );
}

function emptyImpedance() {
  const side = () => ({
    leftArm: null,
    rightArm: null,
    leftLeg: null,
    rightLeg: null,
    trunk: null,
  });
  return { z20: side(), z100: side() };
}

function impedanceComplete(imp) {
  for (const freq of ["z20", "z100"]) {
    for (const part of Object.values(PARTS)) {
      if (imp[freq][part] == null) return false;
    }
  }
  return true;
}

export function weightFrame({ raw, flags, divisorCode = 2, unitCode = 0, seq = 1 }) {
  const divByte = ((divisorCode & 0xf) << 4) | (unitCode & 0xf);
  return withChecksum([
    0xfa, 0x0c, 0xd0, flags & 0xff, seq & 0xff, divByte,
    (raw >> 8) & 0xff, raw & 0xff, 0, 0, 0,
  ]);
}

export class ScaleSession {
  constructor(profile) {
    this.profile = profile;
    this.userFrame = userInfoFrame(profile);
    this.userInfoStarted = false;
    this.userInfoStopped = false;
    this.userInfoNext = 0;
    this.outbox = [];
    this.liveKg = null;
    this.lockedKg = null;
    this.stable = false;
    this.heart = null;
    this.done = false;
    this.weightOnly = false;
    this.fatRequested = false;
    this.fatAcked = false;
    this.heartRequested = false;
    this.heartAcked = false;
    this.impedance = emptyImpedance();
    this.segmentCount = 0;
  }

  ingest(bytes, now = Date.now()) {
    const data = bytes instanceof Uint8Array ? bytes : Uint8Array.from(bytes);
    if (data.length >= 3 && data[0] === 0xfa) this.#handle(data);
    return this.pollWrites(now);
  }

  pollWrites(now = Date.now()) {
    const out = [];
    if (this.userInfoStarted && !this.userInfoStopped && now >= this.userInfoNext) {
      out.push(this.userFrame);
      this.userInfoNext = now + 200;
    }
    if (this.outbox.length) {
      out.push(...this.outbox);
      this.outbox = [];
    }
    return out;
  }

  #queue(bytes) {
    this.outbox.push(withChecksum(bytes));
  }

  #handle(bytes) {
    if (!this.userInfoStarted) {
      this.userInfoStarted = true;
      this.userInfoNext = 0;
    }
    if (bytes[1] === 0x09) this.userInfoStopped = true;

    const cmd = bytes[2];
    const flags = bytes[3] ?? 0;
    const bit0 = !!(flags & 0x01);
    const bit1 = !!(flags & 0x02);
    const bit7 = !!(flags & 0x80);

    if (cmd === 0xd0 && bytes.length >= 8) {
      const raw = (bytes[6] << 8) | bytes[7];
      const divisorCode = (bytes[5] >> 4) & 0xf;
      const kg = decodeWeight(raw, divisorCode);
      if (kg != null && kg > 0) {
        this.liveKg = kg;
        if (bit0 && kg >= 1 && kg !== this.lockedKg) {
          this.lockedKg = kg;
          this.stable = true;
          this.#queue([0xfd, 0x07, 0xd0, 0x01, 0x00, 0x00]);
        }
        if (!bit0) this.stable = false;
      }
      if (!bit1 && bit7 && this.lockedKg >= 1 && !this.done) {
        this.weightOnly = true;
        this.done = true;
      }
    }

    if (cmd === 0xd1 && bit0 && !this.fatRequested) {
      this.fatRequested = true;
      this.#queue([0xfd, 0x08, 0xd1, 0x00, 0x11, 0x00, 0x00]);
    }
    if (cmd === 0xd1 && bit0 && this.fatRequested && bytes[5] !== 0 && bytes.length >= 16) {
      this.#readImpedance(bytes, 6);
      this.#readImpedance(bytes, 11);
      this.segmentCount = this.#countSegments();
      if (!impedanceComplete(this.impedance)) {
        this.#queue([0xfd, 0x08, 0xd1, 0x00, bytes[4], 0x00, 0x00]);
      } else if (bit1 && !this.fatAcked) {
        this.fatAcked = true;
        this.#queue([0xfd, 0x08, 0xd1, 0x01, bytes[4], 0x00, 0x00]);
      }
    }

    if (cmd === 0xd2 && bit1 && !this.heartRequested) {
      this.heartRequested = true;
      this.#queue([0xfd, 0x07, 0xd2, 0x00, 0x00, 0x00]);
    }
    if (cmd === 0xd2 && bit1 && bit7 && this.heartRequested && bytes.length > 5) {
      const bpm = bytes[5];
      if (bpm >= 1 && bpm <= 300) this.heart = bpm;
      if (!this.heartAcked) {
        this.heartAcked = true;
        this.#queue([0xfd, 0x07, 0xd2, 0x01, 0x00, 0x00]);
        if (this.lockedKg >= 1) this.done = true;
      }
    }
  }

  #readImpedance(bytes, offset) {
    const meta = bytes[offset];
    const freq = FREQS[(meta >> 4) & 0xf];
    const part = PARTS[meta & 0xf];
    if (!freq || !part) return;
    this.impedance[freq][part] = u32(bytes, offset + 1);
  }

  #countSegments() {
    let n = 0;
    for (const freq of ["z20", "z100"]) {
      for (const value of Object.values(this.impedance[freq])) {
        if (value != null) n += 1;
      }
    }
    return n;
  }
}
