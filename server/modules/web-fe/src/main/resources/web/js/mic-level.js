// The gain-bar level: how many segments of the meter are lit for a level, how
// many segments the meter has, the level an analyser reads, the meter of one take
// that measures it from the room, and the strength of the glow that follows it.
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

// The bar's bounds in dBFS: with no zero point given the level is 0 at the floor and
// below it, and it is 1 at the ceiling and above it. They are the app's own bounds.
const FLOOR_DBFS = -60;
const CEILING_DBFS = -6;

// The level of the samples an analyser holds: the root mean square of its
// time-domain samples in dBFS, mapped linearly from the zero point up to the ceiling
// and clamped to 0..1. A missing analyser reads 0, and silence reads 0. The zero
// point is the floor, or what zeroOf answers for the dBFS that is read.
export function levelOf(analyser, zeroOf = () => FLOOR_DBFS) {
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
  const zero = zeroOf(dbfs);
  const level = (dbfs - zero) / (CEILING_DBFS - zero);
  return level > 1 ? 1 : (level < 0 ? 0 : level);
}

// The app's numbers for the noise floor and for the pace of the shown value (NoiseFloor.kt and LevelMeter.kt).
const SAMPLE_RATE_HZ = 16000;
const STEP_SAMPLES = 1067;
const SEED_SAMPLES = 8000;
const FALL_DB_PER_SECOND = 30;
const RISE_DB_PER_SECOND = 1;
const MARGIN_DB = 8;
const MIN_SPAN_DB = 12;
const FALL_STEPS = 12;

// The meter of one take. It measures from the room, as the app does, so a steady noise lights no bar. The floor of
// the room is the lower median of the first half second and then follows the level, quickly down and slowly up; the
// bar starts a margin above it. The shown value moves about fifteen times a second and falls by a small step at most.
// The clock is handed in and answers milliseconds; a new take makes a new meter.
export function createRoomMeter(now) {
  const stepSeconds = STEP_SAMPLES / SAMPLE_RATE_HZ;
  const seed = [];
  let floor = null;
  let shown = 0;
  let last = null;
  let owed = 0;
  let counted = 0;

  // Moves the floor for one level in dBFS and answers the zero point of the bar.
  function zeroOf(dbfs) {
    if (counted < SEED_SAMPLES / SAMPLE_RATE_HZ) {
      seed.push(dbfs);
      floor = [...seed].sort((a, b) => a - b)[Math.floor((seed.length - 1) / 2)];
    } else if (floor === null) {
      floor = dbfs;
    } else if (dbfs < floor) {
      floor = Math.max(dbfs, floor - FALL_DB_PER_SECOND * stepSeconds);
    } else {
      floor = Math.min(dbfs, floor + RISE_DB_PER_SECOND * stepSeconds);
    }
    floor = Math.max(floor, FLOOR_DBFS);
    return Math.min(floor + MARGIN_DB, CEILING_DBFS - MIN_SPAN_DB);
  }

  // The value to show for the analyser. Between two steps it is the value of the step before.
  function read(analyser) {
    const at = now();
    if (last !== null) {
      owed += (at - last) / 1000;
      counted += (at - last) / 1000;
    }
    const first = last === null;
    last = at;
    if (!first && owed < stepSeconds) return shown;
    owed %= stepSeconds;
    const level = levelOf(analyser, zeroOf);
    // At the start of a take the analyser is hardly filled, so its first reading does not count for the room.
    if (first) { seed.length = 0; floor = null; }
    shown = Math.max(level, shown - 1 / FALL_STEPS);
    return shown;
  }

  return { read };
}

// The glow follows the level gently, as the app's does: at fifteen steps a second it takes 0.35 of the gap when
// the level rises and 0.08 when it falls. The page draws at its own rate, so the share of the gap follows the time.
const APP_STEPS_PER_SECOND = 15;
const RISE = 0.35;
const FALL = 0.08;

// The smoothed level after the seconds given. A level that is not a number reads as silence, and a time that is
// not above zero changes nothing.
export function smoothLevel(previous, level, seconds) {
  if (!(seconds > 0)) return previous;
  const target = Number.isFinite(level) ? level : 0;
  const share = target > previous ? RISE : FALL;
  return previous + (target - previous) * (1 - (1 - share) ** (seconds * APP_STEPS_PER_SECOND));
}

// The strength of the glow for a smoothed level: 0.6 at silence and full strength at the top, as in the app.
const QUIET_STRENGTH = 0.6;
export function glowStrength(smoothed) {
  return QUIET_STRENGTH + (1 - QUIET_STRENGTH) * Math.min(1, Math.max(0, smoothed));
}
