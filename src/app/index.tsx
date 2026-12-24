import { useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { Pressable, StyleSheet, useWindowDimensions, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { AppText } from '@/components/AppText';
import { Glyph } from '@/components/Glyph';
import { Wave, WAVE_HEIGHT } from '@/components/Vessel';
import { filled, GUTTER, usePalette, type Palette } from '@/theme';

/** Two halves of one screen: the empty one receives, the one full of files sends. */
export default function Home() {
  const router = useRouter();
  const palette = usePalette();
  const insets = useSafeAreaInsets();
  const { width } = useWindowDimensions();

  return (
    <View style={[styles.screen, { backgroundColor: palette.background }]}>
      <StatusBar style={palette.isDark ? 'light' : 'dark'} />
      <View style={[styles.bar, { paddingTop: insets.top + 8 }]}>
        <AppText variant="strong" color={palette.text} accessibilityRole="header">
          Handily
        </AppText>
        <Pressable
          accessibilityRole="button"
          onPress={() => router.push('/history')}
          style={({ pressed }) => [styles.history, pressed && styles.pressed]}>
          <AppText variant="strong" color={palette.text}>
            History
          </AppText>
        </Pressable>
      </View>

      <Half
        title="Receive"
        hint="Scan the code on the other phone"
        icon="down"
        palette={palette}
        onPress={() => router.push('/receive')}
      />
      <View style={styles.surface}>
        <Wave width={width} />
      </View>
      <Half
        title="Send"
        hint="Pick files, then show a code"
        icon="up"
        palette={filled}
        paddingBottom={insets.bottom}
        onPress={() => router.push('/send')}
      />
    </View>
  );
}

type HalfProps = {
  title: string;
  hint: string;
  icon: 'up' | 'down';
  palette: Palette;
  paddingBottom?: number;
  onPress: () => void;
};

function Half({ title, hint, icon, palette, paddingBottom = 0, onPress }: HalfProps) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={title}
      accessibilityHint={hint}
      onPress={onPress}
      style={[styles.half, { backgroundColor: palette.background, paddingBottom: paddingBottom + 36 }]}>
      {({ pressed }) => (
        <View style={pressed && styles.pressed}>
          <View style={styles.title}>
            <AppText variant="hero" color={palette.text}>
              {title}
            </AppText>
            <Glyph name={icon} color={palette.text} size={44} />
          </View>
          <AppText color={palette.muted}>{hint}</AppText>
        </View>
      )}
    </Pressable>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1 },
  bar: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingLeft: GUTTER,
    paddingRight: GUTTER - 12,
  },
  history: { minHeight: 48, paddingHorizontal: 12, justifyContent: 'center' },
  half: { flex: 1, justifyContent: 'flex-end', paddingHorizontal: GUTTER },
  title: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
  surface: { height: WAVE_HEIGHT, marginBottom: -1, overflow: 'hidden' },
  pressed: { opacity: 0.6 },
});
