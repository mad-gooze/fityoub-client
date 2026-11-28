import assert from "node:assert/strict";
import test from "node:test";
import { dataPointName, heartPoint, sampleTime, weightPoint } from "./health.js";

test("weight point uses grams and a local UTC offset", () => {
  const date = new Date("2026-11-28T10:00:00.000Z");
  const point = weightPoint(70.5, date, "Still scale");
  assert.equal(point.weight.weightGrams, 70500);
  assert.equal(point.weight.notes, "Still scale");
  assert.equal(point.weight.sampleTime.physicalTime, date.toISOString());
  assert.match(point.weight.sampleTime.utcOffset, /^-?\d+s$/);
  assert.deepEqual(sampleTime(date).utcOffset, point.weight.sampleTime.utcOffset);
});

test("heart rate is a string in beats per minute from the feet", () => {
  const point = heartPoint(72, new Date("2026-11-28T10:00:00.000Z"));
  assert.equal(point.heartRate.beatsPerMinute, "72");
  assert.equal(point.heartRate.metadata.sensorLocation, "FOOT");
});

test("data point names are taken from a finished operation", () => {
  assert.equal(
    dataPointName({
      name: "operations/abc",
      done: true,
      response: { name: "users/me/dataTypes/weight/dataPoints/w1" },
    }),
    "users/me/dataTypes/weight/dataPoints/w1",
  );
  assert.equal(dataPointName({ name: "operations/abc", done: false }), null);
});
