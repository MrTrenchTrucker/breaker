// The gain-bar level: how many segments of the meter are lit for a level, how
// many segments the meter has, and the level an analyser reads.
//
// The lit count is the app's own rule (LedMeter.lit in the overlay module): a
// level that is not a number or not above zero lights nothing, a level of one or
// more lights every segment, and anything between is the level times the
// segments, taken up to the next whole number. The segment count is never a
// number held here: the page reads it from the token --mic-meter-segments on the
// root element, and a missing or bad token gives zero, so no bar is drawn.
// Pure: it reads the root element only through the document it is given.

// The lit count, from 0 to segments, for a level from 0 (silence) to 1 (full).
export function litCount(level, segments) {
  if (typeof segments !== 'number' || !Number.isInteger(segments) || segments <= 0) return 0;
  if (typeof level !== 'number' || Number.isNaN(level) || level <= 0) return 0;
  if (level >= 1) return segments;
  return Math.min(segments, Math.max(0, Math.ceil(level * segments)));
}

// The segment count from the token on the root element: a whole number above
// zero, or zero when the token is missing or not such a number.
export function meterSegments(doc) {
  const root = doc && doc.documentElement;
  if (!root || typeof getComputedStyle !== 'function') return 0;
  const raw = String(getComputedStyle(root).getPropertyValue('--mic-meter-segments')).trim();
  if (!/^[0-9]+$/.test(raw)) return 0;
  const value = Number(raw);
  return Number.isInteger(value) && value > 0 ? value : 0;
}

// The bar's bounds in dBFS: the level is 0 at the floor and below it, and 1 at
// the ceiling and above it. They are the app's own bounds of its level bar.
const FLOOR_DBFS = -60;
const CEILING_DBFS = -6;

// The level of the samples an analyser holds: the root mean square of its
// time-domain samples in dBFS, mapped linearly from the floor up to the ceiling
// and clamped to 0..1. A missing analyser reads 0, and silence reads 0.
export function levelOf(analyser) {
  if (!analyser || typeof analyser.getFloatTimeDomainData !== 'function') return 0;
  const size = Number(analyser.fftSize);
  if (!Number.isInteger(size) || size <= 0) return 0;
  const samples = new Float32Array(size);
  analyser.getFloatTimeDomainData(samples);
  let sum = 0;
  for (let index = 0; index < samples.length; index += 1) {
    const value = Number.isFinite(samples[index]) ? samples[index] : 0;
    sum += value * value;
  }
  const rms = Math.sqrt(sum / samples.length);
  if (!Number.isFinite(rms) || rms <= 0) return 0;
  const dbfs = 20 * Math.log10(rms);
  const level = (dbfs - FLOOR_DBFS) / (CEILING_DBFS - FLOOR_DBFS);
  return level > 1 ? 1 : (level < 0 ? 0 : level);
}
