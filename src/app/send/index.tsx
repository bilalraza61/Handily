import * as DocumentPicker from 'expo-document-picker';
import { useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { Alert, FlatList, Pressable, StyleSheet, useWindowDimensions, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { AppText } from '@/components/AppText';
import { Button } from '@/components/Button';
import { FileRow } from '@/components/FileRow';
import { Glyph } from '@/components/Glyph';
import { TopBar } from '@/components/TopBar';
import { Wave, WAVE_HEIGHT } from '@/components/Vessel';
import { formatFiles } from '@/lib/format';
import { useOutbox } from '@/lib/outbox';
import { filled, GUTTER, usePalette } from '@/theme';

const PHOTOS_AND_VIDEOS = ['image/*', 'video/*'];

export default function ChooseFiles() {
  const router = useRouter();
  const palette = usePalette();
  const { bottom } = useSafeAreaInsets();
  const { width } = useWindowDimensions();
  const { files, add, remove } = useOutbox();

  const pick = async (type: string | string[]) => {
    try {
      // Without a copy, even a film of several gigabytes is ready right away.
      const result = await DocumentPicker.getDocumentAsync({ type, multiple: true, copyToCacheDirectory: false });
      if (!result.canceled) add(result.assets.map(({ uri, name, size }) => ({ uri, name, size: size ?? null })));
    } catch {
      Alert.alert('Can’t open the file picker', 'Share the files to Handily from your gallery or file manager instead.');
    }
  };

  const sources = (
    <View style={styles.sources}>
      <Button label="Photos and videos" kind="quiet" palette={palette} onPress={() => pick(PHOTOS_AND_VIDEOS)} />
      <Button label="Other files" kind="quiet" palette={palette} onPress={() => pick('*/*')} />
    </View>
  );

  return (
    <View style={[styles.screen, { backgroundColor: palette.background }]}>
      <StatusBar style={palette.isDark ? 'light' : 'dark'} />
      <TopBar palette={palette} />
      <FlatList
        data={files}
        keyExtractor={(file) => file.uri}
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
        ListFooterComponent={sources}
      />
      {files.length > 0 && (
        <View>
          <View style={styles.surface}>
            <Wave width={width} />
          </View>
          <View style={[styles.footer, { paddingBottom: bottom + 16 }]}>
            <AppText variant="strong" color={filled.text}>
              {formatFiles(files)}
            </AppText>
            <Button label="Show code" palette={filled} onPress={() => router.push('/send/offer')} />
          </View>
        </View>
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1 },
  list: { paddingHorizontal: GUTTER, paddingBottom: 24 },
  title: { marginTop: 8, marginBottom: 16 },
  sources: { marginTop: 16, alignItems: 'flex-start', marginLeft: -24 },
  remove: { width: 48, height: 48, alignItems: 'center', justifyContent: 'center', marginRight: -15 },
  pressed: { opacity: 0.5 },
  surface: { height: WAVE_HEIGHT, marginBottom: -1, overflow: 'hidden' },
  footer: {
    backgroundColor: filled.background,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: GUTTER,
    paddingTop: 10,
  },
});
