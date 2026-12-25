import HandilyTransfer from '@modules/handily-transfer';
import { useFocusEffect, useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useCallback, useState } from 'react';
import { Alert, Linking, Pressable, SectionList, StyleSheet, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { AppText } from '@/components/AppText';
import { Button } from '@/components/Button';
import { FileRow } from '@/components/FileRow';
import { Glyph } from '@/components/Glyph';
import { TopBar } from '@/components/TopBar';
import { formatTime } from '@/lib/format';
import { canContinue, clearHistory, loadHistory, removeFromHistory, type HistoryEntry } from '@/lib/history';
import { openFile } from '@/lib/openFile';
import { useOutbox } from '@/lib/outbox';
import { GUTTER, usePalette } from '@/theme';

const PRIVACY_POLICY = 'https://github.com/bilalraza61/Handily/blob/master/PRIVACY.md';

export default function History() {
  const palette = usePalette();
  const router = useRouter();
  const outbox = useOutbox();
  const { bottom } = useSafeAreaInsets();
  const [entries, setEntries] = useState<HistoryEntry[] | null>(null);

  useFocusEffect(
    useCallback(() => {
      loadHistory().then(setEntries);
    }, []),
  );

  const change = async (action: Promise<void>) => {
    await action;
    setEntries(await loadHistory());
  };

  const confirmClear = () =>
    Alert.alert(
      'Clear the history?',
      entries?.some(({ stopped }) => stopped)
        ? 'Transfers that stopped can’t continue afterwards. Complete files stay where they are.'
        : 'The files themselves stay where they are.',
      [
        { text: 'Cancel', style: 'cancel' },
        { text: 'Clear', style: 'destructive', onPress: () => change(clearHistory()) },
      ],
    );

  const confirmRemove = (entry: HistoryEntry) =>
    Alert.alert('Give up on this transfer?', 'It can’t continue afterwards. Complete files stay where they are.', [
      { text: 'Cancel', style: 'cancel' },
      { text: 'Give up', style: 'destructive', onPress: () => change(removeFromHistory(entry)) },
    ]);

  const resume = async ({ direction, peer, stopped }: HistoryEntry) => {
    if (direction === 'received') return router.push({ pathname: '/receive', params: { from: peer } });
    const files = await HandilyTransfer.findFiles(stopped!.uris);
    outbox.replace(files);
    if (files.length === stopped!.uris.length) return router.push('/send/offer');
    router.push('/send');
    Alert.alert(
      'Pick the files again',
      'Handily can no longer open all of them. Pick the same ones, and the transfer still carries on where it stopped.',
    );
  };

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
          <>
            <View style={styles.entry}>
              <AppText variant="strong" color={palette.text} style={styles.peer} numberOfLines={1}>
                {entry.direction === 'sent' ? `To ${entry.peer}` : `From ${entry.peer}`}
              </AppText>
              <AppText variant="small" color={palette.muted}>
                {formatTime(entry.time)}
              </AppText>
            </View>
            {entry.stopped && (
              <View style={styles.stopped}>
                <AppText color={palette.muted} style={styles.peer}>
                  Stopped at {Math.floor(entry.stopped.progress * 100)}%
                </AppText>
                {canContinue(entry) && <Button label="Continue" palette={palette} onPress={() => resume(entry)} />}
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel={`Give up on the transfer ${entry.direction === 'sent' ? 'to' : 'from'} ${entry.peer}`}
                  onPress={() => confirmRemove(entry)}
                  style={({ pressed }) => [styles.remove, pressed && styles.pressed]}>
                  <Glyph name="close" color={palette.muted} size={18} />
                </Pressable>
              </View>
            )}
          </>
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
  stopped: { flexDirection: 'row', alignItems: 'center', gap: 4, marginTop: 4 },
  remove: { width: 48, height: 48, alignItems: 'center', justifyContent: 'center', marginRight: -15 },
  pressed: { opacity: 0.5 },
  actions: { alignItems: 'flex-start', marginLeft: -24, marginTop: 24 },
});
