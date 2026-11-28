import assert from "node:assert/strict";
import test from "node:test";
import {
  ScaleSession,
  decodeWeight,
  kgToLb,
  userInfoFrame,
  weightFrame,
  xorChecksum,
} from "./protocol.js";

test("user info frame matches the FitYouB handshake", () => {
  const frame = userInfoFrame({ sex: "female", heightCm: 170, age: 34, unit: "kg" });
  assert.equal(frame.length, 18);
  assert.deepEqual(frame.slice(0, 11), [0xfd, 0x12, 0xc1, 0x00, 0x01, 0x00, 0x00, 170, 34, 0x00, 0x20]);
  assert.equal(frame[17], xorChecksum(frame.slice(0, 17)));
  const maleLb = userInfoFrame({ sex: "male", heightCm: 180, age: 40, unit: "lb" });
  assert.equal(maleLb[6], 0x01);
  assert.equal(maleLb[10], 0x22);
});

test("decodes 70.5 kg from a 0.01 kg raw value", () => {
  assert.equal(decodeWeight(7050, 2), 70.5);
  assert.equal(decodeWeight(705, 1), 70.5);
  assert.ok(Math.abs(kgToLb(70.5) - 155.426) < 0.001);
});

test("stable weight locks and requests the official ack", () => {
  const session = new ScaleSession({ sex: "female", heightCm: 170, age: 34, unit: "kg" });
  const first = session.ingest(weightFrame({ raw: 7000, flags: 0x00 }), 1_000);
  assert.equal(first[0][2], 0xc1);
  assert.equal(session.liveKg, 70);
  assert.equal(session.stable, false);

  const stable = session.ingest(weightFrame({ raw: 7050, flags: 0x01 }), 1_050);
  assert.equal(session.lockedKg, 70.5);
  assert.equal(session.stable, true);
  const ack = stable.find((frame) => frame[2] === 0xd0);
  assert.deepEqual(ack, [0xfd, 0x07, 0xd0, 0x01, 0x00, 0x00, 0x2b]);
});

test("a finished weight-only packet ends the session", () => {
  const session = new ScaleSession({ sex: "male", heightCm: 180, age: 40, unit: "kg" });
  session.ingest(weightFrame({ raw: 7050, flags: 0x01 }), 1_000);
  session.ingest(weightFrame({ raw: 7050, flags: 0x81 }), 1_200);
  assert.equal(session.done, true);
  assert.equal(session.weightOnly, true);
});

test("heart rate is acknowledged and stored", () => {
  const session = new ScaleSession({ sex: "female", heightCm: 170, age: 34, unit: "kg" });
  session.ingest(weightFrame({ raw: 7050, flags: 0x01 }), 1_000);
  const packet = new Uint8Array([0xfa, 0x0a, 0xd2, 0x83, 0x01, 72, 0, 0, 0]);
  const writes = session.ingest(packet, 2_000);
  assert.equal(session.heart, 72);
  assert.equal(session.done, true);
  const start = writes.find((frame) => frame[2] === 0xd2 && frame[3] === 0x00);
  const ack = writes.find((frame) => frame[2] === 0xd2 && frame[3] === 0x01);
  assert.ok(start);
  assert.ok(ack);
});
