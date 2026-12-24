import { Text, type TextProps } from 'react-native';

import { type } from '@/theme';

type Props = TextProps & { variant?: keyof typeof type; color: string };

/** The largest sizes already fill the screen, so they grow less with the phone's font setting. */
const MAX_SCALE: Partial<Record<keyof typeof type, number>> = { percent: 1, hero: 1.15, title: 1.4, code: 1.15 };

export function AppText({ variant = 'body', color, style, ...props }: Props) {
  return <Text maxFontSizeMultiplier={MAX_SCALE[variant] ?? 1.8} style={[type[variant], { color }, style]} {...props} />;
}
