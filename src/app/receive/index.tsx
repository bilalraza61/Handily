import { CameraView, useCameraPermissions } from 'expo-camera';
import { useIsFocused, useLocalSearchParams, useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useState } from 'react';
import { Linking, StyleSheet, useWindowDimensions, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import Svg, { Path } from 'react-native-svg';

import { AppText } from '@/components/AppText';
import { Button } from '@/components/Button';
import { TopBar } from '@/components/TopBar';
import { parseLink } from '@/lib/code';
import { GUTTER, usePalette } from '@/theme';

export default function Scan() {
  const [permission, requestPermission] = useCameraPermissions();
  if (permission === null) return null;
  if (permission.granted) return <Scanner />;
  return <CameraRequest onAllow={permission.canAskAgain ? requestPermission : Linking.openSettings} />;
}

function Scanner() {
  const router = useRouter();
  const isFocused = useIsFocused();
  // The phone that a stopped transfer came from.
  const { from } = useLocalSearchParams<{ from?: string }>();
  const { bottom } = useSafeAreaInsets();
  const [isForeign, setIsForeign] = useState(false);

  const read = (text: string) => {
    const link = parseLink(text);
    setIsForeign(link === null);
    if (link !== null) router.navigate({ pathname: '/receive/[code]', params: link });
  };

  return (
    <View style={styles.camera}>
      <StatusBar style="light" />
      {/* This screen stays open below the next ones. The camera's own `active` property turns it off on iOS only. */}
      {isFocused && (
        <CameraView
          style={StyleSheet.absoluteFill}
          barcodeScannerSettings={{ barcodeTypes: ['qr'] }}
          onBarcodeScanned={({ data }) => read(data)}
        />
      )}
      <Finder />
      <TopBar palette={ON_CAMERA} />
      <View style={[styles.instructions, { paddingBottom: bottom + 24 }]}>
        <AppText variant="title" color={ON_CAMERA.text} accessibilityRole="header">
          Scan the code
        </AppText>
        <AppText color={ON_CAMERA.text} accessibilityLiveRegion="polite" style={styles.hint}>
          {isForeign
            ? 'That code isn’t from Handily. On the other phone, open Handily and tap Send.'
            : from
              ? `On ${from}, open Handily and tap History, then Continue. Or send the same files again.`
              : 'On the other phone, open Handily, tap Send and pick the files.'}
        </AppText>
        <Button
          label="Type the code instead"
          palette={{ ...ON_CAMERA, button: '#FFFFFF', buttonText: '#1B1842' }}
          onPress={() => router.push('/receive/type')}
        />
        <Button
          label="From an iPhone or computer"
          kind="quiet"
          palette={ON_CAMERA}
          onPress={() => router.replace('/browser?receive=1')}
        />
      </View>
    </View>
  );
}

/** Darkens everything but a square in the upper half, clear of the instructions. */
function Finder() {
  const { width, height } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const screenHeight = height + insets.top + insets.bottom;
  const side = Math.min(width - 2 * 48, height * 0.36);
  const x = (width - side) / 2;
  const y = insets.top + 72;
  const r = 28;
  const hole = `M${x + r} ${y}h${side - 2 * r}a${r} ${r} 0 0 1 ${r} ${r}v${side - 2 * r}a${r} ${r} 0 0 1 ${-r} ${r}h${-(side - 2 * r)}a${r} ${r} 0 0 1 ${-r} ${-r}v${-(side - 2 * r)}a${r} ${r} 0 0 1 ${r} ${-r}z`;
  return (
    <Svg style={StyleSheet.absoluteFill} pointerEvents="none">
      <Path d={`M0 0h${width}v${screenHeight}h${-width}z${hole}`} fill="#14122F" fillOpacity={0.72} fillRule="evenodd" />
      <Path d={hole} fill="none" stroke="#FFFFFF" strokeWidth={3} />
    </Svg>
  );
}

function CameraRequest({ onAllow }: { onAllow: () => void }) {
  const router = useRouter();
  const palette = usePalette();
  const { bottom } = useSafeAreaInsets();
  return (
    <View style={[styles.request, { backgroundColor: palette.background, paddingBottom: bottom + 24 }]}>
      <StatusBar style={palette.isDark ? 'light' : 'dark'} />
      <TopBar palette={palette} />
      <View style={styles.requestContent}>
        <View style={styles.requestText}>
          <AppText variant="title" color={palette.text} accessibilityRole="header">
            Scan the code on the other phone
          </AppText>
          <AppText color={palette.muted}>Handily needs the camera for this and doesn’t record anything.</AppText>
        </View>
        <Button label="Allow camera" palette={palette} onPress={onAllow} />
        <Button
          label="Type the code instead"
          kind="quiet"
          palette={palette}
          onPress={() => router.push('/receive/type')}
        />
        <Button
          label="From an iPhone or computer"
          kind="quiet"
          palette={palette}
          onPress={() => router.replace('/browser?receive=1')}
        />
      </View>
    </View>
  );
}

const ON_CAMERA = {
  background: '#14122F',
  text: '#FFFFFF',
  muted: '#FFFFFF',
  line: '#FFFFFF',
  surface: '#14122F',
  button: '#FFFFFF',
  buttonText: '#1B1842',
  danger: '#FFFFFF',
  isDark: true,
};

const styles = StyleSheet.create({
  camera: { flex: 1, backgroundColor: ON_CAMERA.background },
  instructions: { flex: 1, justifyContent: 'flex-end', paddingHorizontal: GUTTER },
  hint: { marginTop: 8, marginBottom: 24 },
  request: { flex: 1 },
  requestContent: { flex: 1, paddingHorizontal: GUTTER, gap: 8 },
  requestText: { flex: 1, justifyContent: 'flex-end', gap: 12, marginBottom: 24 },
});
