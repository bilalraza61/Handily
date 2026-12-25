import type { Address, IncomingTransfer, Receiver } from '@modules/handily-transfer';
import { act, configure, fireEvent, renderRouter, screen, waitFor } from 'expo-router/testing-library';
import { Alert, Linking, PermissionsAndroid, Platform } from 'react-native';

import { encodeAddress, toLink } from '@/lib/code';
import { clearHistory, loadHistory } from '@/lib/history';

// These run the real screens and routes. Only what needs a phone is replaced.

const mockNative = {
  listeners: new Map<string, Set<(event: unknown) => void>>(),
  addListener(name: string, listener: (event: unknown) => void) {
    const listeners = this.listeners.get(name) ?? new Set();
    this.listeners.set(name, listeners.add(listener));
    return { remove: () => listeners.delete(listener) };
  },
  startOffer: jest.fn(),
  stopOffer: jest.fn(),
  getHosts: jest.fn(),
  openTransfer: jest.fn(),
  receiveFiles: jest.fn(),
  closeTransfer: jest.fn(),
  openFile: jest.fn(),
  pickFiles: jest.fn(),
  takeSharedFiles: jest.fn(),
};
let mockScan: ((event: { data: string }) => void) | undefined;

jest.mock('@modules/handily-transfer', () => ({
  __esModule: true,
  get default() {
    return mockNative;
  },
}));
jest.mock('expo-keep-awake', () => ({ useKeepAwake: jest.fn() }));
jest.mock('expo-haptics', () => ({ notificationAsync: jest.fn(), NotificationFeedbackType: { Success: 'success' } }));
jest.mock('expo-camera', () => ({
  useCameraPermissions: () => [{ granted: true, canAskAgain: true }, jest.fn()],
  CameraView: ({ onBarcodeScanned }: { onBarcodeScanned?: typeof mockScan }) => {
    mockScan = onBarcodeScanned;
    return jest.requireActual('react').createElement('Camera', { testID: 'camera' });
  },
}));

// The default of one second is short for a computer that is busy with something else.
configure({ asyncUtilTimeout: 5000 });

const address: Address = { hosts: ['192.168.1.23', '10.0.0.8'], port: 47600, token: 1234 };
const code = encodeAddress(address);
const photos = [
  { uri: 'content://photos/1', name: 'beach.jpg', size: 1_000_000 },
  { uri: 'content://photos/2', name: 'film.mp4', size: 3_000_000 },
];
const transfer: IncomingTransfer = {
  senderName: 'Pixel 7',
  files: photos.map(({ name, size }) => ({ name, size })),
  freeBytes: 10_000_000,
};

const failure = (name: string) => Object.assign(new Error(name), { code: name });
const open = (initialUrl: string) => renderRouter('./src/app', { initialUrl });
const press = (label: string) => fireEvent.press(screen.getByRole('button', { name: label }));
const emit = (name: string, event?: unknown) =>
  act(() => mockNative.listeners.get(name)?.forEach((listener) => listener(event)));
const receiver = (changes: Partial<Receiver>): Receiver => ({
  id: 'a',
  name: 'Galaxy A52',
  state: 'receiving',
  sentBytes: 0,
  sentFiles: 0,
  ...changes,
});

beforeEach(async () => {
  // Not jest.resetAllMocks: React Native depends on mocks of its own.
  Object.values(mockNative).forEach((value) => jest.isMockFunction(value) && value.mockReset());
  mockNative.listeners.clear();
  mockNative.startOffer.mockResolvedValue(address);
  mockNative.getHosts.mockResolvedValue(address.hosts);
  mockNative.openTransfer.mockResolvedValue(transfer);
  mockNative.takeSharedFiles.mockResolvedValue([]);
  await clearHistory();
});

afterEach(() => jest.restoreAllMocks());

describe('sending', () => {
  const pickPhotos = async () => {
    mockNative.pickFiles.mockResolvedValue(photos);
    await open('/');
    await press('Send');
    await press('Photos and videos');
    await screen.findByText('2 files, 4 MB');
  };
  const offerPhotos = async () => {
    await pickPhotos();
    await press('Show code');
    await screen.findByLabelText('QR code for the other phone');
  };

  it('goes from picking files to a code, the progress and the history', async () => {
    await offerPhotos();
    expect(mockNative.startOffer).toHaveBeenCalledWith(photos.map(({ uri }) => uri));
    expect(screen.getByLabelText(code.split('').join(' '))).toBeOnTheScreen();

    await emit('onReceiverUpdate', receiver({ state: 'looking' }));
    expect(screen.getByText('Galaxy A52 found your files. Tap Save there to start.')).toBeOnTheScreen();

    await emit('onReceiverUpdate', receiver({ sentBytes: 2_000_000, sentFiles: 1 }));
    expect(screen.getByRole('progressbar', { name: 'Sending to Galaxy A52' })).toHaveAccessibilityValue({ now: 50 });
    expect(screen.getByText('1 of 2 files')).toBeOnTheScreen();

    await emit('onReceiverUpdate', receiver({ state: 'done', sentBytes: 4_000_000, sentFiles: 2 }));
    expect(screen.getByRole('progressbar', { name: 'Sent to Galaxy A52' })).toHaveAccessibilityValue({ now: 100 });
    expect(await loadHistory()).toMatchObject([{ direction: 'sent', peer: 'Galaxy A52' }]);

    await press('Send to another phone');
    expect(screen.getByLabelText('QR code for the other phone')).toBeOnTheScreen();
    expect(mockNative.stopOffer).not.toHaveBeenCalled();
  });

  it('shows the code again when the other phone disconnects', async () => {
    await offerPhotos();
    await emit('onReceiverUpdate', receiver({ sentBytes: 1 }));
    await emit('onReceiverUpdate', receiver({ state: 'stopped', sentBytes: 1 }));
    expect(screen.getByText('Galaxy A52 disconnected. It can carry on by trying again.')).toBeOnTheScreen();
    expect(screen.getByLabelText('QR code for the other phone')).toBeOnTheScreen();
  });

  it('takes an expired code off the screen and makes a new one', async () => {
    await offerPhotos();
    await emit('onCodeExpired', { mayFinish: false });
    expect(screen.getByText('This code has expired')).toBeOnTheScreen();
    expect(screen.queryByLabelText('QR code for the other phone')).not.toBeOnTheScreen();

    await press('Make a new code');
    expect(await screen.findByLabelText('QR code for the other phone')).toBeOnTheScreen();
    expect(mockNative.startOffer).toHaveBeenCalledTimes(2);
  });

  it('lets a transfer finish when the code expires in the middle of it', async () => {
    await offerPhotos();
    await emit('onReceiverUpdate', receiver({ sentBytes: 1 }));
    await emit('onCodeExpired', { mayFinish: true });
    expect(screen.getByRole('progressbar', { name: 'Sending to Galaxy A52' })).toBeOnTheScreen();
    expect(mockNative.stopOffer).not.toHaveBeenCalled();

    await emit('onReceiverUpdate', receiver({ state: 'done', sentBytes: 4_000_000, sentFiles: 2 }));
    await press('Send to another phone');
    expect(screen.getByRole('button', { name: 'Make a new code' })).toBeOnTheScreen();
  });

  it('keeps waiting for a phone that disconnected after the code has expired', async () => {
    await offerPhotos();
    await emit('onReceiverUpdate', receiver({ sentBytes: 2_800_000, sentFiles: 1 }));
    await emit('onCodeExpired', { mayFinish: true });
    await emit('onReceiverUpdate', receiver({ state: 'stopped', sentBytes: 2_800_000, sentFiles: 1 }));
    expect(screen.getByText('Galaxy A52 disconnected')).toBeOnTheScreen();
    expect(screen.getByText(/^Tap Try again on that phone/)).toBeOnTheScreen();
    expect(screen.queryByText('This code has expired')).not.toBeOnTheScreen();

    await emit('onReceiverUpdate', receiver({ sentBytes: 2_800_000, sentFiles: 1 }));
    expect(screen.getByRole('progressbar', { name: 'Sending to Galaxy A52' })).toHaveAccessibilityValue({ now: 70 });

    await emit('onReceiverUpdate', receiver({ state: 'stopped', sentBytes: 2_800_000, sentFiles: 1 }));
    await press('Start over with a new code');
    expect(await screen.findByLabelText('QR code for the other phone')).toBeOnTheScreen();
    expect(screen.queryByText(/disconnected/)).not.toBeOnTheScreen();
  });

  it('gives up on a phone that disconnected once wrong codes have stopped the code', async () => {
    await offerPhotos();
    await emit('onReceiverUpdate', receiver({ state: 'stopped', sentBytes: 1 }));
    await emit('onCodeExpired', { mayFinish: false });
    expect(screen.getByText('This code has expired')).toBeOnTheScreen();
  });

  it('still lets a phone save that found the files before the code expired', async () => {
    await offerPhotos();
    await emit('onReceiverUpdate', receiver({ state: 'looking' }));
    await emit('onCodeExpired', { mayFinish: true });
    expect(screen.getByText('Galaxy A52 found your files')).toBeOnTheScreen();
  });

  it('adds files to the ones that were chosen before', async () => {
    await pickPhotos();
    mockNative.pickFiles.mockResolvedValueOnce([{ uri: 'content://notes/1', name: 'notes.txt', size: 500 }]);
    await press('Other files');
    expect(await screen.findByText('notes.txt')).toBeOnTheScreen();
    expect(screen.getByText('beach.jpg')).toBeOnTheScreen();
    // If Android closes the app behind the picker, this is how the earlier files come back.
    expect(mockNative.pickFiles).toHaveBeenLastCalledWith(['*/*'], photos.map(({ uri }) => uri));
  });

  it('starts fresh for another phone, but still shows one that comes back', async () => {
    const complete = { state: 'done', sentBytes: 4_000_000, sentFiles: 2 } as const;
    await offerPhotos();
    await emit('onReceiverUpdate', receiver({ id: 'a', name: 'Pixel 7', state: 'stopped' }));
    await emit('onReceiverUpdate', receiver({ id: 'b', ...complete }));
    await press('Send to another phone');
    expect(screen.queryByText(/disconnected/)).not.toBeOnTheScreen();
    expect(screen.getByText('2 files, 4 MB')).toBeOnTheScreen();

    await emit('onReceiverUpdate', receiver({ id: 'a', name: 'Pixel 7', ...complete }));
    expect(screen.getByRole('progressbar', { name: 'Sent to Pixel 7' })).toBeOnTheScreen();
  });

  it('asks before leaving in the middle of a transfer, and takes the offer down afterwards', async () => {
    const alert = jest.spyOn(Alert, 'alert').mockImplementation();
    await offerPhotos();
    await emit('onReceiverUpdate', receiver({ sentBytes: 1 }));
    await press('Stop');
    expect(alert).toHaveBeenCalledWith('Stop sending?', expect.any(String), expect.any(Array));
    expect(mockNative.stopOffer).not.toHaveBeenCalled();

    const [, stop] = alert.mock.calls[0][2]!;
    await act(() => stop.onPress!());
    await waitFor(() => expect(mockNative.stopOffer).toHaveBeenCalled());
    expect(screen.getByText('2 files, 4 MB')).toBeOnTheScreen();
  });

  it('starts by itself once the phone gets on a network', async () => {
    mockNative.startOffer.mockRejectedValueOnce(failure('ERR_NO_LOCAL_NETWORK'));
    mockNative.getHosts.mockResolvedValue([]);
    await pickPhotos();
    await press('Show code');
    expect(await screen.findByText('Not connected to Wi-Fi')).toBeOnTheScreen();

    mockNative.getHosts.mockResolvedValue(address.hosts);
    // renderRouter has already replaced the timers with fake ones.
    await act(() => jest.advanceTimersByTimeAsync(3000));
    expect(screen.getByLabelText('QR code for the other phone')).toBeOnTheScreen();
  });

  it('opens with files that were shared from another app', async () => {
    mockNative.takeSharedFiles.mockResolvedValueOnce(photos);
    const router = await open('/');
    expect(await screen.findByText('beach.jpg')).toBeOnTheScreen();
    expect(router.getPathname()).toBe('/send');
  });

  it('goes back to choosing when other files are shared while a code is showing', async () => {
    await offerPhotos();
    mockNative.takeSharedFiles.mockResolvedValueOnce([{ uri: 'content://notes/1', name: 'notes.txt', size: 500 }]);
    await emit('onFilesShared');
    expect(await screen.findByText('notes.txt')).toBeOnTheScreen();
    expect(screen.queryByText('beach.jpg')).not.toBeOnTheScreen();
    expect(mockNative.stopOffer).toHaveBeenCalled();
  });

  it('keeps files that were shared during a transfer for the next one', async () => {
    const alert = jest.spyOn(Alert, 'alert').mockImplementation();
    await offerPhotos();
    await emit('onReceiverUpdate', receiver({ sentBytes: 1 }));
    mockNative.takeSharedFiles.mockResolvedValueOnce([{ uri: 'content://notes/1', name: 'notes.txt', size: 500 }]);
    await emit('onFilesShared');
    await waitFor(() => expect(alert).toHaveBeenCalledWith('Stop sending?', expect.any(String), expect.any(Array)));

    await emit('onReceiverUpdate', receiver({ state: 'done', sentBytes: 4_000_000, sentFiles: 2 }));
    await press('Done');
    expect(await screen.findByText('notes.txt')).toBeOnTheScreen();
  });

  it('explains why a shared link cannot be sent', async () => {
    const alert = jest.spyOn(Alert, 'alert').mockImplementation();
    mockNative.takeSharedFiles.mockRejectedValueOnce(failure('ERR_NOTHING_TO_SEND'));
    const router = await open('/');
    await waitFor(() => expect(alert).toHaveBeenCalledWith('This can’t be sent', expect.any(String)));
    expect(router.getPathname()).toBe('/');
  });
});

describe('receiving', () => {
  it('shows what is on offer, saves it and opens the result', async () => {
    let finish = (_: unknown) => {};
    mockNative.receiveFiles.mockReturnValue(new Promise((resolve) => (finish = resolve)));
    await open(`/receive/${code}?also=10.0.0.8`);

    expect(await screen.findByText('Pixel 7 wants to send you 2 files, 4 MB')).toBeOnTheScreen();
    expect(mockNative.openTransfer).toHaveBeenCalledWith(address.hosts, address.port, address.token);
    expect(mockNative.receiveFiles).not.toHaveBeenCalled();

    await press('Save 2 files');
    await emit('onReceiveProgress', { receivedBytes: 1_000_000, receivedFiles: 1 });
    expect(screen.getByRole('progressbar', { name: 'From Pixel 7' })).toHaveAccessibilityValue({ now: 25 });

    await act(() =>
      finish([
        { name: 'beach.jpg', size: 1_000_000, uri: 'content://downloads/1' },
        { name: 'film.mp4', size: 0, uri: null },
      ]),
    );
    expect(screen.getByText('Saved 1 of 2 files')).toBeOnTheScreen();
    expect(screen.getByText('The other phone couldn’t read this file')).toBeOnTheScreen();
    await fireEvent.press(screen.getByText('beach.jpg'));
    expect(mockNative.openFile).toHaveBeenCalledWith('content://downloads/1');
    expect(await loadHistory()).toMatchObject([{ direction: 'received', peer: 'Pixel 7' }]);
  });

  it('carries on after a lost connection instead of starting over', async () => {
    mockNative.receiveFiles.mockRejectedValueOnce(failure('ERR_CONNECTION_LOST')).mockResolvedValueOnce([]);
    await open(`/receive/${code}`);
    await screen.findByText(/wants to send you/);
    await press('Save 2 files');
    expect(await screen.findByText('The connection was lost')).toBeOnTheScreen();

    await press('Try again');
    await waitFor(() => expect(mockNative.receiveFiles).toHaveBeenCalledTimes(2));
    expect(mockNative.openTransfer).toHaveBeenCalledTimes(1);
  });

  it('asks for permission to save where Android 9 and older need it', async () => {
    jest.replaceProperty(Platform, 'OS', 'android');
    jest.spyOn(Platform, 'Version', 'get').mockReturnValue(24);
    const settings = jest.spyOn(Linking, 'openSettings').mockResolvedValue();
    const request = jest.spyOn(PermissionsAndroid, 'request').mockResolvedValueOnce('denied');
    mockNative.receiveFiles.mockResolvedValue([]);
    await open(`/receive/${code}`);
    await screen.findByText(/wants to send you/);

    await press('Save 2 files');
    expect(await screen.findByText('Handily isn’t allowed to save files')).toBeOnTheScreen();
    expect(request).toHaveBeenCalledWith('android.permission.WRITE_EXTERNAL_STORAGE');
    expect(mockNative.receiveFiles).not.toHaveBeenCalled();
    await press('Open settings');
    expect(settings).toHaveBeenCalled();

    request.mockResolvedValueOnce('granted');
    await press('Try again');
    await waitFor(() => expect(mockNative.receiveFiles).toHaveBeenCalledTimes(1));
  });

  it('can try to connect again', async () => {
    mockNative.openTransfer.mockRejectedValueOnce(failure('ERR_UNREACHABLE'));
    await open(`/receive/${code}`);
    expect(await screen.findByText('Can’t reach the other phone')).toBeOnTheScreen();
    await press('Try again');
    expect(await screen.findByText(/wants to send you/)).toBeOnTheScreen();
  });

  it('does not start a download that would not fit', async () => {
    mockNative.openTransfer.mockResolvedValue({ ...transfer, freeBytes: 1_500_000 });
    await open(`/receive/${code}`);
    expect(await screen.findByText(/only 1.5 MB left. Free up 2.5 MB/)).toBeOnTheScreen();
    expect(screen.queryByRole('button', { name: 'Save 2 files' })).toBeNull();
  });

  it('reads QR codes from Handily and explains others', async () => {
    const router = await open('/receive');
    const camera = () => screen.queryByTestId('camera', { includeHiddenElements: true });
    expect(camera()).not.toBeNull();
    await act(() => mockScan!({ data: 'https://example.com' }));
    expect(screen.getByText(/isn’t from Handily/)).toBeOnTheScreen();
    expect(router.getPathname()).toBe('/receive');

    // The camera reports the same code again and again until the next screen is there.
    await act(() => {
      mockScan!({ data: toLink(address) });
      mockScan!({ data: toLink(address) });
    });
    await waitFor(() => expect(router.getPathname()).toBe(`/receive/${code}`));
    expect(mockNative.openTransfer.mock.calls).toEqual([[address.hosts, address.port, address.token]]);

    // This screen stays open below. A camera left on would slow down the transfer and drain the battery.
    expect(camera()).toBeNull();
  });

  it('accepts a typed code and points out typos', async () => {
    const router = await open('/receive/type');
    const wrong = code.slice(0, 11) + (code.endsWith('Z') ? 'Y' : 'Z');
    await fireEvent.changeText(screen.getByLabelText('Code'), wrong);
    expect(screen.getByText(/typo in this code/)).toBeOnTheScreen();
    expect(router.getPathname()).toBe('/receive/type');

    await fireEvent.changeText(screen.getByLabelText('Code'), code.toLowerCase());
    await waitFor(() => expect(router.getPathname()).toBe(`/receive/${code}`));
  });
});

describe('history', () => {
  it('links to the privacy policy, which Google Play asks for', async () => {
    const openURL = jest.spyOn(Linking, 'openURL').mockResolvedValue(undefined);
    await open('/history');
    await fireEvent.press(await screen.findByRole('button', { name: 'Privacy policy' }));
    expect(openURL).toHaveBeenCalledWith('https://github.com/bilalraza61/Handily/blob/master/PRIVACY.md');
  });
});
