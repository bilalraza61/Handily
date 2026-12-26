import { useKeepAwake } from 'expo-keep-awake';
import { useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useState } from 'react';
import { ScrollView, StyleSheet, useWindowDimensions, View } from 'react-native';
import QRCode from 'react-native-qrcode-svg';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { AppText } from '@/components/AppText';
import { Button } from '@/components/Button';
import { ProblemView } from '@/components/ProblemView';
import { TopBar } from '@/components/TopBar';
import { TransferView } from '@/components/TransferView';
import { encodeAddress, groupCode, toLink } from '@/lib/code';
import { CODE_EXPIRED, describeProblem, type Problem } from '@/lib/errors';
import { formatFiles, totalBytes, transferProgress } from '@/lib/format';
import { useOutbox } from '@/lib/outbox';
import { useOffer } from '@/lib/useOffer';
import { useStopConfirmation } from '@/lib/useStopConfirmation';
import { filled, GUTTER, usePalette } from '@/theme';
import type { Address, LocalFile, Receiver } from '@modules/handily-transfer';

/** Shows the code, and turns into the progress of the transfer once another phone starts to receive. */
export default function Offer() {
  useKeepAwake();
  const router = useRouter();
  const palette = usePalette();
  const outbox = useOutbox();
  // Files shared from another app in the meantime belong to the next offer, not to this one.
  const [files] = useState(outbox.files);
  const { offer, receivers, retry } = useOffer(files);
  const [past, setPast] = useState<Receiver[]>([]);

  // Every update makes a new object, so a phone that comes back shows up again.
  const current = receivers.filter((receiver) => !past.includes(receiver));
  const active = current.filter(({ state }) => state === 'receiving');
  const finished = current.filter(({ state }) => state === 'done');
  const looking = current.find(({ state }) => state === 'looking');
  const stopped = current.find(({ state }) => state === 'stopped');

  useStopConfirmation(active.length > 0, {
    title: 'Stop sending?',
    message: `${names(active)} won’t get the rest of the files for now. You can continue later from History.`,
    stop: 'Stop sending',
  });

  if (offer.status === 'failed') {
    return <ProblemView palette={palette} problem={describeProblem(offer.error)} onRetry={retry} />;
  }

  if (active.length > 0) {
    const progress = average(active.map((receiver) => progressOf(receiver, files)));
    return (
      <TransferView
        level={1 - progress}
        percent={progress}
        isMoving
        title={`Sending to ${names(active)}`}
        files={files}
        bytes={active.length === 1 ? active[0].sentBytes : null}
        completeFiles={active.length === 1 ? active[0].sentFiles : null}
        actions={(colors) => <Button label="Stop" kind="quiet" palette={colors} onPress={() => router.back()} />}
      />
    );
  }

  if (finished.length > 0) {
    return (
      <TransferView
        level={0}
        percent={1}
        title={`Sent to ${names(finished)}`}
        files={files}
        bytes={totalBytes(files)}
        completeFiles={files.length}
        actions={(colors) => (
          <>
            <Button
              label="Done"
              palette={colors}
              onPress={() => {
                if (outbox.files !== files) return router.back();
                outbox.replace([]);
                router.dismissTo('/');
              }}
            />
            <Button
              label="Send to another phone"
              kind="quiet"
              palette={colors}
              onPress={() => setPast(receivers)}
            />
          </>
        )}
      />
    );
  }

  if (offer.status === 'expired') {
    // Once this phone comes back, the progress above takes over again.
    const awaited = offer.mayFinish ? (stopped ?? looking) : undefined;
    const problem = awaited ? describeWait(awaited) : describeProblem(CODE_EXPIRED);
    return <ProblemView palette={palette} problem={problem} onRetry={retry} />;
  }

  return (
    <Code
      address={offer.status === 'ready' ? offer.address : null}
      files={files}
      looking={looking}
      stopped={stopped}
    />
  );
}

type CodeProps = { address: Address | null; files: LocalFile[]; looking?: Receiver; stopped?: Receiver };

function Code({ address, files, looking, stopped }: CodeProps) {
  const router = useRouter();
  const { bottom } = useSafeAreaInsets();
  const { width, height } = useWindowDimensions();
  // On the smallest phones, the code to type still has to fit below.
  const size = Math.min(width - 2 * GUTTER - 2 * QUIET_ZONE, height * 0.34);

  return (
    <View style={[styles.screen, { backgroundColor: filled.background }]}>
      <StatusBar style="dark" />
      <TopBar palette={filled} />
      <ScrollView contentContainerStyle={[styles.content, { paddingBottom: bottom + 24 }]}>
        <AppText variant="title" color={filled.text} accessibilityRole="header">
          Scan this code
        </AppText>
        <AppText color={filled.text} accessibilityLiveRegion="polite" style={styles.hint}>
          {looking
            ? `${looking.name} found your files. Tap Save there to start.`
            : stopped
              ? `${stopped.name} disconnected. It comes back by itself, or when you tap Try again there.`
              : 'On the other phone, open Handily and tap Receive.'}
        </AppText>
        <View style={[styles.tile, { minHeight: size + 2 * QUIET_ZONE }]}>
          {address !== null && (
            <View accessible accessibilityRole="image" accessibilityLabel="QR code for the other phone">
              <QRCode value={toLink(address)} size={size} color={filled.text} backgroundColor="#FFFFFF" />
            </View>
          )}
        </View>
        {address !== null && (
          <>
            <AppText color={filled.muted}>No camera? Type this code:</AppText>
            <AppText
              variant="code"
              color={filled.text}
              selectable
              // Screen readers spell out single characters but try to pronounce groups of them.
              accessibilityLabel={encodeAddress(address).split('').join(' ')}>
              {groupCode(encodeAddress(address))}
            </AppText>
          </>
        )}
        <AppText variant="strong" color={filled.text} style={styles.files}>
          {formatFiles(files)}
        </AppText>
        <AppText color={filled.muted}>The code works for 10 minutes. Both phones need to be on the same Wi-Fi.</AppText>
        {!looking && !stopped && (
          <Button
            label="Send to an iPhone or computer"
            kind="quiet"
            palette={filled}
            onPress={() => router.replace('/browser')}
          />
        )}
      </ScrollView>
    </View>
  );
}

/** For a phone that used the code before it expired. With a new code, someone would have to scan it there. */
function describeWait({ name, state }: Receiver): Problem {
  return state === 'stopped'
    ? {
        title: `${name} disconnected`,
        advice: 'It comes back by itself, or when you tap Try again there, and carries on where it stopped. Until then, keep this screen open.',
        next: 'retry',
        retryButton: { label: 'Make a new code', kind: 'quiet' },
      }
    : {
        title: `${name} found your files`,
        advice: 'Tap Save on that phone to start. Until then, keep this screen open.',
        next: 'retry',
        retryButton: { label: 'Make a new code', kind: 'quiet' },
      };
}

function progressOf(receiver: Receiver, files: LocalFile[]): number {
  return transferProgress(files, receiver.sentBytes, receiver.sentFiles);
}

function average(values: number[]): number {
  return values.reduce((sum, value) => sum + value, 0) / values.length;
}

function names(receivers: Receiver[]): string {
  return receivers.length === 1 ? receivers[0].name : `${receivers.length} phones`;
}

/** Scanners need this much white around a QR code. */
const QUIET_ZONE = 24;

const styles = StyleSheet.create({
  screen: { flex: 1 },
  content: { paddingHorizontal: GUTTER, paddingTop: 8 },
  hint: { marginTop: 8 },
  tile: {
    backgroundColor: '#FFFFFF',
    borderRadius: 24,
    padding: QUIET_ZONE,
    marginVertical: 16,
    alignItems: 'center',
    justifyContent: 'center',
  },
  files: { marginTop: 20 },
});
