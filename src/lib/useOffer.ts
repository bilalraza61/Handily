import HandilyTransfer, { type Address, type LocalFile, type Receiver } from '@modules/handily-transfer';
import { useCallback, useEffect, useState } from 'react';

import { errorCode } from '@/lib/errors';
import { transferProgress } from '@/lib/format';
import { saveSent } from '@/lib/history';
import { askForLocalNetwork, askToNotify } from '@/lib/permissions';

const NETWORK_CHECK_MS = 3000;

/** How far a transfer has to get until the history hears of it again. */
const SAVED_STEP = 0.05;

type OfferState =
  | { status: 'starting' }
  | { status: 'ready'; address: Address }
  /** Phones that used the code in time can still come back if `mayFinish` is true. */
  | { status: 'expired'; mayFinish: boolean }
  | { status: 'failed'; error: unknown };

/** Offers the files until the code expires or the screen that uses this closes. */
export function useOffer(files: LocalFile[]) {
  const [attempt, setAttempt] = useState(0);
  const [offer, setOffer] = useState<OfferState>({ status: 'starting' });
  const [receivers, setReceivers] = useState<Receiver[]>([]);

  useEffect(() => {
    let isOpen = true;
    const notes = new Map<string, { receiver: Receiver; savedProgress: number | null }>();
    const save = (receiver: Receiver) => {
      const progress = transferProgress(files, receiver.sentBytes, receiver.sentFiles);
      saveSent(receiver.name, files, progress, receiver.state === 'done');
      return progress;
    };
    const subscription = HandilyTransfer.addListener('onReceiverUpdate', (receiver) => {
      setReceivers((all) => update(all, receiver));
      if (receiver.state === 'looking') return;
      // Android can close the app at any moment, so this cannot wait for the end.
      const saved = notes.get(receiver.id)?.savedProgress ?? null;
      const progress = transferProgress(files, receiver.sentBytes, receiver.sentFiles);
      const isWorthIt = receiver.state !== 'receiving' || saved === null || progress - saved >= SAVED_STEP;
      notes.set(receiver.id, { receiver, savedProgress: isWorthIt ? save(receiver) : saved });
    });

    const expiry = HandilyTransfer.addListener('onCodeExpired', ({ mayFinish }) =>
      setOffer({ status: 'expired', mayFinish }),
    );

    const start = async () => {
      await askForLocalNetwork();
      await askToNotify();
      if (!isOpen) return;
      try {
        const address = await HandilyTransfer.startOffer(files.map(({ uri }) => uri));
        if (isOpen) setOffer({ status: 'ready', address });
      } catch (error) {
        if (isOpen) setOffer({ status: 'failed', error });
      }
    };
    start();

    return () => {
      isOpen = false;
      subscription.remove();
      notes.forEach(({ receiver }) => receiver.state === 'receiving' && save(receiver));
      expiry.remove();
      HandilyTransfer.stopOffer();
    };
  }, [files, attempt]);

  const retry = useCallback(() => {
    setOffer({ status: 'starting' });
    setReceivers([]); // They would need the new code.
    setAttempt((count) => count + 1);
  }, []);

  // People turn on Wi-Fi or a hotspot while this screen is open, often because it told them to.
  const needsNetwork = offer.status === 'failed' && errorCode(offer.error) === 'ERR_NO_LOCAL_NETWORK';
  const isReady = offer.status === 'ready';
  useEffect(() => {
    if (!isReady && !needsNetwork) return;
    const timer = setInterval(async () => {
      const hosts = await HandilyTransfer.getHosts();
      if (hosts.length === 0) return;
      if (needsNetwork) return retry();
      setOffer((current) =>
        current.status === 'ready' && current.address.hosts.join() !== hosts.join()
          ? { status: 'ready', address: { ...current.address, hosts } }
          : current,
      );
    }, NETWORK_CHECK_MS);
    return () => clearInterval(timer);
  }, [isReady, needsNetwork, retry]);

  return { offer, receivers, retry };
}

function update(receivers: Receiver[], changed: Receiver): Receiver[] {
  return receivers.some(({ id }) => id === changed.id)
    ? receivers.map((receiver) => (receiver.id === changed.id ? changed : receiver))
    : [...receivers, changed];
}
