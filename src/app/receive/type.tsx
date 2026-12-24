import { useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useState } from 'react';
import { StyleSheet, TextInput, View } from 'react-native';

import { AppText } from '@/components/AppText';
import { TopBar } from '@/components/TopBar';
import { cleanCode, CODE_LENGTH, decodeAddress, groupCode } from '@/lib/code';
import { GUTTER, type, usePalette } from '@/theme';

export default function TypeCode() {
  const router = useRouter();
  const palette = usePalette();
  const [code, setCode] = useState('');
  const hasTypo = code.length === CODE_LENGTH && decodeAddress(code) === null;

  const change = (text: string) => {
    const next = cleanCode(text);
    setCode(next);
    if (next !== code && decodeAddress(next) !== null) {
      router.navigate({ pathname: '/receive/[code]', params: { code: next } });
    }
  };

  return (
    <View style={[styles.screen, { backgroundColor: palette.background }]}>
      <StatusBar style={palette.isDark ? 'light' : 'dark'} />
      <TopBar palette={palette} />
      <View style={styles.content}>
        <AppText variant="title" color={palette.text} accessibilityRole="header">
          Type the code
        </AppText>
        <AppText color={palette.muted} style={styles.hint}>
          The other phone shows it below the QR code.
        </AppText>
        <TextInput
          accessibilityLabel="Code"
          autoFocus
          autoCapitalize="characters"
          autoCorrect={false}
          // Suggestions would replace what is typed, and only this keyboard type reliably turns them off.
          keyboardType="visible-password"
          maxFontSizeMultiplier={1.15}
          onChangeText={change}
          placeholder="0000 0000 0000"
          placeholderTextColor={palette.line}
          selectionColor={palette.muted}
          style={[type.code, styles.input, { color: palette.text, borderColor: hasTypo ? palette.danger : palette.text }]}
          value={groupCode(code)}
        />
        <AppText color={palette.danger} accessibilityLiveRegion="polite" style={styles.error}>
          {hasTypo ? 'There’s a typo in this code. Compare it with the other phone.' : ''}
        </AppText>
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1 },
  content: { paddingHorizontal: GUTTER, paddingTop: 8 },
  hint: { marginTop: 8, marginBottom: 24 },
  input: { borderBottomWidth: 3, paddingVertical: 10, paddingHorizontal: 0 },
  error: { marginTop: 12 },
});
