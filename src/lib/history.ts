import AsyncStorage from '@react-native-async-storage/async-storage';
import HandilyTransfer, { type LocalFile, type UnfinishedTransfer } from '@modules/handily-transfer';

import { transferProgress } from '@/lib/format';

export type HistoryFile = { name: string; size: number | null; uri: string | null };

export type HistoryEntry = {
  id: string;
  direction: 'sent' | 'received';
  /** The name of the other phone. */
  peer: string;
  time: number;
  files: HistoryFile[];
  /** Only there when the transfer broke off. */
  stopped?: {
    /** From 0 to 1. */
    progress: number;
    /** What this phone was sending. Empty when it was receiving. */
    uris: string[];
  };
};

const KEY = 'history';
const MAX_ENTRIES = 30;
const MAX_FILES_PER_ENTRY = 200;

/** The last data counts as sent when it leaves this app, but some of it may still be on its way. */
const MOST_BEFORE_THE_END = 0.99;

/** After that, the receiving phone deletes what it has. */
const CONTINUES_FOR_MS = 7 * 24 * 60 * 60_000;

/** Changes wait for each other, so two phones that finish at the same moment both end up in the list. */
let lastChange: Promise<void> = Promise.resolve();

/** The latest transfer first, including the ones that stopped before everything was here. */
export async function loadHistory(): Promise<HistoryEntry[]> {
  await lastChange;
  const [entries, unfinished] = await Promise.all([read(), HandilyTransfer.getUnfinished().catch(() => [])]);
  return [...entries, ...unfinished.map(describeUnfinished)].sort((a, b) => b.time - a.time);
}

export function addReceived(peer: string, files: HistoryFile[]): Promise<void> {
  return add({ direction: 'received', peer, files });
}

/**
 * Notes how far a phone has got with the files, from 0 to 1. Replaces the last note about the same files and phone,
 * unless that transfer was complete.
 */
export function saveSent(peer: string, files: LocalFile[], progress: number, isDone: boolean): Promise<void> {
  const uris = files.map(({ uri }) => uri);
  const isSame = (entry: HistoryEntry) => entry.peer === peer && entry.stopped?.uris.join() === uris.join();
  return add(
    {
      direction: 'sent',
      peer,
      files: files.map(({ name, size }) => ({ name, size, uri: null })),
      stopped: isDone ? undefined : { progress: Math.min(progress, MOST_BEFORE_THE_END), uris },
    },
    isSame,
  );
}

/** Notes the files that a browser has loaded or sent so far. Replaces the last note about the same visit. */
export function saveVisit(id: string, peer: string, direction: HistoryEntry['direction'], files: HistoryFile[]) {
  const time = Date.now();
  const entry = { id, peer, direction, time, files: files.slice(0, MAX_FILES_PER_ENTRY) };
  return change((entries) => [entry, ...entries.filter((old) => old.id !== id)].slice(0, MAX_ENTRIES));
}

export function canContinue({ stopped, time }: HistoryEntry, now = Date.now()): boolean {
  return stopped !== undefined && now - time < CONTINUES_FOR_MS;
}

/** Also deletes the unfinished files of a transfer that stopped. Complete ones stay. */
export async function removeFromHistory({ id, direction, stopped }: HistoryEntry): Promise<void> {
  if (stopped && direction === 'received') return HandilyTransfer.deleteUnfinished([id]);
  return change((entries) => entries.filter((entry) => entry.id !== id));
}

export async function clearHistory(): Promise<void> {
  const unfinished = await HandilyTransfer.getUnfinished().catch(() => []);
  if (unfinished.length > 0) await HandilyTransfer.deleteUnfinished(unfinished.map(({ id }) => id));
  await change(() => []);
}

/** Android only lets an app remember a limited number of files, so this gives up the ones that nobody continues. */
export async function forgetOldFiles(current: LocalFile[]): Promise<void> {
  await lastChange;
  const stopped = (await read()).filter((entry) => canContinue(entry)).flatMap(({ stopped }) => stopped!.uris);
  await HandilyTransfer.keepAccess([...stopped, ...current.map(({ uri }) => uri)]);
}

function describeUnfinished({ id, time, senderName, receivedBytes, files }: UnfinishedTransfer): HistoryEntry {
  const complete = files.filter(({ uri }) => uri !== null).length;
  return {
    id,
    direction: 'received',
    peer: senderName,
    time,
    files: files.slice(0, MAX_FILES_PER_ENTRY),
    stopped: { progress: transferProgress(files, receivedBytes, complete), uris: [] },
  };
}

function add(entry: Omit<HistoryEntry, 'id' | 'time'>, replaces: (entry: HistoryEntry) => boolean = () => false) {
  const time = Date.now();
  return change((entries) => {
    const added = { ...entry, id: `${time}-${entries.length}`, time, files: entry.files.slice(0, MAX_FILES_PER_ENTRY) };
    return [added, ...entries.filter((old) => !replaces(old))].slice(0, MAX_ENTRIES);
  });
}

/** The history is a convenience. Trouble with it must never get in the way of a transfer. */
function change(action: (entries: HistoryEntry[]) => HistoryEntry[]): Promise<void> {
  lastChange = lastChange
    .then(async () => AsyncStorage.setItem(KEY, JSON.stringify(action(await read()))))
    .catch((error) => console.warn('Could not update the history', error));
  return lastChange;
}

async function read(): Promise<HistoryEntry[]> {
  try {
    return JSON.parse((await AsyncStorage.getItem(KEY)) ?? '[]');
  } catch {
    return [];
  }
}
