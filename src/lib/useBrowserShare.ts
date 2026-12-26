import HandilyTransfer, {
  type BrowserAddress,
  type BrowserFile,
  type LocalFile,
  type Visitor,
} from '@modules/handily-transfer';
import { useCallback, useEffect, useState } from 'react';

import { errorCode, MAY_NOT_SAVE } from '@/lib/errors';
import { saveVisit } from '@/lib/history';
import { askForLocalNetwork, askToNotify, askToSaveFiles, maySaveFiles } from '@/lib/permissions';

const NETWORK_CHECK_MS = 3000;

type ShareState =
  | { status: 'starting' }
  | { status: 'ready'; address: BrowserAddress }
  /** Devices that have joined can go on. */
  | { status: 'expired' }
  | { status: 'failed'; error: unknown };

/** Opens the page for browsers until the screen that uses this closes. Without files, it only receives. */
export function useBrowserShare(files: LocalFile[]) {
  const [attempt, setAttempt] = useState(0);
  const [share, setShare] = useState<ShareState>({ status: 'starting' });
  const [visitors, setVisitors] = useState<Visitor[]>([]);
  const [moved, setMoved] = useState<BrowserFile[]>([]);

  useEffect(() => {
    let isOpen = true;
    const visits = new Map<string, BrowserFile[]>();
    const subscriptions = [
      HandilyTransfer.addListener('onVisitorUpdate', (visitor) => setVisitors((all) => update(all, visitor))),
      HandilyTransfer.addListener('onJoinExpired', () => setShare({ status: 'expired' })),
      HandilyTransfer.addListener('onBrowserFile', (file) => {
        setMoved((all) => [file, ...all]);
        // Android can close the app at any moment, so this cannot wait for the end.
        const direction = file.uri === null ? 'sent' : 'received';
        const id = `${file.visitorId}-${direction}`;
        const known = visits.get(id) ?? [];
        const isAgain = direction === 'sent' && known.some(({ name, size }) => name === file.name && size === file.size);
        if (isAgain) return;
        visits.set(id, [...known, file]);
        saveVisit(id, file.visitorName, direction, visits.get(id)!.map(({ name, size, uri }) => ({ name, size, uri })));
      }),
    ];

    const start = async () => {
      await askForLocalNetwork();
      // Someone who only wants to send should not have to allow saving.
      const canReceive = files.length > 0 ? await maySaveFiles() : await askToSaveFiles();
      if (!canReceive && files.length === 0) {
        if (isOpen) setShare({ status: 'failed', error: MAY_NOT_SAVE });
        return;
      }
      await askToNotify();
      if (!isOpen) return;
      try {
        const uris = files.map(({ uri }) => uri);
        const address = await HandilyTransfer.startBrowserShare(uris, canReceive);
        if (isOpen) setShare({ status: 'ready', address });
      } catch (error) {
        if (isOpen) setShare({ status: 'failed', error });
      }
    };
    start();

    return () => {
      isOpen = false;
      subscriptions.forEach((subscription) => subscription.remove());
      HandilyTransfer.stopBrowserShare();
    };
  }, [files, attempt]);

  const retry = useCallback(() => {
    setShare({ status: 'starting' });
    setVisitors([]); // They would need the new link.
    setAttempt((count) => count + 1);
  }, []);

  const needsNetwork = share.status === 'failed' && errorCode(share.error) === 'ERR_NO_LOCAL_NETWORK';
  const isReady = share.status === 'ready';
  useEffect(() => {
    if (!isReady && !needsNetwork) return;
    const timer = setInterval(async () => {
      const hosts = await HandilyTransfer.getHosts();
      if (hosts.length === 0) return;
      if (needsNetwork) return retry();
      setShare((current) =>
        current.status === 'ready' && current.address.hosts.join() !== hosts.join()
          ? { status: 'ready', address: { ...current.address, hosts } }
          : current,
      );
    }, NETWORK_CHECK_MS);
    return () => clearInterval(timer);
  }, [isReady, needsNetwork, retry]);

  return { share, visitors, moved, retry };
}

function update(visitors: Visitor[], changed: Visitor): Visitor[] {
  return visitors.some(({ id }) => id === changed.id)
    ? visitors.map((visitor) => (visitor.id === changed.id ? changed : visitor))
    : [...visitors, changed];
}
