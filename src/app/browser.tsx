import HandilyTransfer, { type BrowserAddress, type BrowserFile, type Visitor } from '@modules/handily-transfer';
import { useKeepAwake } from 'expo-keep-awake';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useState } from 'react';
import { ScrollView, StyleSheet, useWindowDimensions, View } from 'react-native';
import QRCode from 'react-native-qrcode-svg';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { AppText } from '@/components/AppText';
import { Button } from '@/components/Button';
import { FileRow } from '@/components/FileRow';
import { ProblemView } from '@/components/ProblemView';
import { TopBar } from '@/components/TopBar';
import { CODE_EXPIRED, describeProblem } from '@/lib/errors';
import { formatBytes, formatFiles } from '@/lib/format';
import { openFile } from '@/lib/openFile';
import { useOutbox } from '@/lib/outbox';
import { useBrowserShare } from '@/lib/useBrowserShare';
import { useStopConfirmation } from '@/lib/useStopConfirmation';
import { filled, GUTTER, usePalette, type Palette } from '@/theme';

/** For devices without this app: shows the way to a page in their browser, and what happens there. */
export default function Browser() {
  useKeepAwake();
  const router = useRouter();
  const palette = usePalette();
  const outbox = useOutbox();
  // Set when the person has no files to send.
  const { receive } = useLocalSearchParams<{ receive?: string }>();
  // Files shared from another app in the meantime do not belong here.
  const [files] = useState(receive ? [] : outbox.files);
  const { share, visitors, moved, retry } = useBrowserShare(files);
  const [wantsMore, setWantsMore] = useState(false);

  const asking = visitors.find(({ state }) => state === 'asking');
  const connected = visitors.filter(({ state }) => state === 'allowed');
  const moving = connected.filter(({ movement }) => movement !== null);

  useStopConfirmation(moving.length > 0, {
    title: 'Stop the transfer?',
    message: 'Files that are not complete have to start again.',
    stop: 'Stop',
  });

  if (share.status === 'failed') {
    return <ProblemView palette={palette} problem={describeProblem(share.error)} onRetry={retry} />;
  }

  if (asking) {
    const answer = (isAllowed: boolean) => {
      setWantsMore(false);
      HandilyTransfer.answerVisitor(asking.id, isAllowed);
    };
    return <Question visitor={asking} canGetFiles={files.length > 0} palette={palette} onAnswer={answer} />;
  }

  const finish = () => {
    const hasSent = moved.some(({ uri }) => uri === null);
    // Other files have been shared to this app in the meantime, or nothing has happened yet.
    if (moved.length === 0 || (hasSent && outbox.files !== files)) return router.back();
    if (hasSent) outbox.replace([]);
    router.dismissTo('/');
  };

  if (connected.length > 0 && !wantsMore) {
    return (
      <Connected
        visitors={connected}
        moved={moved}
        palette={palette}
        onDone={finish}
        onConnectMore={share.status === 'ready' ? () => setWantsMore(true) : undefined}
      />
    );
  }

  if (share.status === 'expired') {
    return <ProblemView palette={palette} problem={describeProblem(CODE_EXPIRED)} onRetry={retry} />;
  }

  return (
    <Invitation
      address={share.status === 'ready' ? share.address : null}
      summary={files.length > 0 ? formatFiles(files) : 'Ready to receive files'}
    />
  );
}

function Invitation({ address, summary }: { address: BrowserAddress | null; summary: string }) {
  const { bottom } = useSafeAreaInsets();
  const { width, height } = useWindowDimensions();
  const size = Math.min(width - 2 * GUTTER - 2 * QUIET_ZONE, height * 0.28);
  const link = address && `http://${address.hosts[0]}:${address.port}`;

  return (
    <View style={[styles.screen, { backgroundColor: filled.background }]}>
      <StatusBar style="dark" />
      <TopBar palette={filled} />
      <ScrollView contentContainerStyle={[styles.content, { paddingBottom: bottom + 24 }]}>
        <AppText variant="title" color={filled.text} accessibilityRole="header">
          Scan with the camera
        </AppText>
        <AppText color={filled.text} style={styles.hint}>
          On an iPhone or iPad, open the Camera app, point it here and tap the link.
        </AppText>
        <View style={[styles.tile, { minHeight: size + 2 * QUIET_ZONE }]}>
          {address !== null && (
            <View accessible accessibilityRole="image" accessibilityLabel="QR code for the other device">
              <QRCode value={`${link}/#${address.key}`} size={size} color={filled.text} backgroundColor="#FFFFFF" />
            </View>
          )}
        </View>
        {address !== null && (
          <>
            <AppText color={filled.muted}>On a computer, type this into the browser:</AppText>
            <AppText variant="strong" color={filled.text} selectable>
              {link}
            </AppText>
            <AppText color={filled.muted} style={styles.hint}>
              Then type this code:
            </AppText>
            <AppText variant="code" color={filled.text} accessibilityLabel={address.code.split('').join(' ')}>
              {`${address.code.slice(0, 3)} ${address.code.slice(3)}`}
            </AppText>
          </>
        )}
        <AppText variant="strong" color={filled.text} style={styles.summary}>
          {summary}
        </AppText>
        <AppText color={filled.muted}>
          Both devices need to be on the same Wi-Fi. Files sent to a browser are not encrypted, so use this at home or on
          your own hotspot, not on public Wi-Fi.
        </AppText>
      </ScrollView>
    </View>
  );
}

type QuestionProps = {
  visitor: Visitor;
  canGetFiles: boolean;
  palette: Palette;
  onAnswer: (isAllowed: boolean) => void;
};

function Question({ visitor, canGetFiles, palette, onAnswer }: QuestionProps) {
  const { bottom } = useSafeAreaInsets();
  return (
    <View style={[styles.screen, { backgroundColor: palette.background }]}>
      <StatusBar style={palette.isDark ? 'light' : 'dark'} />
      <TopBar palette={palette} />
      <ScrollView contentContainerStyle={[styles.question, { paddingBottom: bottom + 24 }]}>
        <View style={styles.questionText} accessibilityLiveRegion="polite">
          <AppText variant="title" color={palette.text} accessibilityRole="header">
            Allow this {visitor.name}?
          </AppText>
          <AppText color={palette.muted}>
            {canGetFiles
              ? 'It can then download your files and send files to this phone.'
              : 'It can then send files to this phone.'}
          </AppText>
          <AppText color={palette.text}>Only allow it if it shows this number:</AppText>
          <AppText variant="hero" color={palette.text}>
            {visitor.number}
          </AppText>
        </View>
        <Button label="Allow" palette={palette} onPress={() => onAnswer(true)} />
        <Button label="Don’t allow" kind="quiet" palette={palette} onPress={() => onAnswer(false)} />
      </ScrollView>
    </View>
  );
}

type ConnectedProps = {
  visitors: Visitor[];
  moved: BrowserFile[];
  palette: Palette;
  onDone: () => void;
  /** Not there once the link has expired. */
  onConnectMore?: () => void;
};

function Connected({ visitors, moved, palette, onDone, onConnectMore }: ConnectedProps) {
  const { bottom } = useSafeAreaInsets();
  return (
    <View style={[styles.screen, { backgroundColor: palette.background }]}>
      <StatusBar style={palette.isDark ? 'light' : 'dark'} />
      <TopBar palette={palette} />
      <ScrollView style={styles.screen} contentContainerStyle={styles.content}>
        <AppText variant="title" color={palette.text} accessibilityRole="header">
          {visitors.length === 1 ? `Connected to ${visitors[0].name}` : `Connected to ${visitors.length} devices`}
        </AppText>
        <AppText color={palette.muted} style={styles.hint}>
          Go on in the browser there, and keep this screen open.
        </AppText>
        {visitors.map((visitor) => (
          <VisitorRow key={visitor.id} visitor={visitor} palette={palette} />
        ))}
        {moved.map(({ visitorName, name, size, uri }, index) => (
          <FileRow
            key={moved.length - index}
            file={{ name, size, uri }}
            note={`${uri === null ? 'Sent to' : 'Received from'} ${visitorName}${size === null ? '' : `, ${formatBytes(size)}`}`}
            palette={palette}
            onPress={uri === null ? undefined : () => openFile(uri)}
          />
        ))}
      </ScrollView>
      <View style={[styles.footer, { paddingBottom: bottom + 16 }]}>
        <Button label="Done" palette={palette} onPress={onDone} />
        {onConnectMore && (
          <Button label="Connect another device" kind="quiet" palette={palette} onPress={onConnectMore} />
        )}
      </View>
    </View>
  );
}

function VisitorRow({ visitor, palette }: { visitor: Visitor; palette: Palette }) {
  const { name, movement } = visitor;
  const percent = movement?.size ? Math.min(Math.floor((movement.bytes / movement.size) * 100), 100) : null;
  return (
    <View style={[styles.visitor, { borderBottomColor: palette.line }]}>
      <View style={styles.visitorHead}>
        <View style={styles.screen}>
          <AppText variant="strong" color={palette.text}>
            {name}
          </AppText>
          <AppText variant="small" color={palette.muted} numberOfLines={1} ellipsizeMode="middle">
            {movement === null
              ? 'Nothing on its way'
              : `${movement.direction === 'sending' ? 'Sending' : 'Receiving'} ${movement.name}`}
          </AppText>
        </View>
        <Button
          label="Disconnect"
          kind="quiet"
          palette={palette}
          onPress={() => HandilyTransfer.answerVisitor(visitor.id, false)}
        />
      </View>
      {movement !== null && (
        <>
          <View
            accessible
            accessibilityRole="progressbar"
            accessibilityLabel={movement.name}
            accessibilityValue={percent === null ? undefined : { min: 0, max: 100, now: percent }}
            style={[styles.track, { backgroundColor: palette.surface }]}>
            <View style={[styles.bar, { backgroundColor: filled.background, width: `${percent ?? 0}%` }]} />
          </View>
          <AppText variant="small" color={palette.muted}>
            {movement.size === null
              ? formatBytes(movement.bytes)
              : `${formatBytes(movement.bytes)} of ${formatBytes(movement.size)}`}
          </AppText>
        </>
      )}
    </View>
  );
}

/** Scanners need this much white around a QR code. */
const QUIET_ZONE = 24;

const styles = StyleSheet.create({
  screen: { flex: 1 },
  content: { paddingHorizontal: GUTTER, paddingTop: 8, paddingBottom: 16 },
  hint: { marginTop: 8 },
  tile: {
    backgroundColor: '#FFFFFF',
    borderRadius: 24,
    padding: QUIET_ZONE,
    marginVertical: 16,
    alignItems: 'center',
    justifyContent: 'center',
  },
  summary: { marginTop: 20 },
  question: { flexGrow: 1, paddingHorizontal: GUTTER, gap: 8 },
  questionText: { flex: 1, justifyContent: 'flex-end', gap: 12, marginBottom: 24 },
  footer: { paddingHorizontal: GUTTER, paddingTop: 12, gap: 8 },
  visitor: { paddingVertical: 12, gap: 6, borderBottomWidth: StyleSheet.hairlineWidth },
  visitorHead: { flexDirection: 'row', alignItems: 'center' },
  track: { height: 10, borderRadius: 5, overflow: 'hidden' },
  bar: { height: 10 },
});
