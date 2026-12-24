import { useRouter } from 'expo-router';
import { Pressable, StyleSheet, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Glyph } from '@/components/Glyph';
import type { Palette } from '@/theme';

export function TopBar({ palette }: { palette: Pick<Palette, 'text'> }) {
  const router = useRouter();
  const { top } = useSafeAreaInsets();
  return (
    <View style={[styles.bar, { paddingTop: top + 4 }]}>
      <Pressable
        accessibilityRole="button"
        accessibilityLabel="Back"
        // A link can open a screen directly, without anything to go back to.
        onPress={() => (router.canGoBack() ? router.back() : router.replace('/'))}
        style={({ pressed }) => [styles.button, pressed && styles.pressed]}>
        <Glyph name="back" color={palette.text} />
      </Pressable>
    </View>
  );
}

const styles = StyleSheet.create({
  bar: { paddingHorizontal: 12 },
  button: { width: 48, height: 48, alignItems: 'center', justifyContent: 'center' },
  pressed: { opacity: 0.5 },
});
