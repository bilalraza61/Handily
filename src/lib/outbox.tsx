import type { LocalFile } from '@modules/handily-transfer';
import { createContext, use, useCallback, useMemo, useState, type ReactNode } from 'react';

type Outbox = {
  /** The files that are about to be sent, whether picked here or shared from another app. */
  files: LocalFile[];
  add: (files: LocalFile[]) => void;
  remove: (uri: string) => void;
  replace: (files: LocalFile[]) => void;
};

const OutboxContext = createContext<Outbox | null>(null);

export function OutboxProvider({ children }: { children: ReactNode }) {
  const [files, setFiles] = useState<LocalFile[]>([]);

  const add = useCallback((added: LocalFile[]) => setFiles((current) => withoutDuplicates([...current, ...added])), []);
  const remove = useCallback((uri: string) => setFiles((current) => current.filter((file) => file.uri !== uri)), []);
  const replace = useCallback((next: LocalFile[]) => setFiles(withoutDuplicates(next)), []);

  const outbox = useMemo(() => ({ files, add, remove, replace }), [files, add, remove, replace]);
  return <OutboxContext value={outbox}>{children}</OutboxContext>;
}

export function useOutbox(): Outbox {
  const outbox = use(OutboxContext);
  if (outbox === null) throw new Error('useOutbox needs an OutboxProvider above it');
  return outbox;
}

function withoutDuplicates(files: LocalFile[]): LocalFile[] {
  return [...new Map(files.map((file) => [file.uri, file])).values()];
}
