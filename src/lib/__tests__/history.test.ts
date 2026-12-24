import AsyncStorage from '@react-native-async-storage/async-storage';

import { addToHistory, clearHistory, loadHistory } from '@/lib/history';

const entry = (peer: string) => ({
  direction: 'sent' as const,
  peer,
  files: [{ name: 'a.jpg', size: 1, uri: null }],
});

beforeEach(() => clearHistory());

it('lists the latest transfer first', async () => {
  await addToHistory(entry('Pixel 7'));
  await addToHistory(entry('Galaxy A52'));
  expect((await loadHistory()).map(({ peer }) => peer)).toEqual(['Galaxy A52', 'Pixel 7']);
});

it('keeps both when two phones finish at the same moment', async () => {
  addToHistory(entry('Pixel 7'));
  addToHistory(entry('Galaxy A52'));
  expect(await loadHistory()).toHaveLength(2);
});

it('forgets the oldest transfers', async () => {
  for (let i = 0; i < 35; i++) addToHistory(entry(`Phone ${i}`));
  const history = await loadHistory();
  expect(history).toHaveLength(30);
  expect(history.at(-1)?.peer).toBe('Phone 5');
});

it('starts over when the stored history is damaged', async () => {
  await AsyncStorage.setItem('history', '{not json');
  expect(await loadHistory()).toEqual([]);
  await addToHistory(entry('Pixel 7'));
  expect(await loadHistory()).toHaveLength(1);
});
