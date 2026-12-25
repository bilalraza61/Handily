import AsyncStorage from '@react-native-async-storage/async-storage';

import HandilyTransfer from '@modules/handily-transfer';

import { addReceived, canContinue, clearHistory, forgetOldFiles, loadHistory, removeFromHistory, saveSent } from '@/lib/history';

jest.mock('@modules/handily-transfer', () => ({
  __esModule: true,
  default: { getUnfinished: jest.fn(async () => []), deleteUnfinished: jest.fn(), keepAccess: jest.fn() },
}));
const native = jest.mocked(HandilyTransfer);

const files = [{ name: 'a.jpg', size: 1, uri: 'content://a' }];
const add = (peer: string) => addReceived(peer, files);

beforeEach(() => clearHistory());

it('lists the latest transfer first', async () => {
  await add('Pixel 7');
  await add('Galaxy A52');
  expect((await loadHistory()).map(({ peer }) => peer)).toEqual(['Galaxy A52', 'Pixel 7']);
});

it('keeps both when two phones finish at the same moment', async () => {
  add('Pixel 7');
  add('Galaxy A52');
  expect(await loadHistory()).toHaveLength(2);
});

it('forgets the oldest transfers', async () => {
  for (let i = 0; i < 35; i++) add(`Phone ${i}`);
  const history = await loadHistory();
  expect(history).toHaveLength(30);
  expect(history.at(-1)?.peer).toBe('Phone 5');
});

it('starts over when the stored history is damaged', async () => {
  await AsyncStorage.setItem('history', '{not json');
  expect(await loadHistory()).toEqual([]);
  await add('Pixel 7');
  expect(await loadHistory()).toHaveLength(1);
});

it('replaces the note about a transfer that stopped, until it is complete', async () => {
  await saveSent('Pixel 7', files, 0.2, false);
  await saveSent('Pixel 7', files, 0.7, false);
  await saveSent('Galaxy A52', files, 0.1, false);
  expect((await loadHistory()).map(({ peer, stopped }) => [peer, stopped?.progress])).toEqual([
    ['Galaxy A52', 0.1],
    ['Pixel 7', 0.7],
  ]);

  await saveSent('Pixel 7', files, 1, true);
  await saveSent('Pixel 7', files, 0.3, false);
  const pixel = (await loadHistory()).filter(({ peer }) => peer === 'Pixel 7');
  expect(pixel.map(({ stopped }) => stopped?.progress)).toEqual([0.3, undefined]);
});

it('never says 100% about a transfer that stopped', async () => {
  await saveSent('Pixel 7', files, 1, false);
  expect((await loadHistory())[0].stopped?.progress).toBe(0.99);
});

it('lists unfinished files on this phone among the others, and deletes them', async () => {
  await add('Pixel 7');
  const unfinished = {
    id: 'x',
    time: Date.now() + 1,
    senderName: 'Galaxy A52',
    receivedBytes: 7,
    files: [{ name: 'film.mp4', size: 10, uri: null }],
  };
  native.getUnfinished.mockResolvedValueOnce([unfinished]);
  const [first, second] = await loadHistory();
  expect(first).toMatchObject({ id: 'x', direction: 'received', peer: 'Galaxy A52', stopped: { progress: 0.7 } });
  expect(second.peer).toBe('Pixel 7');

  await removeFromHistory(first);
  expect(native.deleteUnfinished).toHaveBeenCalledWith(['x']);
  await removeFromHistory(second);
  expect(await loadHistory()).toEqual([]);

  native.getUnfinished.mockResolvedValueOnce([unfinished]);
  await clearHistory();
  expect(native.deleteUnfinished).toHaveBeenCalledTimes(2);
});

it('cannot continue after a week, and then lets go of the files', async () => {
  await saveSent('Pixel 7', files, 0.5, false);
  const [entry] = await loadHistory();
  expect(canContinue(entry)).toBe(true);
  expect(canContinue(entry, Date.now() + 8 * 24 * 60 * 60_000)).toBe(false);

  await forgetOldFiles([{ name: 'b.jpg', size: 1, uri: 'content://b' }]);
  expect(native.keepAccess).toHaveBeenLastCalledWith(['content://a', 'content://b']);
  await saveSent('Pixel 7', files, 1, true);
  await forgetOldFiles([]);
  expect(native.keepAccess).toHaveBeenLastCalledWith([]);
});
