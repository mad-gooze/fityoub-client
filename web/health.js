// Google Health API payloads. Apple Health has no browser API, so it is not here.

export const HEALTH_SCOPE =
  "https://www.googleapis.com/auth/googlehealth.health_metrics_and_measurements.writeonly";

export function sampleTime(date) {
  const offsetSeconds = -date.getTimezoneOffset() * 60;
  return {
    physicalTime: date.toISOString(),
    utcOffset: `${offsetSeconds}s`,
  };
}

export function weightPoint(kg, date, notes) {
  const grams = Math.round(kg * 1000);
  if (!(grams >= 0 && grams <= 1_000_000)) {
    throw new Error("Weight is outside the range Google Health accepts");
  }
  const weight = { sampleTime: sampleTime(date), weightGrams: grams };
  if (notes) weight.notes = notes;
  return { weight };
}

export function heartPoint(bpm, date) {
  const beats = Math.round(bpm);
  if (!(beats >= 1 && beats <= 300)) {
    throw new Error("Heart rate is outside the range Google Health accepts");
  }
  return {
    heartRate: {
      sampleTime: sampleTime(date),
      beatsPerMinute: String(beats),
      metadata: { motionContext: "SEDENTARY", sensorLocation: "FOOT" },
    },
  };
}

export function dataPointName(body) {
  if (!body || typeof body !== "object") return null;
  if (typeof body.name === "string" && body.name.includes("/dataPoints/")) return body.name;
  const nested = body.response;
  if (typeof nested?.name === "string" && nested.name.includes("/dataPoints/")) return nested.name;
  return null;
}

export function operationName(body) {
  if (typeof body?.name === "string" && body.name.startsWith("operations/")) return body.name;
  return null;
}
