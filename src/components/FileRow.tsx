import type { ReactNode } from 'react';
import { Image, Pressable, StyleSheet, View } from 'react-native';

import { AppText } from '@/components/AppText';
import { Glyph } from '@/components/Glyph';
import { formatBytes } from '@/lib/format';
import type { Palette } from '@/theme';

type Props = {
  file: { name: string; size: number | null; uri?: string | null };
  palette: Palette;
  /** Replaces the size, for example to say what went wrong. */
  note?: string;
  onPress?: () => void;
  action?: ReactNode;
};

export function FileRow({ file, palette, note, onPress, action }: Props) {
  const detail = note ?? (file.size === null ? null : formatBytes(file.size));
  const content = (
    <>
      <Preview file={file} palette={palette} />
      <View style={styles.text}>
        <AppText variant="strong" color={palette.text} numberOfLines={1} ellipsizeMode="middle">
          {file.name}
        </AppText>
        {detail !== null && (
          <AppText variant="small" color={palette.muted}>
            {detail}
          </AppText>
        )}
      </View>
    </>
  );
  return (
    <View style={[styles.row, { borderBottomColor: palette.line }]}>
      {onPress ? (
        <Pressable
          accessibilityRole="button"
          accessibilityHint="Opens the file"
          onPress={onPress}
          style={({ pressed }) => [styles.file, pressed && styles.pressed]}>
          {content}
        </Pressable>
      ) : (
        <View accessible style={styles.file}>
          {content}
        </View>
      )}
      {action}
    </View>
  );
}

/** Continues a list of files with a button for more of them. */
export function AddRow({ label, palette, onPress }: { label: string; palette: Palette; onPress: () => void }) {
  return (
    <View style={[styles.row, { borderBottomColor: palette.line }]}>
      <Pressable
        accessibilityRole="button"
        onPress={onPress}
        style={({ pressed }) => [styles.file, pressed && styles.pressed]}>
        <View style={[styles.preview, { backgroundColor: palette.button }]}>
          <Glyph name="plus" color={palette.buttonText} size={20} />
        </View>
        <AppText variant="strong" color={palette.text} style={styles.text}>
          {label}
        </AppText>
      </Pressable>
    </View>
  );
}

/** Photos are hard to tell apart by name, so they show up as pictures. Other files show their type. */
function Preview({ file, palette }: Pick<Props, 'file' | 'palette'>) {
  const extension = /\.([^.]+)$/.exec(file.name)?.[1] ?? '';
  if (file.uri && /^(jpe?g|png|webp|gif|heic|bmp)$/i.test(extension)) {
    return (
      <Image
        source={{ uri: file.uri }}
        resizeMethod="resize"
        style={[styles.preview, { backgroundColor: palette.surface }]}
      />
    );
  }
  return (
    <View style={[styles.preview, { backgroundColor: palette.surface }]}>
      <AppText variant="small" color={palette.text} maxFontSizeMultiplier={1} numberOfLines={1}>
        {extension.slice(0, 4).toUpperCase()}
      </AppText>
    </View>
  );
}

const styles = StyleSheet.create({
  row: { flexDirection: 'row', alignItems: 'center', borderBottomWidth: StyleSheet.hairlineWidth },
  file: { flex: 1, flexDirection: 'row', alignItems: 'center', gap: 14, paddingVertical: 10 },
  text: { flex: 1 },
  preview: { width: 46, height: 46, borderRadius: 8, alignItems: 'center', justifyContent: 'center' },
  pressed: { opacity: 0.5 },
});
