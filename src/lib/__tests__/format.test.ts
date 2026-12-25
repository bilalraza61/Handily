import { formatBytes, formatFiles, formatTime, totalBytes, transferProgress } from '@/lib/format';

describe('formatBytes', () => {
  it.each([
    [0, '0 B'],
    [999, '999 B'],
    [1000, '1 KB'],
    [4_250_000, '4.25 MB'],
    [48_000_000, '48 MB'],
    [48_260_000, '48.3 MB'],
    [999_999, '1 MB'],
    [123_456_789, '123 MB'],
    [2_500_000_000, '2.5 GB'],
  ])('%i is %s', (bytes, text) => expect(formatBytes(bytes)).toBe(text.replace(' ', '\u00A0')));
});

describe('files', () => {
  it('are counted and added up', () => {
    expect(formatFiles([{ size: 1000 }])).toBe('1 file, 1\u00A0KB');
    expect(formatFiles([{ size: 1000 }, { size: 2000 }])).toBe('2 files, 3\u00A0KB');
  });

  it('have no total when the size of one is unknown', () => {
    expect(totalBytes([{ size: 1000 }, { size: null }])).toBeNull();
    expect(formatFiles([{ size: 1000 }, { size: null }])).toBe('2 files');
  });
});

describe('transferProgress', () => {
  const files = [{ size: 100 }, { size: 300 }];

  it('goes by bytes', () => {
    expect(transferProgress(files, 100, 1)).toBe(0.25);
  });

  it('goes by files when a size is unknown', () => {
    expect(transferProgress([...files, { size: null }, { size: 1 }], 5000, 2)).toBe(0.5);
  });

  it('never passes 1, even when a file grew in the meantime', () => {
    expect(transferProgress(files, 9999, 1)).toBe(1);
  });

  it('is complete once all files are, even empty ones', () => {
    expect(transferProgress([{ size: 0 }], 0, 0)).toBe(0);
    expect(transferProgress([{ size: 0 }], 0, 1)).toBe(1);
  });
});

describe('formatTime', () => {
  const now = new Date(2026, 11, 25, 9, 0).getTime();

  it.each([
    ['Just now', new Date(2026, 11, 25, 8, 59, 30)],
    ['15 min ago', new Date(2026, 11, 25, 8, 45)],
    ['Today', new Date(2026, 11, 25, 1, 0)],
    ['Yesterday', new Date(2026, 11, 24, 23, 0)],
  ])('says "%s"', (text, time) => expect(formatTime(time.getTime(), now)).toBe(text));

  it('names the day for anything older', () => {
    expect(formatTime(new Date(2026, 11, 20).getTime(), now)).toMatch(/20/);
  });
});
