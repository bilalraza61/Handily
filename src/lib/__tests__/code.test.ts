import type { Address } from '@modules/handily-transfer';

import { cleanCode, decodeAddress, encodeAddress, groupCode, parseLink, toLink } from '@/lib/code';

const ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ';
const MAX_TOKEN = 2 ** 26 - 1;

const address: Address = { hosts: ['192.168.1.23'], port: 47603, token: 51_234_567 };

describe('codes', () => {
  it.each([
    ['10.0.0.0', 47600, 0],
    ['10.255.255.255', 47615, MAX_TOKEN],
    ['172.16.0.1', 47601, 1],
    ['172.31.255.254', 47602, 33_333_333],
    ['192.168.0.1', 47600, MAX_TOKEN],
    ['192.168.43.1', 47609, 7],
    ['192.168.255.255', 47615, MAX_TOKEN],
  ])('survive the round trip for %s:%i', (host, port, token) => {
    const code = encodeAddress({ hosts: [host], port, token });
    expect(code).toMatch(/^[0-9A-HJKMNP-TV-Z]{12}$/);
    expect(decodeAddress(code)).toEqual({ hosts: [host], port, token });
  });

  it('can be typed in lower case, with spaces, dashes and lookalikes', () => {
    const code = encodeAddress({ hosts: ['10.1.0.1'], port: 47600, token: 1 });
    expect(code).toMatch(/[01]/);
    const typed = groupCode(code).toLowerCase().replace(/0/g, 'o').replace(/1/g, 'l').replace(/ /g, ' - ');
    expect(cleanCode(typed)).toBe(code);
    expect(decodeAddress(typed)).toEqual(decodeAddress(code));
  });

  it('notice nearly every wrong or swapped character', () => {
    const code = encodeAddress(address);
    const typos: string[] = [];
    for (let i = 0; i < code.length; i++) {
      for (const character of ALPHABET) {
        if (character !== code[i]) typos.push(code.slice(0, i) + character + code.slice(i + 1));
      }
      if (i > 0 && code[i] !== code[i - 1]) {
        typos.push(code.slice(0, i - 1) + code[i] + code[i - 1] + code.slice(i + 1));
      }
    }
    const missed = typos.filter((typo) => decodeAddress(typo) !== null);
    expect(missed.length / typos.length).toBeLessThan(0.02);
  });

  it('are refused while incomplete', () => {
    const code = encodeAddress(address);
    expect(decodeAddress('')).toBeNull();
    expect(decodeAddress(code.slice(0, 11))).toBeNull();
  });

  it('only exist for addresses on a local network', () => {
    for (const host of ['8.8.8.8', '172.32.0.1', '192.169.0.1', '127.0.0.1', 'example.com']) {
      expect(() => encodeAddress({ ...address, hosts: [host] })).toThrow();
    }
  });

  it('are shown in groups of four', () => {
    expect(groupCode('7K3F9Q2MXT4B')).toBe('7K3F 9Q2M XT4B');
    expect(groupCode('7K3F9')).toBe('7K3F 9');
    expect(groupCode('7K3F')).toBe('7K3F');
  });
});

describe('links', () => {
  it('carry the code and every other address of the phone', () => {
    const everywhere = { ...address, hosts: ['192.168.43.1', '192.168.1.23', '10.0.0.8'] };
    const link = parseLink(toLink(everywhere));
    expect(link).toEqual({ code: encodeAddress(everywhere), also: '192.168.1.23,10.0.0.8' });
    expect(decodeAddress(link!.code, link!.also.split(','))).toEqual(everywhere);
  });

  it('never lead outside the local network', () => {
    const code = encodeAddress(address);
    expect(decodeAddress(code, ['8.8.8.8', 'evil.example', '192.168.1.99', ''])?.hosts).toEqual([
      '192.168.1.23',
      '192.168.1.99',
    ]);
  });

  it('are not mistaken for other QR codes', () => {
    for (const text of ['https://example.com', 'WIFI:S:home;;', 'handily://receive/', 'handily://receive/ABC', '']) {
      expect(parseLink(text)).toBeNull();
    }
  });
});
