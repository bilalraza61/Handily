import { useFocusEffect } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useCallback, useState } from 'react';
import { Alert, Linking, SectionList, StyleSheet, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { AppText } from '@/components/AppText';
import { Button } from '@/components/Button';
import { FileRow } from '@/components/FileRow';
import { TopBar } from '@/components/TopBar';
import { formatTime } from '@/lib/format';
import { clearHistory, loadHistory, type HistoryEntry } from '@/lib/history';
import { openFile } from '@/lib/openFile';
import { GUTTER, usePalette } from '@/theme';

const PRIVACY_POLICY = 'https://github.com/bilalraza61/Handily/blob/master/PRIVACY.md';

export default function History() {
  const palette = usePalette();
  const { bottom } = useSafeAreaInsets();
  const [entries, setEntries] = useState<HistoryEntry[] | null>(null);

  useFocusEffect(
    useCallback(() => {
      loadHistory().then(setEntries);
    }, []),
  );

  const confirmClear = () =>
    Alert.alert('Clear the history?', 'The files themselves stay where they are.', [
      { text: 'Cancel', style: 'cancel' },
      { text: 'Clear', style: 'destructive', onPress: () => clearHistory().then(() => setEntries([])) },
    ]);

  return (
    <View style={[styles.screen, { backgroundColor: palette.background }]}>
      <StatusBar style={palette.isDark ? 'light' : 'dark'} />
      <TopBar palette={palette} />
      <SectionList
        sections={(entries ?? []).map((entry) => ({ entry, data: entry.files }))}
        keyExtractor={(_, index) => String(index)}
        stickySectionHeadersEnabled={false}
        contentContainerStyle={[styles.list, { paddingBottom: bottom + 24 }]}
        ListHeaderComponent={
          <AppText variant="title" color={palette.text} accessibilityRole="header" style={styles.title}>
            History
          </AppText>
        }
        ListEmptyComponent={
          entries ? (
            <AppText color={palette.muted}>Files you send and receive show up here. Tap a received one to open it.</AppText>
          ) : undefined
        }
        renderSectionHeader={({ section: { entry } }) => (
          <View style={styles.entry}>
            <AppText variant="strong" color={palette.text} style={styles.peer} numberOfLines={1}>
              {entry.direction === 'sent' ? `To ${entry.peer}` : `From ${entry.peer}`}
            </AppText>
            <AppText variant="small" color={palette.muted}>
              {formatTime(entry.time)}
            </AppText>
          </View>
        )}
        renderItem={({ item: { uri, ...file } }) => (
          <FileRow file={{ ...file, uri }} palette={palette} onPress={uri === null ? undefined : () => openFile(uri)} />
        )}
        ListFooterComponent={
          entries ? (
            <View style={styles.actions}>
              {entries.length > 0 && (
                <Button label="Clear history" kind="quiet" palette={palette} onPress={confirmClear} />
              )}
              <Button
                label="Privacy policy"
                kind="quiet"
                palette={palette}
                onPress={() => Linking.openURL(PRIVACY_POLICY)}
              />
            </View>
          ) : undefined
        }
      />
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1 },
  list: { paddingHorizontal: GUTTER },
  title: { marginTop: 8, marginBottom: 8 },
  entry: { flexDirection: 'row', alignItems: 'baseline', justifyContent: 'space-between', gap: 16, marginTop: 24 },
  peer: { flex: 1 },
  actions: { alignItems: 'flex-start', marginLeft: -24, marginTop: 24 },
});
