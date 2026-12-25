import HandilyTransfer, {
  type Address,
  type IncomingTransfer,
  type ReceivedFile,
  type ReceiveProgress,
} from '@modules/handily-transfer';
import { useCallback, useEffect, useState } from 'react';

import { errorCode, MAY_NOT_SAVE } from '@/lib/errors';
import { addReceived } from '@/lib/history';
import { askForLocalNetwork, askToNotify, askToSaveFiles } from '@/lib/permissions';

type IncomingState =
  | { step: 'connecting' }
  | { step: 'offered'; transfer: IncomingTransfer }
  | { step: 'receiving'; transfer: IncomingTransfer }
  | { step: 'done'; transfer: IncomingTransfer; files: ReceivedFile[] }
  /** `transfer` is null when the connection never came about. */
  | { step: 'failed'; transfer: IncomingTransfer | null; error: unknown };

const NO_PROGRESS: ReceiveProgress = { receivedBytes: 0, receivedFiles: 0, isConnected: true };

/** Connects to the phone at this address and receives from it. Leaving the screen stops the transfer. */
export function useIncoming(address: Address) {
  const [attempt, setAttempt] = useState(0);
  const [incoming, setIncoming] = useState<IncomingState>({ step: 'connecting' });
  const [progress, setProgress] = useState<ReceiveProgress>(NO_PROGRESS);

  useEffect(() => {
    let isOpen = true;
    const subscription = HandilyTransfer.addListener('onReceiveProgress', setProgress);

    const connect = async () => {
      await askForLocalNetwork();
      if (!isOpen) return;
      try {
        const transfer = await HandilyTransfer.openTransfer(address.hosts, address.port, address.token);
        if (isOpen) setIncoming({ step: 'offered', transfer });
      } catch (error) {
        if (isOpen) setIncoming({ step: 'failed', transfer: null, error });
      }
    };
    connect();

    return () => {
      isOpen = false;
      subscription.remove();
      HandilyTransfer.closeTransfer();
    };
  }, [address, attempt]);

  const receive = useCallback(async (transfer: IncomingTransfer) => {
    if (!(await askToSaveFiles())) return setIncoming({ step: 'failed', transfer, error: MAY_NOT_SAVE });
    await askToNotify();
    setProgress((last) => ({ ...last, isConnected: true }));
    setIncoming({ step: 'receiving', transfer });
    try {
      const files = await HandilyTransfer.receiveFiles();
      setIncoming({ step: 'done', transfer, files });
      addReceived(transfer.senderName, files);
    } catch (error) {
      // The person left the screen, so there is nobody to tell.
      if (errorCode(error) !== 'ERR_STOPPED') setIncoming({ step: 'failed', transfer, error });
    }
  }, []);

  const retry = useCallback(() => {
    if (incoming.step !== 'failed') return;
    if (incoming.transfer !== null) {
      receive(incoming.transfer);
    } else {
      setIncoming({ step: 'connecting' });
      setAttempt((count) => count + 1);
    }
  }, [incoming, receive]);

  return { incoming, progress, receive, retry };
}
