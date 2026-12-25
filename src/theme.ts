import { useColorScheme, type TextStyle } from 'react-native';

/**
 * Marigold always stands for the files themselves, never for decoration: the sender's screen starts out full of it
 * and drains, while the receiver's fills up.
 */
const MARIGOLD = '#FFB81C';
const INK = '#1B1842';

export type Palette = {
  background: string;
  text: string;
  muted: string;
  line: string;
  /** Sits behind things that belong together, such as a thumbnail. */
  surface: string;
  button: string;
  buttonText: string;
  danger: string;
  isDark: boolean;
};

const light: Palette = {
  background: '#FFFFFF',
  text: INK,
  muted: '#5F5C85',
  line: '#E3E1F0',
  surface: '#F1F0F9',
  button: INK,
  buttonText: '#FFFFFF',
  danger: '#B3261E',
  isDark: false,
};

const dark: Palette = {
  background: '#14122F',
  text: '#F4F2FF',
  muted: '#ABA7D4',
  line: '#343061',
  surface: '#24214D',
  button: '#F4F2FF',
  buttonText: INK,
  danger: '#FFB4AB',
  isDark: true,
};

/** For everything that lies on marigold, in light and dark mode alike. */
export const filled: Palette = {
  background: MARIGOLD,
  text: INK,
  muted: '#49383A',
  line: '#D99A0F',
  surface: '#FFD061',
  button: INK,
  buttonText: '#FFFFFF',
  danger: '#7A0F0A',
  isDark: false,
};

export function usePalette(): Palette {
  return useColorScheme() === 'dark' ? dark : light;
}

/**
 * Atkinson Hyperlegible was drawn to keep similar characters apart. Here people read codes from one screen and type
 * them on another.
 *
 * Each weight is a family of its own, named after its file in app.json. Up to Android 8, `fontWeight` knows nothing
 * but normal and bold.
 */
const REGULAR = 'AtkinsonHyperlegibleNext_400Regular';
const SEMIBOLD = 'AtkinsonHyperlegibleNext_600SemiBold';
const EXTRABOLD = 'AtkinsonHyperlegibleNext_800ExtraBold';

export const type = {
  percent: { fontFamily: EXTRABOLD, fontSize: 128, lineHeight: 132, letterSpacing: -5 },
  hero: { fontFamily: EXTRABOLD, fontSize: 60, lineHeight: 64, letterSpacing: -1.5 },
  title: { fontFamily: EXTRABOLD, fontSize: 30, lineHeight: 35, letterSpacing: -0.4 },
  code: { fontFamily: SEMIBOLD, fontSize: 26, lineHeight: 34, letterSpacing: 1.5 },
  strong: { fontFamily: SEMIBOLD, fontSize: 17, lineHeight: 24 },
  body: { fontFamily: REGULAR, fontSize: 17, lineHeight: 25 },
  small: { fontFamily: REGULAR, fontSize: 15, lineHeight: 21 },
} satisfies Record<string, TextStyle>;

export const GUTTER = 24;
