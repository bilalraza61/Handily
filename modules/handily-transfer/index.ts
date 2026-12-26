import { NativeModule, requireNativeModule } from 'expo';

/** A file on this phone. `size` is null when the app that provides it does not know. */
export type LocalFile = { uri: string; name: string; size: number | null };

export type IncomingFile = { name: string; size: number | null };

/** `uri` is null when the sender could not read the file. */
export type ReceivedFile = { name: string; size: number; uri: string | null };

/** Everything another phone needs to connect. `src/lib/code.ts` turns it into the code people see. */
export type Address = { hosts: string[]; port: number; token: number };

export type Receiver = {
  /** Stays the same when this phone reconnects. */
  id: string;
  name: string;
  /** `looking` has seen the list of files, and `stopped` lost the connection or gave up. */
  state: 'looking' | 'receiving' | 'done' | 'stopped';
  sentBytes: number;
  sentFiles: number;
};

/** `isConnected` is false while this phone tries to get back to a sender it has lost. */
export type ReceiveProgress = { receivedBytes: number; receivedFiles: number; isConnected: boolean };

export type IncomingTransfer = {
  senderName: string;
  files: IncomingFile[];
  /** How much of the files seems to be here already, from a transfer that stopped. */
  keptBytes: number;
  /** How much still fits on this phone, on top of `keptBytes`. */
  freeBytes: number;
};

/** A transfer to this phone that stopped before everything was here. */
export type UnfinishedTransfer = {
  id: string;
  time: number;
  senderName: string;
  receivedBytes: number;
  /** `uri` is null for the files that are not complete. */
  files: { name: string; size: number | null; uri: string | null }[];
};

/** How a browser on the same network finds the page of this phone. */
export type BrowserAddress = {
  hosts: string[];
  port: number;
  /** Goes into the QR code. */
  key: string;
  /** Six digits, for people who type the address. */
  code: string;
};

/** A device that has opened the page. */
export type Visitor = {
  id: string;
  /** Such as "iPhone". Browsers do not tell more. */
  name: string;
  /** Also shown on the other device while it is asking. */
  number: number;
  state: 'asking' | 'allowed' | 'refused';
  movement: { direction: 'sending' | 'receiving'; name: string; bytes: number; size: number | null } | null;
};

/** A file that is complete. `uri` is null for the ones this phone sent. */
export type BrowserFile = {
  visitorId: string;
  visitorName: string;
  name: string;
  size: number | null;
  uri: string | null;
};

/** The `code` of errors that these functions reject with. */
export type TransferErrorCode =
  | 'ERR_NO_LOCAL_NETWORK'
  | 'ERR_UNREACHABLE'
  | 'ERR_WRONG_CODE'
  | 'ERR_DIFFERENT_VERSION'
  | 'ERR_CONNECTION_LOST'
  | 'ERR_CANNOT_SAVE'
  | 'ERR_STOPPED'
  | 'ERR_FILE_GONE'
  | 'ERR_NO_APP'
  | 'ERR_NOTHING_TO_SEND';

type Events = {
  onReceiverUpdate(receiver: Receiver): void;
  /**
   * The code stopped working for phones that have not used it yet, because 10 minutes have passed or because
   * someone tried too many wrong ones. `mayFinish` tells whether phones that did use it can still come back. That can
   * change to false later on.
   */
  onCodeExpired(event: { mayFinish: boolean }): void;
  onReceiveProgress(progress: ReceiveProgress): void;
  /** Another app shared files while this one was already running. Fetch them with `takeSharedFiles`. */
  onFilesShared(): void;
  onVisitorUpdate(visitor: Visitor): void;
  onBrowserFile(file: BrowserFile): void;
  /** No more devices can join, after 10 minutes or 5 wrong codes. Those that have joined can go on. */
  onJoinExpired(): void;
};

declare class HandilyTransfer extends NativeModule<Events> {
  /** Offers files to phones on the same network until `stopOffer` or `onCodeExpired`. Replaces an offer that is still open. */
  startOffer(uris: string[]): Promise<Address>;
  stopOffer(): Promise<void>;
  /**
   * Opens a page for browsers on the same network, until `stopBrowserShare`. It offers the files, and takes files for
   * this phone if `canReceive` is true. Unlike all other transfers, this one is not encrypted.
   */
  startBrowserShare(uris: string[], canReceive: boolean): Promise<BrowserAddress>;
  /** Lets a device in that is asking, or keeps it out. Also disconnects one that was allowed before. */
  answerVisitor(id: string, isAllowed: boolean): Promise<void>;
  stopBrowserShare(): Promise<void>;

  /** This phone's current local addresses. They change when it joins another network or opens a hotspot. */
  getHosts(): Promise<string[]>;

  /** Connects to a sender and reports what it offers. Nothing is downloaded yet. */
  openTransfer(hosts: string[], port: number, token: number): Promise<IncomingTransfer>;
  /**
   * Saves the files to Downloads/Handily, and goes on with what an earlier transfer left. When the connection drops, it
   * tries to get it back for two minutes. Call it again after that to continue.
   */
  receiveFiles(): Promise<ReceivedFile[]>;
  /** Stops receiving. Whatever has arrived stays, and another transfer of the same files goes on from there. */
  closeTransfer(): Promise<void>;

  /** Transfers to this phone that can go on, for a week after they stopped. The latest one comes first. */
  getUnfinished(): Promise<UnfinishedTransfer[]>;
  /** Forgets these transfers and deletes their incomplete files. Complete ones stay. */
  deleteUnfinished(ids: string[]): Promise<void>;

  /** Shows a received file in whichever app handles its type. */
  openFile(uri: string): Promise<void>;

  /**
   * Opens Android's file picker. Returns nothing if the person cancels. The files stay where they are, so even a film
   * of several gigabytes is ready right away.
   *
   * `chosen` are the files from earlier. Should Android close the app while the picker is open, `takeSharedFiles`
   * returns them together with the new ones.
   */
  pickFiles(mimeTypes: string[], chosen: string[]): Promise<LocalFile[]>;

  /** Describes those of the files that this phone can still read, even after the app was closed. */
  findFiles(uris: string[]): Promise<LocalFile[]>;
  /** This app may read picked files even after it was closed. This gives up that right for all others but these. */
  keepAccess(uris: string[]): Promise<void>;

  /**
   * The files another app sent here through the share sheet. Each file is returned once. Rejects with
   * `ERR_NOTHING_TO_SEND` when it was something else, such as a link.
   */
  takeSharedFiles(): Promise<LocalFile[]>;
}

export default requireNativeModule<HandilyTransfer>('HandilyTransfer');
