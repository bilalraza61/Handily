import { Pressable, StyleSheet } from 'react-native';

import { AppText } from '@/components/AppText';
import type { Palette } from '@/theme';

type Props = {
  label: string;
  onPress: () => void;
  palette: Palette;
  /** Quiet buttons are for the way out, next to a solid one for the way forward. */
  kind?: 'solid' | 'quiet';
};

export function Button({ label, onPress, palette, kind = 'solid' }: Props) {
  const isSolid = kind === 'solid';
  return (
    <Pressable
      accessibilityRole="button"
      onPress={onPress}
      style={({ pressed }) => [styles.button, isSolid && { backgroundColor: palette.button }, pressed && styles.pressed]}>
      <AppText variant="strong" color={isSolid ? palette.buttonText : palette.text}>
        {label}
      </AppText>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  button: { minHeight: 56, borderRadius: 16, paddingHorizontal: 24, alignItems: 'center', justifyContent: 'center' },
  pressed: { opacity: 0.7 },
});
