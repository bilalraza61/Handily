import type { TransferErrorCode } from '@modules/handily-transfer';

export type Problem = {
  title: string;
  advice: string;
  /** What helps next: trying the same thing once more, or getting a new code. */
  next: 'retry' | 'new-code';
  /** For when trying again needs another name, or is not the best way forward. */
  retryButton?: { label: string; kind?: 'quiet' };
  /** Whether something in the settings of this app may have to change first. */
  settings?: boolean;
};

/** The person has not allowed this app to save files. */
export const MAY_NOT_SAVE = { code: 'ERR_MAY_NOT_SAVE' } as const;

/** The code on this phone has expired. */
export const CODE_EXPIRED = { code: 'ERR_CODE_EXPIRED' } as const;

type ProblemCode = TransferErrorCode | typeof MAY_NOT_SAVE.code | typeof CODE_EXPIRED.code;

const PROBLEMS: Partial<Record<ProblemCode, Problem>> = {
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
    advice: 'Scan the code that the other phone shows now. If it shows none, make a new one there.',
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
  ERR_MAY_NOT_SAVE: {
    title: 'Handily isn’t allowed to save files',
    advice:
      'Try again and tap Allow. If the phone no longer asks, open the settings, tap Permissions and turn on Storage.',
    next: 'retry',
    settings: true,
  },
  ERR_CODE_EXPIRED: {
    title: 'This code has expired',
    advice: 'To keep your files safe, a code works for 10 minutes. After 5 wrong tries it stops even sooner.',
    next: 'retry',
    retryButton: { label: 'Make a new code' },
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
  return PROBLEMS[errorCode(error) as ProblemCode] ?? UNKNOWN;
}
