import { NotificationFeedbackType, notificationAsync } from 'expo-haptics';
import { useKeepAwake } from 'expo-keep-awake';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useEffect, useMemo } from 'react';
import { ActivityIndicator, FlatList, StyleSheet, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { AppText } from '@/components/AppText';
import { Button } from '@/components/Button';
import { FileRow } from '@/components/FileRow';
import { ProblemView } from '@/components/ProblemView';
import { TopBar } from '@/components/TopBar';
import { TransferView } from '@/components/TransferView';
import { decodeAddress } from '@/lib/code';
import { describeProblem } from '@/lib/errors';
import { formatBytes, formatCount, formatFiles, totalBytes, transferProgress } from '@/lib/format';
import { openFile } from '@/lib/openFile';
import { useIncoming } from '@/lib/useIncoming';
import { useStopConfirmation } from '@/lib/useStopConfirmation';
import { filled, GUTTER, usePalette } from '@/theme';
import type { Address, IncomingTransfer, ReceivedFile } from '@modules/handily-transfer';

const TYPO = {
  title: 'This code has a typo',
  advice: 'Compare it with the other phone, or scan the QR code instead.',
  next: 'new-code',
} as const;

export default function Receive() {
  const { code, also } = useLocalSearchParams<{ code: string; also?: string }>();
  const palette = usePalette();
  const address = useMemo(() => decodeAddress(code, also ? also.split(',') : []), [code, also]);
  if (address === null) return <ProblemView palette={palette} problem={TYPO} onRetry={() => {}} />;
  return <Incoming address={address} />;
}

function Incoming({ address }: { address: Address }) {
  useKeepAwake();
  const router = useRouter();
  const palette = usePalette();
  const { incoming, progress, receive, retry } = useIncoming(address);

  useStopConfirmation(incoming.step === 'receiving', {
    title: 'Stop receiving?',
    message: 'You can continue later from History. Files that have already arrived stay in your Downloads.',
    stop: 'Stop receiving',
  });

  const isDone = incoming.step === 'done';
  useEffect(() => {
    if (isDone) notificationAsync(NotificationFeedbackType.Success);
  }, [isDone]);

  switch (incoming.step) {
    case 'connecting':
      return (
        <View style={[styles.connecting, { backgroundColor: palette.background }]}>
          <ActivityIndicator size="large" color={palette.text} />
          <AppText color={palette.muted} accessibilityLiveRegion="polite">
            Connecting to the other phone
          </AppText>
        </View>
      );

    case 'offered':
      return <OfferedFiles transfer={incoming.transfer} onAccept={() => void receive(incoming.transfer)} />;

    case 'receiving': {
      const { files, senderName } = incoming.transfer;
      const received = transferProgress(files, progress.receivedBytes, progress.receivedFiles);
      return (
        <TransferView
          level={received}
          percent={received}
          isMoving={progress.isConnected}
          title={progress.isConnected ? `From ${senderName}` : `Reconnecting to ${senderName}`}
          files={files}
          bytes={progress.receivedBytes}
          completeFiles={progress.receivedFiles}
          actions={(colors) => <Button label="Stop" kind="quiet" palette={colors} onPress={() => router.back()} />}
        />
      );
    }

    case 'done':
      return <SavedFiles files={incoming.files} />;

    case 'failed':
      return <ProblemView palette={palette} problem={describeProblem(incoming.error)} onRetry={retry} />;
  }
}

function OfferedFiles({ transfer, onAccept }: { transfer: IncomingTransfer; onAccept: () => void }) {
  const palette = usePalette();
  const { bottom } = useSafeAreaInsets();
  const total = totalBytes(transfer.files);
  const { keptBytes, freeBytes } = transfer;
  const missingBytes = (total ?? 0) - keptBytes;
  const kept = total ? `${Math.floor((keptBytes / total) * 100)}%` : formatBytes(keptBytes);
  return (
    <View style={[styles.screen, { backgroundColor: palette.background }]}>
      <StatusBar style={palette.isDark ? 'light' : 'dark'} />
      <TopBar palette={palette} />
      <FlatList
        data={transfer.files}
        keyExtractor={(_, index) => String(index)}
        contentContainerStyle={styles.list}
        ListHeaderComponent={
          <View style={styles.header}>
            <AppText variant="title" color={palette.text} accessibilityRole="header">
              {transfer.senderName} wants to send you {formatFiles(transfer.files)}
            </AppText>
            {keptBytes > 0 && (
              <AppText color={palette.muted}>{kept} is already on this phone. Only the rest will be sent.</AppText>
            )}
          </View>
        }
        renderItem={({ item }) => <FileRow file={item} palette={palette} />}
      />
      <View style={[styles.footer, { paddingBottom: bottom + 24 }]}>
        {missingBytes < freeBytes ? (
          <Button
            label={keptBytes > 0 ? 'Continue' : `Save ${formatCount(transfer.files.length)}`}
            palette={palette}
            onPress={onAccept}
          />
        ) : (
          <AppText color={palette.danger}>
            This phone has only {formatBytes(freeBytes)} left. Free up {formatBytes(missingBytes - freeBytes)}{' '}
            to receive {transfer.files.length === 1 ? 'this file' : 'these files'}.
          </AppText>
        )}
      </View>
    </View>
  );
}

function SavedFiles({ files }: { files: ReceivedFile[] }) {
  const router = useRouter();
  const { bottom } = useSafeAreaInsets();
  const saved = files.filter(({ uri }) => uri !== null);
  return (
    <View style={[styles.screen, { backgroundColor: filled.background }]}>
      <StatusBar style="dark" />
      <TopBar palette={filled} />
      <FlatList
        data={files}
        keyExtractor={(_, index) => String(index)}
        contentContainerStyle={styles.list}
        ListHeaderComponent={
          <View style={styles.header} accessibilityLiveRegion="polite">
            <AppText variant="title" color={filled.text} accessibilityRole="header">
              {saved.length === files.length
                ? `Saved ${formatCount(files.length)}`
                : `Saved ${saved.length} of ${formatCount(files.length)}`}
            </AppText>
            <AppText color={filled.muted}>
              {saved.length === 0 ? 'The other phone could not read them.' : 'In the Handily folder in your Downloads.'}
            </AppText>
          </View>
        }
        renderItem={({ item: { uri, ...file } }) => (
          <FileRow
            file={{ ...file, uri }}
            palette={filled}
            note={uri === null ? 'The other phone couldn’t read this file' : undefined}
            onPress={uri === null ? undefined : () => openFile(uri)}
          />
        )}
      />
      <View style={[styles.footer, { paddingBottom: bottom + 24 }]}>
        <Button label="Done" palette={filled} onPress={() => router.dismissTo('/')} />
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1 },
  connecting: { flex: 1, alignItems: 'center', justifyContent: 'center', gap: 20 },
  list: { paddingHorizontal: GUTTER, paddingBottom: 16 },
  header: { marginTop: 8, marginBottom: 16, gap: 8 },
  footer: { paddingHorizontal: GUTTER, paddingTop: 12 },
});
