import { useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { Linking, StyleSheet, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { AppText } from '@/components/AppText';
import { Button } from '@/components/Button';
import { TopBar } from '@/components/TopBar';
import type { Problem } from '@/lib/errors';
import { GUTTER, type Palette } from '@/theme';

type Props = { problem: Problem; palette: Palette; onRetry: () => void };

export function ProblemView({ problem, palette, onRetry }: Props) {
  const router = useRouter();
  const { bottom } = useSafeAreaInsets();
  return (
    <View style={[styles.screen, { backgroundColor: palette.background, paddingBottom: bottom + 24 }]}>
      <StatusBar style={palette.isDark ? 'light' : 'dark'} />
      <TopBar palette={palette} />
      <View style={styles.content}>
        <View style={styles.text} accessibilityLiveRegion="polite">
          <AppText variant="title" color={palette.text} accessibilityRole="header">
            {problem.title}
          </AppText>
          <AppText color={palette.muted}>{problem.advice}</AppText>
        </View>
        {problem.next === 'retry' ? (
          <Button
            label={problem.retryButton?.label ?? 'Try again'}
            kind={problem.retryButton?.kind}
            palette={palette}
            onPress={onRetry}
          />
        ) : (
          <Button label="Scan a new code" palette={palette} onPress={() => router.dismissTo('/receive')} />
        )}
        {problem.settings && (
          <Button label="Open settings" kind="quiet" palette={palette} onPress={() => Linking.openSettings()} />
        )}
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1 },
  content: { flex: 1, paddingHorizontal: GUTTER, gap: 8 },
  text: { flex: 1, justifyContent: 'flex-end', gap: 12, marginBottom: 24 },
});
