import type { Address } from '@modules/handily-transfer';

/**
 * The code that connects two phones, as 12 characters someone can read out loud or as a link inside a QR code.
 *
 * It holds the sender's address, so the phones find each other without a server:
 *
 *   25 bits  local IPv4 address
 *    4 bits  port, counted from FIRST_PORT
 *   26 bits  secret token
 *    5 bits  checksum, to catch typos
 *
 * The alphabet is Crockford's base 32, which leaves out I, L, O and U.
 */
const ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ';
const LOOKALIKES: Record<string, string> = { O: '0', I: '1', L: '1' };

export const CODE_LENGTH = 12;

const FIRST_PORT = 47600;
const PORT_COUNT = 16;
const TOKEN_COUNT = 2 ** 26;

/** The private IPv4 ranges, numbered one after another. Together they fit in 25 bits. */
const LOCAL_RANGES = [
  { first: toNumber([10, 0, 0, 0]), size: 2 ** 24 },
  { first: toNumber([172, 16, 0, 0]), size: 2 ** 20 },
  { first: toNumber([192, 168, 0, 0]), size: 2 ** 16 },
];

const LINK = /^handily:\/\/receive\/([^/?#]+)(?:\?also=([\d.,]*))?$/;

export function encodeAddress({ hosts, port, token }: Address): string {
  const host = hostToIndex(hosts[0]);
  const portIndex = port - FIRST_PORT;
  if (host === null || portIndex < 0 || portIndex >= PORT_COUNT) {
    throw new Error(`Cannot make a code for ${hosts[0]}:${port}`);
  }
  const payload = (BigInt(host * PORT_COUNT + portIndex) * BigInt(TOKEN_COUNT)) + BigInt(token);
  let value = payload * 32n + checksum(payload);
  let code = '';
  for (let i = 0; i < CODE_LENGTH; i++) {
    code = ALPHABET[Number(value % 32n)] + code;
    value /= 32n;
  }
  return code;
}

/** Returns null when the code is incomplete or has a typo. */
export function decodeAddress(code: string, otherHosts: string[] = []): Address | null {
  const clean = cleanCode(code);
  if (clean.length !== CODE_LENGTH) return null;

  let value = 0n;
  for (const character of clean) value = value * 32n + BigInt(ALPHABET.indexOf(character));
  const payload = value / 32n;
  if (checksum(payload) !== value % 32n) return null;

  const address = Number(payload / BigInt(TOKEN_COUNT));
  const host = indexToHost(Math.floor(address / PORT_COUNT));
  if (host === null) return null;
  return {
    hosts: [host, ...otherHosts.filter((other) => hostToIndex(other) !== null)],
    port: FIRST_PORT + (address % PORT_COUNT),
    token: Number(payload % BigInt(TOKEN_COUNT)),
  };
}

/** Keeps what can be part of a code, so typing in lower case, with spaces or with an O for a 0 all works. */
export function cleanCode(text: string): string {
  return Array.from(text.toUpperCase(), (character) => LOOKALIKES[character] ?? character)
    .filter((character) => ALPHABET.includes(character))
    .slice(0, CODE_LENGTH)
    .join('');
}

/** `7K3F9Q2MXT4B` becomes `7K3F 9Q2M XT4B`. */
export function groupCode(code: string): string {
  return code.replace(/(.{4})(?=.)/g, '$1 ');
}

/** The QR code also lists the phone's other addresses, for when it is on Wi-Fi and has its hotspot on. */
export function toLink(address: Address): string {
  const link = `handily://receive/${encodeAddress(address)}`;
  const others = address.hosts.slice(1);
  return others.length === 0 ? link : `${link}?also=${others.join(',')}`;
}

/** Returns null for QR codes that are not from Handily. */
export function parseLink(text: string): { code: string; also: string } | null {
  const match = LINK.exec(text.trim());
  if (match === null || decodeAddress(match[1]) === null) return null;
  return { code: cleanCode(match[1]), also: match[2] ?? '' };
}

/** 29 has no factor in common with 32 or 31, so a wrong character or two swapped ones change the remainder. */
function checksum(payload: bigint): bigint {
  return payload % 29n;
}

function hostToIndex(host: string): number | null {
  const parts = host.split('.').map(Number);
  if (parts.length !== 4 || parts.some((part) => !Number.isInteger(part) || part < 0 || part > 255)) return null;
  const address = toNumber(parts);
  let index = 0;
  for (const { first, size } of LOCAL_RANGES) {
    if (address >= first && address < first + size) return index + address - first;
    index += size;
  }
  return null;
}

function indexToHost(index: number): string | null {
  let rest = index;
  for (const { first, size } of LOCAL_RANGES) {
    if (rest < size) {
      const address = first + rest;
      return [24, 16, 8, 0].map((shift) => Math.floor(address / 2 ** shift) % 256).join('.');
    }
    rest -= size;
  }
  return null;
}

function toNumber(parts: number[]): number {
  return parts.reduce((sum, part) => sum * 256 + part, 0);
}
