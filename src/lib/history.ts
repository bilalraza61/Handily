import AsyncStorage from '@react-native-async-storage/async-storage';

export type HistoryFile = { name: string; size: number | null; uri: string | null };

export type HistoryEntry = {
  id: string;
  direction: 'sent' | 'received';
  /** The name of the other phone. */
  peer: string;
  time: number;
  files: HistoryFile[];
};

const KEY = 'history';
const MAX_ENTRIES = 30;
const MAX_FILES_PER_ENTRY = 200;

/** Changes wait for each other, so two phones that finish at the same moment both end up in the list. */
let lastChange: Promise<void> = Promise.resolve();

export async function loadHistory(): Promise<HistoryEntry[]> {
  await lastChange;
  return read();
}

export function addToHistory(entry: Omit<HistoryEntry, 'id' | 'time'>): Promise<void> {
  const time = Date.now();
  return change(async () => {
    const entries = await read();
    const id = `${time}-${entries.length}`;
    const added = { ...entry, id, time, files: entry.files.slice(0, MAX_FILES_PER_ENTRY) };
    await AsyncStorage.setItem(KEY, JSON.stringify([added, ...entries].slice(0, MAX_ENTRIES)));
  });
}

export function clearHistory(): Promise<void> {
  return change(() => AsyncStorage.removeItem(KEY));
}

/** The history is a convenience. Trouble with it must never get in the way of a transfer. */
function change(action: () => Promise<void>): Promise<void> {
  lastChange = lastChange.then(action).catch((error) => console.warn('Could not update the history', error));
  return lastChange;
}

async function read(): Promise<HistoryEntry[]> {
  try {
    return JSON.parse((await AsyncStorage.getItem(KEY)) ?? '[]');
  } catch {
    return [];
  }
}
