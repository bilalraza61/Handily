const UNITS = ['B', 'KB', 'MB', 'GB', 'TB'];
const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;

type Sized = { size: number | null };

/** Counts in thousands, like Android's own file manager. */
export function formatBytes(bytes: number): string {
  let value = bytes;
  let unit = 0;
  while (Math.round(value) >= 1000 && unit < UNITS.length - 1) {
    value /= 1000;
    unit++;
  }
  const digits = unit === 0 || value >= 100 ? 0 : value >= 10 ? 1 : 2;
  // Where the line is too short, the unit must not end up alone on the next one.
  return `${Number(value.toFixed(digits))}\u00A0${UNITS[unit]}`;
}

export function formatCount(count: number): string {
  return count === 1 ? '1 file' : `${count} files`;
}

/** "3 files, 48 MB". Leaves the size out when it is not known for every file. */
export function formatFiles(files: Sized[]): string {
  const bytes = totalBytes(files);
  return bytes === null ? formatCount(files.length) : `${formatCount(files.length)}, ${formatBytes(bytes)}`;
}

export function totalBytes(files: Sized[]): number | null {
  let total = 0;
  for (const { size } of files) {
    if (size === null) return null;
    total += size;
  }
  return total;
}

/** From 0 to 1. Goes by the number of files when their sizes are not known. */
export function transferProgress(files: Sized[], bytes: number, completeFiles: number): number {
  if (completeFiles >= files.length) return 1;
  const total = totalBytes(files);
  return total ? Math.min(bytes / total, 1) : completeFiles / files.length;
}

export function formatTime(time: number, now = Date.now()): string {
  const age = now - time;
  if (age < MINUTE) return 'Just now';
  if (age < HOUR) return `${Math.floor(age / MINUTE)} min ago`;
  const days = Math.round((startOfDay(now) - startOfDay(time)) / DAY);
  if (days === 0) return 'Today';
  if (days === 1) return 'Yesterday';
  return new Date(time).toLocaleDateString(undefined, { day: 'numeric', month: 'long' });
}

function startOfDay(time: number): number {
  return new Date(time).setHours(0, 0, 0, 0);
}
