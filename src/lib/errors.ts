import type { TransferErrorCode } from '@modules/handily-transfer';

export type Problem = {
  title: string;
  advice: string;
  /** What helps next: trying the same thing once more, or getting a new code. */
  next: 'retry' | 'new-code';
};

const PROBLEMS: Partial<Record<TransferErrorCode, Problem>> = {
  ERR_NO_LOCAL_NETWORK: {
    title: 'Not connected to Wi-Fi',
    advice: 'Connect both phones to the same Wi-Fi. No Wi-Fi around? Turn on the hotspot on this phone and connect the other one to it.',
    next: 'retry',
  },
  ERR_UNREACHABLE: {
    title: 'Can’t reach the other phone',
    advice:
      'Check that both phones are on the same Wi-Fi and that the other one still shows the code. Public Wi-Fi often keeps phones apart. If so, turn on the hotspot on one phone and connect the other one to it.',
    next: 'retry',
  },
  ERR_WRONG_CODE: {
    title: 'This code no longer works',
    advice: 'The other phone has a new code now. Scan that one instead.',
    next: 'new-code',
  },
  ERR_DIFFERENT_VERSION: {
    title: 'The phones have different versions',
    advice: 'Update Handily on both phones, then try again.',
    next: 'new-code',
  },
  ERR_CONNECTION_LOST: {
    title: 'The connection was lost',
    advice: 'Bring the phones closer together and check the Wi-Fi. Trying again carries on where it stopped.',
    next: 'retry',
  },
  ERR_CANNOT_SAVE: {
    title: 'Can’t save the files',
    advice: 'This phone may be out of space. Free some up, then try again.',
    next: 'retry',
  },
};

const UNKNOWN: Problem = {
  title: 'Something went wrong',
  advice: 'Try again. If it keeps happening, restart the app on both phones.',
  next: 'retry',
};

export function errorCode(error: unknown): string | undefined {
  return (error as { code?: string } | null)?.code;
}

export function describeProblem(error: unknown): Problem {
  return PROBLEMS[errorCode(error) as TransferErrorCode] ?? UNKNOWN;
}
