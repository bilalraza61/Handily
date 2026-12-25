import { StatusBar } from 'expo-status-bar';
import type { ReactNode } from 'react';
import { StyleSheet, useWindowDimensions, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { AppText } from '@/components/AppText';
import { Vessel } from '@/components/Vessel';
import { formatBytes, formatCount, totalBytes } from '@/lib/format';
import { GUTTER, type, usePalette, type Palette } from '@/theme';

type Props = {
  /** How much of the files is on this phone, from 0 to 1. */
  level: number;
  percent: number;
  isMoving?: boolean;
  title: string;
  files: { size: number | null }[];
  /** Null when several phones are receiving and one number would not be true for all of them. */
  bytes: number | null;
  completeFiles: number | null;
  actions: (palette: Palette) => ReactNode;
};

export function TransferView({ level, percent, isMoving = false, title, files, bytes, completeFiles, actions }: Props) {
  const { isDark } = usePalette();
  const { top, bottom } = useSafeAreaInsets();
  const { width } = useWindowDimensions();
  // "100%" has to fit on one line, even on a small phone.
  const percentSize = Math.min(type.percent.fontSize, width * 0.35);
  const total = totalBytes(files);
  const whole = Math.floor(percent * 100);

  return (
    <>
      <StatusBar style={isDark && level < 0.97 ? 'light' : 'dark'} />
      <Vessel level={level} isMoving={isMoving}>
        {(palette) => (
          <View style={[styles.content, { paddingTop: top + 24, paddingBottom: bottom + 24 }]}>
            <View
              accessible
              accessibilityRole="progressbar"
              accessibilityLabel={title}
              accessibilityValue={{ min: 0, max: 100, now: whole }}>
              <AppText variant="percent" color={palette.text} style={{ fontSize: percentSize }}>
                {whole}
                <AppText variant="hero" color={palette.text}>
                  %
                </AppText>
              </AppText>
              <AppText variant="title" color={palette.text}>
                {title}
              </AppText>
            </View>
            <View style={styles.details}>
              <AppText color={palette.muted}>
                {completeFiles === null || files.length === 1
                  ? formatCount(files.length)
                  : `${completeFiles} of ${formatCount(files.length)}`}
              </AppText>
              {bytes !== null && (
                <AppText color={palette.muted}>
                  {total === null ? formatBytes(bytes) : `${formatBytes(bytes)} of ${formatBytes(total)}`}
                </AppText>
              )}
            </View>
            <View style={styles.actions}>{actions(palette)}</View>
          </View>
        )}
      </Vessel>
    </>
  );
}

const styles = StyleSheet.create({
  content: { flex: 1, paddingHorizontal: GUTTER },
  details: { marginTop: 12 },
  actions: { flex: 1, justifyContent: 'flex-end', gap: 8 },
});
