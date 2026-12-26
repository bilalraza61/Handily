import HandilyTransfer from '@modules/handily-transfer';
import { useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { Alert, FlatList, Pressable, StyleSheet, useWindowDimensions, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { AppText } from '@/components/AppText';
import { Button } from '@/components/Button';
import { AddRow, FileRow } from '@/components/FileRow';
import { Glyph } from '@/components/Glyph';
import { TopBar } from '@/components/TopBar';
import { Wave, WAVE_HEIGHT } from '@/components/Vessel';
import { formatFiles } from '@/lib/format';
import { useOutbox } from '@/lib/outbox';
import { filled, GUTTER, usePalette } from '@/theme';

const PHOTOS_AND_VIDEOS = ['image/*', 'video/*'];

/** On a split screen there is no room left for the files if the buttons stay in place. */
const ROOMY_HEIGHT = 536;

export default function ChooseFiles() {
  const router = useRouter();
  const palette = usePalette();
  const { bottom } = useSafeAreaInsets();
  const { width, height, fontScale } = useWindowDimensions();
  const isRoomy = height >= ROOMY_HEIGHT;
  const { files, add, remove } = useOutbox();

  const pick = async (types: string[]) => {
    const chosen = files.map(({ uri }) => uri);
    try {
      add(await HandilyTransfer.pickFiles(types, chosen));
    } catch {
      Alert.alert('Can’t open the file picker', 'Share the files to Handily from your gallery or file manager instead.');
    }
  };

  const sources = (
    <>
      <AddRow label="Photos and videos" palette={palette} onPress={() => pick(PHOTOS_AND_VIDEOS)} />
      <AddRow label="Other files" palette={palette} onPress={() => pick(['*/*'])} />
    </>
  );

  return (
    <View style={[styles.screen, { backgroundColor: palette.background }]}>
      <StatusBar style={palette.isDark ? 'light' : 'dark'} />
      <TopBar palette={palette} />
      <FlatList
        data={files}
        keyExtractor={(file) => file.uri}
        style={isRoomy && styles.files}
        contentContainerStyle={styles.list}
        ListHeaderComponent={
          <AppText variant="title" color={palette.text} accessibilityRole="header" style={styles.title}>
            {files.length === 0 ? 'What do you want to send?' : 'Ready to send'}
          </AppText>
        }
        renderItem={({ item }) => (
          <FileRow
            file={item}
            palette={palette}
            action={
              <Pressable
                accessibilityRole="button"
                accessibilityLabel={`Remove ${item.name}`}
                onPress={() => remove(item.uri)}
                style={({ pressed }) => [styles.remove, pressed && styles.pressed]}>
                <Glyph name="close" color={palette.muted} size={18} />
              </Pressable>
            }
          />
        )}
        ListFooterComponent={isRoomy ? undefined : sources}
      />
      {isRoomy && (
        <View style={styles.sources}>
          <View style={files.length > 0 && [styles.edge, { borderTopColor: palette.line }]}>{sources}</View>
        </View>
      )}
      {files.length > 0 && (
        <View>
          <View style={styles.surface}>
            <Wave width={width} />
          </View>
          <View style={[styles.footer, { paddingBottom: bottom + 16 }]}>
            <AppText variant="strong" color={filled.text} style={[styles.count, { flexBasis: 100 * fontScale }]}>
              {formatFiles(files)}
            </AppText>
            <Button label="Show code" palette={filled} onPress={() => router.push('/send/offer')} />
            <View style={styles.browser}>
              <Button
                label="Send to an iPhone or computer"
                kind="quiet"
                palette={filled}
                onPress={() => router.push('/browser')}
              />
            </View>
          </View>
        </View>
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1 },
  // Only as tall as the files, so that the buttons follow the last one until they reach the footer.
  files: { flexGrow: 0 },
  list: { paddingHorizontal: GUTTER },
  sources: { flexGrow: 1, paddingHorizontal: GUTTER, paddingBottom: 12 },
  edge: { borderTopWidth: StyleSheet.hairlineWidth, marginTop: -StyleSheet.hairlineWidth },
  title: { marginTop: 8, marginBottom: 16 },
  remove: { width: 48, height: 48, alignItems: 'center', justifyContent: 'center', marginRight: -15 },
  pressed: { opacity: 0.5 },
  surface: { height: WAVE_HEIGHT, marginBottom: -1, overflow: 'hidden' },
  footer: {
    backgroundColor: filled.background,
    flexDirection: 'row',
    flexWrap: 'wrap',
    alignItems: 'center',
    columnGap: 16,
    rowGap: 8,
    paddingHorizontal: GUTTER,
    paddingTop: 10,
  },
  // Takes a second line on a narrow screen. Only very large text moves the button below it.
  count: { flexGrow: 1, flexShrink: 1 },
  browser: { width: '100%' },
});
